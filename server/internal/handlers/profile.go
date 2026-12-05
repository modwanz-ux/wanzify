package handlers

import (
	"encoding/json"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strings"

	"wanzify-server/internal/config"
)

type ProfileHandler struct {
	Cfg *config.Config
}

func (h *ProfileHandler) avatarDir() string {
	for _, v := range h.Cfg.StorageVolumes {
		return filepath.Join(v, "avatars")
	}
	return "avatars"
}

func sanitizeUsername(u string) string {
	u = strings.ToLower(strings.TrimSpace(u))
	var b strings.Builder
	for _, r := range u {
		if (r >= 'a' && r <= 'z') || (r >= '0' && r <= '9') || r == '_' || r == '-' {
			b.WriteRune(r)
		}
	}
	return b.String()
}

func (h *ProfileHandler) UploadAvatar(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/json")
	username := sanitizeUsername(getUsernameFromToken(r))
	if username == "" {
		w.WriteHeader(http.StatusUnauthorized)
		json.NewEncoder(w).Encode(map[string]string{"error": "tidak terautentikasi"})
		return
	}

	r.Body = http.MaxBytesReader(w, r.Body, 5<<20) // maks 5MB
	if err := r.ParseMultipartForm(5 << 20); err != nil {
		w.WriteHeader(http.StatusBadRequest)
		json.NewEncoder(w).Encode(map[string]string{"error": "ukuran avatar maksimal 5MB"})
		return
	}

	file, _, err := r.FormFile("avatar")
	if err != nil {
		w.WriteHeader(http.StatusBadRequest)
		json.NewEncoder(w).Encode(map[string]string{"error": "field 'avatar' tidak ditemukan"})
		return
	}
	defer file.Close()

	dir := h.avatarDir()
	_ = os.MkdirAll(dir, 0755)
	dest := filepath.Join(dir, username+".jpg")

	out, err := os.Create(dest)
	if err != nil {
		w.WriteHeader(http.StatusInternalServerError)
		json.NewEncoder(w).Encode(map[string]string{"error": "gagal menyimpan avatar"})
		return
	}
	_, err = io.Copy(out, file)
	out.Close()
	if err != nil {
		w.WriteHeader(http.StatusInternalServerError)
		json.NewEncoder(w).Encode(map[string]string{"error": "gagal menulis file avatar"})
		return
	}

	json.NewEncoder(w).Encode(map[string]string{
		"message":    "avatar berhasil diperbarui",
		"avatar_url": "/api/users/" + username + "/avatar",
	})
}

func (h *ProfileHandler) DeleteAvatar(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/json")
	username := sanitizeUsername(getUsernameFromToken(r))
	if username == "" {
		w.WriteHeader(http.StatusUnauthorized)
		json.NewEncoder(w).Encode(map[string]string{"error": "tidak terautentikasi"})
		return
	}
	_ = os.Remove(filepath.Join(h.avatarDir(), username+".jpg"))
	json.NewEncoder(w).Encode(map[string]string{"message": "avatar dihapus"})
}

func (h *ProfileHandler) GetAvatar(w http.ResponseWriter, r *http.Request) {
	username := sanitizeUsername(r.PathValue("username"))
	if username == "" {
		http.NotFound(w, r)
		return
	}
	p := filepath.Join(h.avatarDir(), username+".jpg")
	if _, err := os.Stat(p); err != nil {
		http.NotFound(w, r)
		return
	}
	w.Header().Set("Content-Type", "image/jpeg")
	w.Header().Set("Cache-Control", "no-cache")
	http.ServeFile(w, r, p)
}
