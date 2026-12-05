#!/data/data/com.termux/files/usr/bin/bash

# Bersihkan proses lama agar tidak kena error "address already in use"
echo "[1/3] Membersihkan proses lama di port 8080..."
killall -9 main 2>/dev/null
pkill -9 -f "go-build" 2>/dev/null
pkill -9 -f "cloudflared" 2>/dev/null
sleep 1

# Aktifkan wake-lock agar tidak mati saat layar terkunci
termux-wake-lock 2>/dev/null

# Pastikan semua proses berhenti bersih saat menekan CTRL+C
cleanup() {
  echo ""
  echo "Mematikan Wanzify Server & Cloudflare Tunnel..."
  kill $SERVER_PID 2>/dev/null
  killall -9 main 2>/dev/null
  pkill -9 -f "cloudflared" 2>/dev/null
  termux-wake-unlock 2>/dev/null
  exit 0
}
trap cleanup SIGINT SIGTERM

# Jalankan Server Go di latar belakang
echo "[2/3] Menyalakan Wanzify Server (Go + SQLite FTS5)..."
cd "$(dirname "$0")/server" || exit 1
CGO_ENABLED=1 go run -tags "fts5" ./cmd/api/main.go > ../server.log 2>&1 &
SERVER_PID=$!

# Tunggu server siap (maksimal 10 detik)
for i in {1..10}; do
  if curl -s http://127.0.0.1:8080/api/health >/dev/null 2>&1; then
    echo "✓ Server aktif di http://127.0.0.1:8080"
    break
  fi
  sleep 1
done

# Jalankan Cloudflare Tunnel di layar utama
echo "[3/3] Membuka Cloudflare Tunnel (Tekan CTRL+C untuk berhenti)..."
cloudflared tunnel --url http://127.0.0.1:8080
