#!/usr/bin/env bash
set -euo pipefail

echo "=========================================="
echo "   WANZIFY - Setup Lingkungan Termux"
echo "=========================================="

# 1. Perbarui daftar paket dan sistem dasar Termux
echo "[1/6] Memperbarui repositori dan paket Termux..."
pkg update -y
pkg upgrade -y

# 2. Instal seluruh dependensi backend, database, audio, dan tunnel
echo "[2/6] Menginstal Go, SQLite, FFmpeg, Cloudflared, tmux, dan utilitas..."
pkg install -y \
  golang \
  sqlite \
  ffmpeg \
  cloudflared \
  tmux \
  git \
  curl \
  jq \
  openssl-tool \
  clang

# 3. Meminta izin akses penyimpanan Android (Internal / SD Card)
echo "[3/6] Menyiapkan akses penyimpanan Android..."
if [ ! -d "$HOME/storage" ]; then
  termux-setup-storage
  echo " -> Izinkan pop-up akses penyimpanan di layar Android kamu, lalu tunggu 3 detik..."
  sleep 3
else
  echo " -> Folder ~/storage sudah aktif."
fi

# 4. Membuat struktur direktori data & storage pool WANZIFY
echo "[4/6] Membuat direktori data WANZIFY di $HOME/wanzify-data..."
DATA_DIR="$HOME/wanzify-data"
mkdir -p \
  "$DATA_DIR/db" \
  "$DATA_DIR/staging" \
  "$DATA_DIR/volumes/vol_internal" \
  "$DATA_DIR/covers" \
  "$DATA_DIR/avatars" \
  "$DATA_DIR/backups" \
  "$DATA_DIR/logs"

# 5. Membuat file .env otomatis dengan JWT_SECRET acak yang aman
echo "[5/6] Menyiapkan konfigurasi .env server..."
ENV_FILE="$DATA_DIR/.env"
if [ ! -f "$ENV_FILE" ]; then
  RANDOM_SECRET=$(openssl rand -hex 32)
  cat > "$ENV_FILE" <<EOF
APP_ENV=production
SERVER_HOST=127.0.0.1
SERVER_PORT=8080
JWT_SECRET=${RANDOM_SECRET}
JWT_EXPIRE_HOURS=168
DB_PATH=${DATA_DIR}/db/wanzify.db
STAGING_DIR=${DATA_DIR}/staging
BACKUP_DIR=${DATA_DIR}/backups
STORAGE_VOLUMES=vol_internal=${DATA_DIR}/volumes/vol_internal
MIN_FREE_SPACE_MB=1024
MAX_UPLOAD_SIZE_MB=200
CHUNK_SIZE_BYTES=1048576
RATE_LIMIT_REQ_PER_MIN=120
GITHUB_GIST_ID=
GITHUB_TOKEN=
EOF
  chmod 600 "$ENV_FILE"
  echo " -> File .env dibuat dengan JWT_SECRET acak (izin 600)."
else
  echo " -> File .env sudah ada, tidak ditimpa."
fi

# 6. Konfigurasi variabel Go di ~/.bashrc agar permanen
echo "[6/6] Mengatur environment Go di ~/.bashrc..."
if ! grep -q "GOPATH=" "$HOME/.bashrc" 2>/dev/null; then
  cat >> "$HOME/.bashrc" <<'EOF'

# WANZIFY Go Environment
export GOPATH="$HOME/go"
export PATH="$PATH:$GOPATH/bin"
export CGO_ENABLED=1
EOF
fi

echo "=========================================="
echo "  INSTALASI FASE 2 SELESAI!"
echo "  Jalankan: source ~/.bashrc"
echo "  Lalu uji dengan: bash server/scripts/verify-env.sh"
echo "=========================================="
