package handlers

import (
	"crypto/rand"
	"database/sql"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"io"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"time"

	"wanzify-server/internal/config"
	"wanzify-server/internal/media"
)

type TrackHandler struct {
	DB  *sql.DB
	Cfg *config.Config
}

type Track struct {
	ID             string `json:"id"`
	Title          string `json:"title"`
	Artist         string `json:"artist"`
	Album          string `json:"album"`
	Genre          string `json:"genre"`
	Description    string `json:"description"`
	DurationSec    int    `json:"duration_sec"`
	VolumeID       string `json:"volume_id"`
	FileSize       int64  `json:"file_size"`
	MimeType       string `json:"mime_type"`
	UploadedBy     string `json:"uploaded_by"`
	ArtistPhotoURL string `json:"artist_photo_url"`
}

func InitTrackOwnershipSchema(db *sql.DB) {
	_, _ = db.Exec(`ALTER TABLE tracks ADD COLUMN uploaded_by TEXT DEFAULT ''`)
	_, _ = db.Exec(`ALTER TABLE tracks ADD COLUMN genre TEXT DEFAULT ''`)
	_, _ = db.Exec(`ALTER TABLE tracks ADD COLUMN description TEXT DEFAULT ''`)
	_, _ = db.Exec(`ALTER TABLE tracks ADD COLUMN artist_photo_url TEXT DEFAULT ''`)
}

func generateID() string {
	b := make([]byte, 8)
	_, _ = rand.Read(b)
	return hex.EncodeToString(b)
}

func coverPathFromAudio(audioPath, id string) string {
	return filepath.Join(filepath.Dir(audioPath), id+".jpg")
}

func artistPhotoPathFromAudio(audioPath, id string) string {
	return filepath.Join(filepath.Dir(audioPath), id+"_artist.jpg")
}

func getUsernameFromToken(r *http.Request) string {
	authHeader := r.Header.Get("Authorization")
	parts := strings.Split(strings.TrimPrefix(authHeader, "Bearer "), ".")
	if len(parts) != 3 {
		return ""
	}
	payload, err := base64.RawURLEncoding.DecodeString(parts[1])
	if err != nil {
		return ""
	}
	var claims map[string]any
	if err := json.Unmarshal(payload, &claims); err != nil {
		return ""
	}
	for _, key := range []string{"username", "sub"} {
		if v, ok := claims[key].(string); ok && v != "" {
			return v
		}
	}
	return ""
}

func fetchAutoArtistPhoto(artist string) string {
	artist = strings.TrimSpace(artist)
	if artist == "" || strings.EqualFold(artist, "Unknown Artist") {
		return ""
	}
	client := &http.Client{Timeout: 6 * time.Second}
	endpoint := "https://api.deezer.com/search/artist?limit=1&q=" + url.QueryEscape(artist)
	resp, err := client.Get(endpoint)
	if err != nil {
		return ""
	}
	defer resp.Body.Close()
	if resp.StatusCode != 200 {
		return ""
	}
	var res struct {
		Data []struct {
			Name          string `json:"name"`
			PictureMedium string `json:"picture_medium"`
			PictureBig    string `json:"picture_big"`
		} `json:"data"`
	}
	if err := json.NewDecoder(resp.Body).Decode(&res); err != nil || len(res.Data) == 0 {
		return ""
	}
	if res.Data[0].PictureBig != "" {
		return res.Data[0].PictureBig
	}
	return res.Data[0].PictureMedium
}

func (h *TrackHandler) SearchArtistPhoto(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/json")
	name := strings.TrimSpace(r.URL.Query().Get("name"))
	if name == "" {
		w.WriteHeader(http.StatusBadRequest)
		json.NewEncoder(w).Encode(map[string]string{"error": "nama penyanyi wajib diisi"})
		return
	}
	photoURL := fetchAutoArtistPhoto(name)
	json.NewEncoder(w).Encode(map[string]string{"name": name, "photo_url": photoURL})
}

