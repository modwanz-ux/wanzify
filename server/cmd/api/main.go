package main

import (
	"encoding/json"
	"fmt"
	"log"
	"net/http"
	"time"

	"wanzify-server/internal/auth"
	"wanzify-server/internal/config"
	"wanzify-server/internal/database"
	"wanzify-server/internal/handlers"
)

func main() {
	cfg, err := config.Load()
	if err != nil {
		log.Fatalf("Gagal memuat konfigurasi: %v", err)
	}

	db, err := database.Init(cfg.DBPath)
	if err != nil {
		log.Fatalf("Gagal koneksi database: %v", err)
	}
	defer db.Close()

	authHandler := &handlers.AuthHandler{DB: db, Cfg: cfg}
	trackHandler := &handlers.TrackHandler{DB: db, Cfg: cfg}

	mux := http.NewServeMux()
	mux.HandleFunc("GET /api/health", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		json.NewEncoder(w).Encode(map[string]any{
			"status":    "ok",
			"service":   "wanzify-server",
			"env":       cfg.AppEnv,
			"volumes":   len(cfg.StorageVolumes),
			"timestamp": time.Now().Format(time.RFC3339),
		})
	})

	// Endpoint Autentikasi
	mux.HandleFunc("POST /api/auth/register", authHandler.Register)
	mux.HandleFunc("POST /api/auth/login", authHandler.Login)
	mux.HandleFunc("GET /api/auth/me", auth.RequireAuth(cfg.JWTSecret, authHandler.Me))

	// Endpoint Lagu (Upload, List/Search FTS5, Streaming, Cover, & Delete)
	mux.HandleFunc("POST /api/tracks/upload", auth.RequireAuth(cfg.JWTSecret, trackHandler.Upload))
	mux.HandleFunc("GET /api/tracks", trackHandler.List)
	mux.HandleFunc("GET /api/tracks/{id}/stream", trackHandler.Stream)
	mux.HandleFunc("GET /api/tracks/{id}/cover", trackHandler.Cover)
	mux.HandleFunc("DELETE /api/tracks/{id}", auth.RequireAuth(cfg.JWTSecret, trackHandler.Delete))

	// Web UI Pemutar Musik
	mux.Handle("GET /", http.FileServer(http.Dir("web")))

	addr := fmt.Sprintf("%s:%s", cfg.ServerHost, cfg.ServerPort)
	log.Printf("Wanzify Server berjalan di http://%s", addr)
	if err := http.ListenAndServe(addr, mux); err != nil {
		log.Fatalf("Server berhenti: %v", err)
	}
}
