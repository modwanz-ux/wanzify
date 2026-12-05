package handlers

import (
	"database/sql"
	"encoding/json"
	"fmt"
	"net/http"
	"net/url"
	"strings"
	"time"
)

type LyricsHandler struct {
	DB *sql.DB
}

type LyricsResponse struct {
	TrackID      string `json:"track_id"`
	SyncedLyrics string `json:"synced_lyrics"`
	PlainLyrics  string `json:"plain_lyrics"`
	Source       string `json:"source"`
}

type lrclibItem struct {
	TrackName    string  `json:"trackName"`
	ArtistName   string  `json:"artistName"`
	Duration     float64 `json:"duration"`
	SyncedLyrics string  `json:"syncedLyrics"`
	PlainLyrics  string  `json:"plainLyrics"`
}

func InitLyricsSchema(db *sql.DB) error {
	schema := `
	CREATE TABLE IF NOT EXISTS lyrics_cache (
		track_id TEXT PRIMARY KEY,
		synced_lyrics TEXT DEFAULT '',
		plain_lyrics TEXT DEFAULT '',
		source TEXT DEFAULT '',
		updated_at DATETIME DEFAULT CURRENT_TIMESTAMP
	);`
	_, err := db.Exec(schema)
	return err
}

func (h *LyricsHandler) Get(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/json")
	id := r.PathValue("id")

	// 1. Cek cache SQLite terlebih dahulu
	var cached LyricsResponse
	cached.TrackID = id
	err := h.DB.QueryRow(
		"SELECT synced_lyrics, plain_lyrics, source FROM lyrics_cache WHERE track_id = ?", id,
	).Scan(&cached.SyncedLyrics, &cached.PlainLyrics, &cached.Source)
	if err == nil {
		json.NewEncoder(w).Encode(cached)
		return
	}

	// 2. Ambil metadata lagu dari tabel tracks
	var title, artist, album string
	var duration int
	err = h.DB.QueryRow(
		"SELECT title, artist, album, duration_sec FROM tracks WHERE id = ?", id,
	).Scan(&title, &artist, &album, &duration)
	if err != nil {
		w.WriteHeader(http.StatusNotFound)
		json.NewEncoder(w).Encode(map[string]string{"error": "lagu tidak ditemukan"})
		return
	}

	// 3. Cari otomatis ke LRCLIB (prioritas exact match, fallback search)
	synced, plain, source := fetchFromLRCLIB(title, artist, album, duration)

	// 4. Simpan hasil ke cache SQLite
	_, _ = h.DB.Exec(`
		INSERT OR REPLACE INTO lyrics_cache (track_id, synced_lyrics, plain_lyrics, source, updated_at)
		VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP)`,
		id, synced, plain, source,
	)

	json.NewEncoder(w).Encode(LyricsResponse{
		TrackID:      id,
		SyncedLyrics: synced,
		PlainLyrics:  plain,
		Source:       source,
	})
}

func (h *LyricsHandler) SaveManual(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/json")
	id := r.PathValue("id")

	var req struct {
		SyncedLyrics string `json:"synced_lyrics"`
		PlainLyrics  string `json:"plain_lyrics"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		w.WriteHeader(http.StatusBadRequest)
		json.NewEncoder(w).Encode(map[string]string{"error": "format JSON tidak valid"})
		return
	}

	synced := strings.TrimSpace(req.SyncedLyrics)
	plain := strings.TrimSpace(req.PlainLyrics)

	_, err := h.DB.Exec(`
		INSERT OR REPLACE INTO lyrics_cache (track_id, synced_lyrics, plain_lyrics, source, updated_at)
		VALUES (?, ?, ?, 'manual', CURRENT_TIMESTAMP)`,
		id, synced, plain,
	)
	if err != nil {
		w.WriteHeader(http.StatusInternalServerError)
		json.NewEncoder(w).Encode(map[string]string{"error": "gagal menyimpan lirik"})
		return
	}

	json.NewEncoder(w).Encode(LyricsResponse{
		TrackID:      id,
		SyncedLyrics: synced,
		PlainLyrics:  plain,
		Source:       "manual",
	})
}

func fetchFromLRCLIB(title, artist, album string, duration int) (string, string, string) {
	client := &http.Client{Timeout: 8 * time.Second}
	cleanArtist := artist
	if strings.EqualFold(cleanArtist, "Unknown Artist") {
		cleanArtist = ""
	}
	cleanAlbum := album
	if strings.EqualFold(cleanAlbum, "Unknown Album") {
		cleanAlbum = ""
	}

	// Percobaan 1: Exact match (/api/get) jika artis tersedia
	if cleanArtist != "" {
		params := url.Values{}
		params.Set("track_name", title)
		params.Set("artist_name", cleanArtist)
		if cleanAlbum != "" {
			params.Set("album_name", cleanAlbum)
		}
		if duration > 0 {
			params.Set("duration", fmt.Sprintf("%d", duration))
		}
		req, _ := http.NewRequest("GET", "https://lrclib.net/api/get?"+params.Encode(), nil)
		req.Header.Set("User-Agent", "WanzifyMusic/1.0")
		if resp, err := client.Do(req); err == nil {
			defer resp.Body.Close()
			if resp.StatusCode == 200 {
				var item lrclibItem
				if json.NewDecoder(resp.Body).Decode(&item) == nil && (item.SyncedLyrics != "" || item.PlainLyrics != "") {
					return item.SyncedLyrics, item.PlainLyrics, "lrclib"
				}
			}
		}
	}

	// Percobaan 2: Fallback pencarian (/api/search) dengan validasi kecocokan judul
	q := strings.TrimSpace(title + " " + cleanArtist)
	req, _ := http.NewRequest("GET", "https://lrclib.net/api/search?q="+url.QueryEscape(q), nil)
	req.Header.Set("User-Agent", "WanzifyMusic/1.0")
	resp, err := client.Do(req)
	if err != nil {
		return "", "", "none"
	}
	defer resp.Body.Close()
	if resp.StatusCode != 200 {
		return "", "", "none"
	}

	var items []lrclibItem
	if json.NewDecoder(resp.Body).Decode(&items) != nil || len(items) == 0 {
		return "", "", "none"
	}

	lowTitle := strings.ToLower(title)
	for _, it := range items {
		itTitle := strings.ToLower(it.TrackName)
		if !strings.Contains(itTitle, lowTitle) && !strings.Contains(lowTitle, itTitle) {
			continue
		}
		if it.SyncedLyrics != "" {
			return it.SyncedLyrics, it.PlainLyrics, "lrclib"
		}
	}
	for _, it := range items {
		itTitle := strings.ToLower(it.TrackName)
		if (strings.Contains(itTitle, lowTitle) || strings.Contains(lowTitle, itTitle)) && it.PlainLyrics != "" {
			return "", it.PlainLyrics, "lrclib"
		}
	}

	return "", "", "none"
}