func (h *TrackHandler) Upload(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/json")

	uploader := getUsernameFromToken(r)
	if uploader == "" {
		w.WriteHeader(http.StatusUnauthorized)
		json.NewEncoder(w).Encode(map[string]string{"error": "identitas akun tidak valid"})
		return
	}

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

	// Gunakan input form jika diisi pengguna
	if v := strings.TrimSpace(r.FormValue("title")); v != "" {
		meta.Title = v
	}
	if v := strings.TrimSpace(r.FormValue("artist")); v != "" {
		meta.Artist = v
	}
	if v := strings.TrimSpace(r.FormValue("album")); v != "" {
		meta.Album = v
	}
	genre := strings.TrimSpace(r.FormValue("genre"))
	description := strings.TrimSpace(r.FormValue("description"))

	// Simpan custom cover jika diunggah, jika tidak ekstrak dari MP3
	if coverFile, _, err := r.FormFile("cover"); err == nil {
		if out, err := os.Create(coverPathFromAudio(destPath, id)); err == nil {
			_, _ = io.Copy(out, coverFile)
			out.Close()
		}
		coverFile.Close()
	} else {
		media.ExtractCover(destPath, coverPathFromAudio(destPath, id))
	}

	// Simpan custom foto penyanyi (prioritas tertinggi), atau pakai URL / cari otomatis
	artistPhotoURL := strings.TrimSpace(r.FormValue("artist_photo_url"))
	if apFile, _, err := r.FormFile("artist_photo"); err == nil {
		if out, err := os.Create(artistPhotoPathFromAudio(destPath, id)); err == nil {
			_, _ = io.Copy(out, apFile)
			out.Close()
			artistPhotoURL = "/api/tracks/" + id + "/artist-photo"
		}
		apFile.Close()
	} else if artistPhotoURL == "" {
		artistPhotoURL = fetchAutoArtistPhoto(meta.Artist)
	}

	mimeType := header.Header.Get("Content-Type")
	if mimeType == "" || mimeType == "application/octet-stream" {
		mimeType = "audio/mpeg"
	}

	_, err = h.DB.Exec(`
		INSERT INTO tracks (id, title, artist, album, genre, description, duration_sec, volume_id, file_path, file_size, mime_type, uploaded_by, artist_photo_url)
		VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
		id, meta.Title, meta.Artist, meta.Album, genre, description, meta.DurationSec, volID, destPath, written, mimeType, uploader, artistPhotoURL,
	)
	if err != nil {
		os.Remove(destPath)
		os.Remove(coverPathFromAudio(destPath, id))
		os.Remove(artistPhotoPathFromAudio(destPath, id))
		w.WriteHeader(http.StatusInternalServerError)
		json.NewEncoder(w).Encode(map[string]string{"error": "gagal menyimpan metadata ke database"})
		return
	}

	w.WriteHeader(http.StatusCreated)
	json.NewEncoder(w).Encode(Track{
		ID:             id,
		Title:          meta.Title,
		Artist:         meta.Artist,
		Album:          meta.Album,
		Genre:          genre,
		Description:    description,
		DurationSec:    meta.DurationSec,
		VolumeID:       volID,
		FileSize:       written,
		MimeType:       mimeType,
		UploadedBy:     uploader,
		ArtistPhotoURL: artistPhotoURL,
	})
}

func (h *TrackHandler) Update(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/json")
	id := r.PathValue("id")
	requester := getUsernameFromToken(r)

	var filePath, uploadedBy, curTitle, curArtist, curAlbum, curGenre, curDesc, curAP string
	err := h.DB.QueryRow(`
		SELECT file_path, COALESCE(uploaded_by,''), title, artist, album, COALESCE(genre,''), COALESCE(description,''), COALESCE(artist_photo_url,'')
		FROM tracks WHERE id = ?`, id,
	).Scan(&filePath, &uploadedBy, &curTitle, &curArtist, &curAlbum, &curGenre, &curDesc, &curAP)
	if err != nil {
		w.WriteHeader(http.StatusNotFound)
		json.NewEncoder(w).Encode(map[string]string{"error": "lagu tidak ditemukan"})
		return
	}

	if uploadedBy != requester && requester != "admin" {
		w.WriteHeader(http.StatusForbidden)
		json.NewEncoder(w).Encode(map[string]string{"error": "hanya pemilik lagu atau admin yang dapat mengedit"})
		return
	}

	_ = r.ParseMultipartForm(16 << 20)
	if v := strings.TrimSpace(r.FormValue("title")); v != "" {
		curTitle = v
	}
	if v := strings.TrimSpace(r.FormValue("artist")); v != "" {
		curArtist = v
	}
	if v := strings.TrimSpace(r.FormValue("album")); v != "" {
		curAlbum = v
	}
	curGenre = strings.TrimSpace(r.FormValue("genre"))
	curDesc = strings.TrimSpace(r.FormValue("description"))

	if coverFile, _, err := r.FormFile("cover"); err == nil {
		if out, err := os.Create(coverPathFromAudio(filePath, id)); err == nil {
			_, _ = io.Copy(out, coverFile)
			out.Close()
		}
		coverFile.Close()
	}

	if r.FormValue("remove_artist_photo") == "1" {
		_ = os.Remove(artistPhotoPathFromAudio(filePath, id))
		curAP = ""
	}
	if apFile, _, err := r.FormFile("artist_photo"); err == nil {
		if out, err := os.Create(artistPhotoPathFromAudio(filePath, id)); err == nil {
			_, _ = io.Copy(out, apFile)
			out.Close()
			curAP = "/api/tracks/" + id + "/artist-photo"
		}
		apFile.Close()
	} else if v := strings.TrimSpace(r.FormValue("artist_photo_url")); v != "" {
		curAP = v
	}

	_, err = h.DB.Exec(`
		UPDATE tracks SET title=?, artist=?, album=?, genre=?, description=?, artist_photo_url=?
		WHERE id=?`,
		curTitle, curArtist, curAlbum, curGenre, curDesc, curAP, id,
	)
	if err != nil {
		w.WriteHeader(http.StatusInternalServerError)
		json.NewEncoder(w).Encode(map[string]string{"error": "gagal memperbarui metadata"})
		return
	}

	json.NewEncoder(w).Encode(map[string]string{"message": "metadata berhasil diperbarui", "id": id})
}

func (h *TrackHandler) List(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/json")
	q := strings.TrimSpace(r.URL.Query().Get("q"))

	var rows *sql.Rows
	var err error
	if q != "" {
		rows, err = h.DB.Query(`
			SELECT t.id, t.title, t.artist, t.album, COALESCE(t.genre,''), COALESCE(t.description,''), t.duration_sec, t.volume_id, t.file_size, t.mime_type, COALESCE(t.uploaded_by,''), COALESCE(t.artist_photo_url,'')
			FROM tracks t
			JOIN tracks_fts f ON t.rowid = f.rowid
			WHERE tracks_fts MATCH ?
			ORDER BY rank LIMIT 50`, q+"*")
	} else {
		rows, err = h.DB.Query(`
			SELECT id, title, artist, album, COALESCE(genre,''), COALESCE(description,''), duration_sec, volume_id, file_size, mime_type, COALESCE(uploaded_by,''), COALESCE(artist_photo_url,'')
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
		if err := rows.Scan(&t.ID, &t.Title, &t.Artist, &t.Album, &t.Genre, &t.Description, &t.DurationSec, &t.VolumeID, &t.FileSize, &t.MimeType, &t.UploadedBy, &t.ArtistPhotoURL); err == nil {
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
		http.Error(w, `{"error":"file audio tidak ditemukan"}`, http.StatusNotFound)
		return
	}
	defer f.Close()
	stat, err := f.Stat()
	if err != nil {
		http.Error(w, `{"error":"gagal membaca file"}`, http.StatusInternalServerError)
		return
	}
	w.Header().Set("Content-Type", mimeType)
	http.ServeContent(w, r, stat.Name(), stat.ModTime(), f)
}

func (h *TrackHandler) Cover(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	var filePath string
	if err := h.DB.QueryRow("SELECT file_path FROM tracks WHERE id = ?", id).Scan(&filePath); err != nil {
		http.NotFound(w, r)
		return
	}
	coverPath := coverPathFromAudio(filePath, id)
	if _, err := os.Stat(coverPath); err != nil {
		http.NotFound(w, r)
		return
	}
	w.Header().Set("Content-Type", "image/jpeg")
	w.Header().Set("Cache-Control", "public, max-age=3600")
	http.ServeFile(w, r, coverPath)
}

func (h *TrackHandler) ArtistPhoto(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	var filePath string
	if err := h.DB.QueryRow("SELECT file_path FROM tracks WHERE id = ?", id).Scan(&filePath); err != nil {
		http.NotFound(w, r)
		return
	}
	apPath := artistPhotoPathFromAudio(filePath, id)
	if _, err := os.Stat(apPath); err != nil {
		http.NotFound(w, r)
		return
	}
	w.Header().Set("Content-Type", "image/jpeg")
	w.Header().Set("Cache-Control", "public, max-age=3600")
	http.ServeFile(w, r, apPath)
}

func (h *TrackHandler) Delete(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/json")
	id := r.PathValue("id")
	requester := getUsernameFromToken(r)

	var filePath, uploadedBy string
	err := h.DB.QueryRow("SELECT file_path, COALESCE(uploaded_by, '') FROM tracks WHERE id = ?", id).Scan(&filePath, &uploadedBy)
	if err != nil {
		w.WriteHeader(http.StatusNotFound)
		json.NewEncoder(w).Encode(map[string]string{"error": "lagu tidak ditemukan"})
		return
	}

	if uploadedBy != "" && uploadedBy != requester && requester != "admin" {
		w.WriteHeader(http.StatusForbidden)
		json.NewEncoder(w).Encode(map[string]string{"error": "tidak diizinkan: lagu ini milik akun " + uploadedBy})
		return
	}
	if uploadedBy == "" && requester != "admin" {
		w.WriteHeader(http.StatusForbidden)
		json.NewEncoder(w).Encode(map[string]string{"error": "tidak diizinkan menghapus lagu ini"})
		return
	}

	if _, err := h.DB.Exec("DELETE FROM tracks WHERE id = ?", id); err != nil {
		w.WriteHeader(http.StatusInternalServerError)
		json.NewEncoder(w).Encode(map[string]string{"error": "gagal menghapus data lagu"})
		return
	}

	_ = os.Remove(filePath)
	_ = os.Remove(coverPathFromAudio(filePath, id))
	_ = os.Remove(artistPhotoPathFromAudio(filePath, id))

	json.NewEncoder(w).Encode(map[string]string{"message": "lagu berhasil dihapus", "id": id})
}
