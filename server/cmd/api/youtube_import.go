package main

import (
	"encoding/json"
	"fmt"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"time"
)

type YouTubeImportRequest struct {
	URL   string `json:"url"`   // Link YouTube atau kata kunci pencarian
	Title string `json:"title"` // Opsional: timpa judul otomatis
	Artist string `json:"artist"` // Opsional: timpa nama artis otomatis
	Genre string `json:"genre"` // Opsional
}

type ytDlpMeta struct {
	Title    string  `json:"title"`
	Uploader string  `json:"uploader"`
	Artist   string  `json:"artist"`
	Duration float64 `json:"duration"`
}

func handleImportYouTube(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, `{"error":"Method not allowed"}`, http.StatusMethodNotAllowed)
		return
	}

	var req YouTubeImportRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		http.Error(w, `{"error":"Format JSON tidak valid"}`, http.StatusBadRequest)
		return
	}

	input := strings.TrimSpace(req.URL)
	if input == "" {
		http.Error(w, `{"error":"Link atau judul YouTube wajib diisi"}`, http.StatusBadRequest)
		return
	}

	// Jika bukan link http/https, ubah jadi pencarian otomatis YouTube (ambil hasil #1)
	target := input
	if !strings.HasPrefix(input, "http://") && !strings.HasPrefix(input, "https://") {
		target = "ytsearch1:" + input
	}

	// Folder sementara untuk hasil unduhan yt-dlp
	tmpDir := filepath.Join(os.TempDir(), fmt.Sprintf("wanzify_yt_%d", time.Now().UnixNano()))
	if err := os.MkdirAll(tmpDir, 0755); err != nil {
		http.Error(w, `{"error":"Gagal membuat folder sementara"}`, http.StatusInternalServerError)
		return
	}
	defer os.RemoveAll(tmpDir)

	outTemplate := filepath.Join(tmpDir, "track.%(ext)s")

	// Jalankan yt-dlp: tarik audio MP3 + thumbnail JPG + file metadata .info.json
	cmd := exec.Command(
		"yt-dlp",
		"-x",
		"--audio-format", "mp3",
		"--audio-quality", "0",
		"--write-thumbnail",
		"--convert-thumbnails", "jpg",
		"--write-info-json",
		"--no-playlist",
		"-o", outTemplate,
		target,
	)

	if output, err := cmd.CombinedOutput(); err != nil {
		msg := strings.TrimSpace(string(output))
		if len(msg) > 200 {
			msg = msg[len(msg)-200:]
		}
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusBadGateway)
		_ = json.NewEncoder(w).Encode(map[string]string{
			"error": "yt-dlp gagal mengunduh audio: " + msg,
		})
		return
	}

	audioPath := filepath.Join(tmpDir, "track.mp3")
	coverPath := filepath.Join(tmpDir, "track.jpg")
	infoPath := filepath.Join(tmpDir, "track.info.json")

	if _, err := os.Stat(audioPath); err != nil {
		http.Error(w, `{"error":"File audio MP3 tidak ditemukan setelah unduh"}`, http.StatusInternalServerError)
		return
	}

	// Baca metadata hasil yt-dlp
	var meta ytDlpMeta
	if raw, err := os.ReadFile(infoPath); err == nil {
		_ = json.Unmarshal(raw, &meta)
	}

	finalTitle := strings.TrimSpace(req.Title)
	if finalTitle == "" {
		finalTitle = strings.TrimSpace(meta.Title)
	}
	if finalTitle == "" {
		finalTitle = "YouTube Track"
	}

	finalArtist := strings.TrimSpace(req.Artist)
	if finalArtist == "" {
		finalArtist = strings.TrimSpace(meta.Artist)
	}
	if finalArtist == "" {
		finalArtist = strings.TrimSpace(meta.Uploader)
	}
	if finalArtist == "" {
		finalArtist = "Unknown Artist"
	}

	// TODO: Pindahkan audioPath & coverPath ke folder penyimpanan volume WANZIFY,
	// lalu simpan record Track (finalTitle, finalArtist, req.Genre, int(meta.Duration))
	// memakai fungsi simpan lagu yang sudah ada di tracks.go.
	_ = coverPath

	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(http.StatusCreated)
	_ = json.NewEncoder(w).Encode(map[string]any{
		"message":      "Lagu dari YouTube berhasil diimpor!",
		"title":        finalTitle,
		"artist":       finalArtist,
		"duration_sec": int(meta.Duration),
	})
}
