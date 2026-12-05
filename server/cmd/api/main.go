package main

import (
	"encoding/json"
	"fmt"
	"log"
	"net/http"
	"time"

	"wanzify-server/internal/config"
	"wanzify-server/internal/database"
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

	addr := fmt.Sprintf("%s:%s", cfg.ServerHost, cfg.ServerPort)
	log.Printf("Wanzify Server berjalan di http://%s", addr)
	if err := http.ListenAndServe(addr, mux); err != nil {
		log.Fatalf("Server berhenti: %v", err)
	}
}
