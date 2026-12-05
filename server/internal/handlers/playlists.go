package handlers

import (
	"database/sql"
	"encoding/json"
	"net/http"
	"strings"
)

type PlaylistHandler struct {
	DB *sql.DB
}

type Playlist struct {
	ID         string `json:"id"`
	Name       string `json:"name"`
	TrackCount int    `json:"track_count"`
}

func InitPlaylistSchema(db *sql.DB) error {
	schema := `
	CREATE TABLE IF NOT EXISTS playlists (
		id TEXT PRIMARY KEY,
		name TEXT NOT NULL,
		created_at DATETIME DEFAULT CURRENT_TIMESTAMP
	);
	CREATE TABLE IF NOT EXISTS playlist_tracks (
		playlist_id TEXT NOT NULL,
		track_id TEXT NOT NULL,
		added_at DATETIME DEFAULT CURRENT_TIMESTAMP,
		PRIMARY KEY (playlist_id, track_id)
	);`
	_, err := db.Exec(schema)
	return err
}

func (h *PlaylistHandler) List(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/json")
	rows, err := h.DB.Query(`
		SELECT p.id, p.name, COUNT(pt.track_id) AS track_count
		FROM playlists p
		LEFT JOIN playlist_tracks pt ON p.id = pt.playlist_id
		GROUP BY p.id
		ORDER BY p.created_at DESC`)
	if err != nil {
		w.WriteHeader(http.StatusInternalServerError)
		json.NewEncoder(w).Encode(map[string]string{"error": "gagal memuat playlist"})
		return
	}
	defer rows.Close()

	list := []Playlist{}
	for rows.Next() {
		var p Playlist
		if err := rows.Scan(&p.ID, &p.Name, &p.TrackCount); err == nil {
			list = append(list, p)
		}
	}
	json.NewEncoder(w).Encode(list)
}

func (h *PlaylistHandler) Create(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/json")
	var req struct {
		Name string `json:"name"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil || strings.TrimSpace(req.Name) == "" {
		w.WriteHeader(http.StatusBadRequest)
		json.NewEncoder(w).Encode(map[string]string{"error": "nama playlist tidak boleh kosong"})
		return
	}

	id := generateID()
	name := strings.TrimSpace(req.Name)
	if _, err := h.DB.Exec("INSERT INTO playlists (id, name) VALUES (?, ?)", id, name); err != nil {
		w.WriteHeader(http.StatusInternalServerError)
		json.NewEncoder(w).Encode(map[string]string{"error": "gagal membuat playlist"})
		return
	}

	w.WriteHeader(http.StatusCreated)
	json.NewEncoder(w).Encode(Playlist{ID: id, Name: name, TrackCount: 0})
}

func (h *PlaylistHandler) Delete(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/json")
	id := r.PathValue("id")
	_, _ = h.DB.Exec("DELETE FROM playlist_tracks WHERE playlist_id = ?", id)
	res, err := h.DB.Exec("DELETE FROM playlists WHERE id = ?", id)
	if err != nil {
		w.WriteHeader(http.StatusInternalServerError)
		json.NewEncoder(w).Encode(map[string]string{"error": "gagal menghapus playlist"})
		return
	}
	if n, _ := res.RowsAffected(); n == 0 {
		w.WriteHeader(http.StatusNotFound)
		json.NewEncoder(w).Encode(map[string]string{"error": "playlist tidak ditemukan"})
		return
	}
	json.NewEncoder(w).Encode(map[string]string{"message": "playlist dihapus", "id": id})
}

func (h *PlaylistHandler) GetTracks(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/json")
	id := r.PathValue("id")
	rows, err := h.DB.Query(`
		SELECT t.id, t.title, t.artist, t.album, t.duration_sec, t.volume_id, t.file_size, t.mime_type
		FROM tracks t
		JOIN playlist_tracks pt ON t.id = pt.track_id
		WHERE pt.playlist_id = ?
		ORDER BY pt.added_at DESC`, id)
	if err != nil {
		w.WriteHeader(http.StatusInternalServerError)
		json.NewEncoder(w).Encode(map[string]string{"error": "gagal memuat lagu playlist"})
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

func (h *PlaylistHandler) AddTrack(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/json")
	playlistID := r.PathValue("id")
	var req struct {
		TrackID string `json:"track_id"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil || req.TrackID == "" {
		w.WriteHeader(http.StatusBadRequest)
		json.NewEncoder(w).Encode(map[string]string{"error": "track_id wajib diisi"})
		return
	}

	_, err := h.DB.Exec("INSERT OR IGNORE INTO playlist_tracks (playlist_id, track_id) VALUES (?, ?)", playlistID, req.TrackID)
	if err != nil {
		w.WriteHeader(http.StatusInternalServerError)
		json.NewEncoder(w).Encode(map[string]string{"error": "gagal menambahkan lagu ke playlist"})
		return
	}
	w.WriteHeader(http.StatusCreated)
	json.NewEncoder(w).Encode(map[string]string{"message": "lagu ditambahkan ke playlist"})
}

func (h *PlaylistHandler) RemoveTrack(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/json")
	playlistID := r.PathValue("id")
	trackID := r.PathValue("trackId")
	_, err := h.DB.Exec("DELETE FROM playlist_tracks WHERE playlist_id = ? AND track_id = ?", playlistID, trackID)
	if err != nil {
		w.WriteHeader(http.StatusInternalServerError)
		json.NewEncoder(w).Encode(map[string]string{"error": "gagal mengeluarkan lagu dari playlist"})
		return
	}
	json.NewEncoder(w).Encode(map[string]string{"message": "lagu dikeluarkan dari playlist"})
}
