package handlers

import (
	"crypto/rand"
	"database/sql"
	"encoding/hex"
	"encoding/json"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strings"

	"wanzify-server/internal/config"
	"wanzify-server/internal/media"
)

type TrackHandler struct {
	DB  *sql.DB
	Cfg *config.Config
}

type Track struct {
	ID          string `json:"id"`
	Title       string `json:"title"`
	Artist      string `json:"artist"`
	Album       string `json:"album"`
	DurationSec int    `json:"duration_sec"`
	VolumeID    string `json:"volume_id"`
	FileSize    int64  `json:"file_size"`
	MimeType    string `json:"mime_type"`
}

func generateID() string {
	b := make([]byte, 8)
	_, _ = rand.Read(b)
	return hex.EncodeToString(b)
}

func (h *TrackHandler) Upload(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/json")

	maxBytes := h.Cfg.MaxUploadSizeMB << 20
	r.Body = http.MaxBytesReader(w, r.Body, maxBytes)
	if err := r.ParseMultipartForm(32 << 20); err != nil {
		w.WriteHeader(http.StatusBadRequest)
		json.NewEncoder(w).Encode(map[string]string{"error": "ukuran file terlalu besar atau format form salah"})
		return
	}

	file, header, err := r.FormFile("file")
	if err != nil {
		w.WriteHeader(http.StatusBadRequest)
		json.NewEncoder(w).Encode(map[string]string{"error": "field 'file' tidak ditemukan"})
		return
	}
	defer file.Close()

	// Pilih volume pertama yang tersedia
	var volID, volPath string
	for k, v := range h.Cfg.StorageVolumes {
		volID, volPath = k, v
		break
	}
	if volPath == "" {
		w.WriteHeader(http.StatusInternalServerError)
		json.NewEncoder(w).Encode(map[string]string{"error": "tidak ada storage volume yang dikonfigurasi"})
		return
	}

	_ = os.MkdirAll(volPath, 0755)
	id := generateID()
	ext := strings.ToLower(filepath.Ext(header.Filename))
	if ext == "" {
		ext = ".mp3"
	}
	destPath := filepath.Join(volPath, id+ext)

	dst, err := os.Create(destPath)
	if err != nil {
		w.WriteHeader(http.StatusInternalServerError)
		json.NewEncoder(w).Encode(map[string]string{"error": "gagal menyimpan file ke storage"})
		return
	}
	written, err := io.Copy(dst, file)
	dst.Close()
	if err != nil {
		os.Remove(destPath)
		w.WriteHeader(http.StatusInternalServerError)
		json.NewEncoder(w).Encode(map[string]string{"error": "gagal menulis data audio"})
		return
	}

	fallbackTitle := strings.TrimSuffix(header.Filename, filepath.Ext(header.Filename))
	meta := media.ExtractMetadata(destPath, fallbackTitle)

	mimeType := header.Header.Get("Content-Type")
	if mimeType == "" || mimeType == "application/octet-stream" {
		mimeType = "audio/mpeg"
	}

	_, err = h.DB.Exec(`
		INSERT INTO tracks (id, title, artist, album, duration_sec, volume_id, file_path, file_size, mime_type)
		VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)`,
		id, meta.Title, meta.Artist, meta.Album, meta.DurationSec, volID, destPath, written, mimeType,
	)
	if err != nil {
		os.Remove(destPath)
		w.WriteHeader(http.StatusInternalServerError)
		json.NewEncoder(w).Encode(map[string]string{"error": "gagal menyimpan metadata ke database"})
		return
	}

	w.WriteHeader(http.StatusCreated)
	json.NewEncoder(w).Encode(Track{
		ID:          id,
		Title:       meta.Title,
		Artist:      meta.Artist,
		Album:       meta.Album,
		DurationSec: meta.DurationSec,
		VolumeID:    volID,
		FileSize:    written,
		MimeType:    mimeType,
	})
}

func (h *TrackHandler) List(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/json")
	q := strings.TrimSpace(r.URL.Query().Get("q"))

	var rows *sql.Rows
	var err error
	if q != "" {
		rows, err = h.DB.Query(`
			SELECT t.id, t.title, t.artist, t.album, t.duration_sec, t.volume_id, t.file_size, t.mime_type
			FROM tracks t
			JOIN tracks_fts f ON t.rowid = f.rowid
			WHERE tracks_fts MATCH ?
			ORDER BY rank LIMIT 50`, q+"*")
	} else {
		rows, err = h.DB.Query(`
			SELECT id, title, artist, album, duration_sec, volume_id, file_size, mime_type
			FROM tracks ORDER BY created_at DESC LIMIT 50`)
	}

	if err != nil {
		w.WriteHeader(http.StatusInternalServerError)
		json.NewEncoder(w).Encode(map[string]string{"error": "gagal mengambil daftar lagu"})
		return
	}
	defer rows.Close()

	tracks := []Track{}
	for rows.Next() {
		var t Track
		if err := rows.Scan(&t.ID, &t.Title, &t.Artist, &t.Album, &t.DurationSec, &t.VolumeID, &t.FileSize, &t.MimeType); err == nil {
			tracks = append(tracks, t)
		}
	}
	json.NewEncoder(w).Encode(tracks)
}

func (h *TrackHandler) Stream(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	var filePath, mimeType string
	err := h.DB.QueryRow("SELECT file_path, mime_type FROM tracks WHERE id = ?", id).Scan(&filePath, &mimeType)
	if err != nil {
		http.Error(w, `{"error":"lagu tidak ditemukan"}`, http.StatusNotFound)
		return
	}

	f, err := os.Open(filePath)
	if err != nil {
		http.Error(w, `{"error":"file audio tidak ditemukan di storage"}`, http.StatusNotFound)
		return
	}
	defer f.Close()

	stat, err := f.Stat()
	if err != nil {
		http.Error(w, `{"error":"gagal membaca file audio"}`, http.StatusInternalServerError)
		return
	}

	w.Header().Set("Content-Type", mimeType)
	// http.ServeContent otomatis mendukung HTTP Range (seek audio & byte-tracked download)
	http.ServeContent(w, r, stat.Name(), stat.ModTime(), f)
}
