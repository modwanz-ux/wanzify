#!/usr/bin/env bash
set -euo pipefail

echo "=========================================="
echo "   WANZIFY - Verifikasi Lingkungan FASE 2"
echo "=========================================="

PASS=0
FAIL=0

check_cmd() {
  local name="$1"
  local cmd="$2"
  if command -v "$cmd" >/dev/null 2>&1; then
    local ver
    ver=$($cmd --version 2>&1 | head -n 1 || true)
    echo "[OK]   $name: $ver"
    PASS=$((PASS + 1))
  else
    echo "[GAGAL] $name ($cmd) tidak ditemukan!"
    FAIL=$((FAIL + 1))
  fi
}

# Cek Go secara terpisah karena format flag-nya 'go version'
if command -v go >/dev/null 2>&1; then
  echo "[OK]   Go: $(go version)"
  PASS=$((PASS + 1))
else
  echo "[GAGAL] Go tidak ditemukan!"
  FAIL=$((FAIL + 1))
fi

check_cmd "SQLite3" "sqlite3"
check_cmd "FFmpeg" "ffmpeg"
check_cmd "FFprobe" "ffprobe"
check_cmd "Cloudflared" "cloudflared"
check_cmd "tmux" "tmux"
check_cmd "Git" "git"
check_cmd "jq" "jq"

# Uji dukungan FTS5 (Full-Text Search) pada SQLite3
if sqlite3 :memory: "CREATE VIRTUAL TABLE t USING fts5(title);" >/dev/null 2>&1; then
  echo "[OK]   SQLite FTS5 aktif (pencarian lagu cepat didukung)."
  PASS=$((PASS + 1))
else
  echo "[GAGAL] SQLite FTS5 tidak tersedia!"
  FAIL=$((FAIL + 1))
fi

# Cek struktur direktori data & ruang kosong
DATA_DIR="$HOME/wanzify-data"
if [ -d "$DATA_DIR/volumes/vol_internal" ] && [ -f "$DATA_DIR/.env" ]; then
  FREE_SPACE=$(df -h "$DATA_DIR" | awk 'NR==2 {print $4}')
  echo "[OK]   Direktori data & .env siap (Sisa ruang disk: $FREE_SPACE)."
  PASS=$((PASS + 1))
else
  echo "[GAGAL] Direktori $DATA_DIR atau .env belum terbentuk!"
  FAIL=$((FAIL + 1))
fi

echo "------------------------------------------"
echo "Hasil: $PASS lulus, $FAIL gagal."

if [ "$FAIL" -gt 0 ]; then
  echo "Perbaiki item [GAGAL] terlebih dahulu sebelum lanjut ke FASE 3."
  exit 1
fi

echo "Lingkungan Termux 100% SIAP untuk FASE 3!"
