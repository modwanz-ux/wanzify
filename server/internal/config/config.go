package config

import (
	"os"
	"strconv"
	"strings"

	"github.com/joho/godotenv"
)

type Config struct {
	AppEnv          string
	ServerHost      string
	ServerPort      string
	JWTSecret       string
	JWTExpireHours  int
	DBPath          string
	StagingDir      string
	BackupDir       string
	StorageVolumes  map[string]string
	MinFreeSpaceMB  int
	MaxUploadSizeMB int64
	ChunkSizeBytes  int64
	RateLimitPerMin int
}

func Load() (*Config, error) {
	_ = godotenv.Load(".env")

	volumes := make(map[string]string)
	rawVols := os.Getenv("STORAGE_VOLUMES")
	for _, pair := range strings.Split(rawVols, ",") {
		kv := strings.SplitN(strings.TrimSpace(pair), "=", 2)
		if len(kv) == 2 {
			volumes[kv[0]] = kv[1]
		}
	}

	return &Config{
		AppEnv:          getEnv("APP_ENV", "production"),
		ServerHost:      getEnv("SERVER_HOST", "127.0.0.1"),
		ServerPort:      getEnv("SERVER_PORT", "8080"),
		JWTSecret:       os.Getenv("JWT_SECRET"),
		JWTExpireHours:  getEnvInt("JWT_EXPIRE_HOURS", 168),
		DBPath:          os.Getenv("DB_PATH"),
		StagingDir:      os.Getenv("STAGING_DIR"),
		BackupDir:       os.Getenv("BACKUP_DIR"),
		StorageVolumes:  volumes,
		MinFreeSpaceMB:  getEnvInt("MIN_FREE_SPACE_MB", 1024),
		MaxUploadSizeMB: int64(getEnvInt("MAX_UPLOAD_SIZE_MB", 200)),
		ChunkSizeBytes:  int64(getEnvInt("CHUNK_SIZE_BYTES", 1048576)),
		RateLimitPerMin: getEnvInt("RATE_LIMIT_REQ_PER_MIN", 120),
	}, nil
}

func getEnv(key, fallback string) string {
	if v := os.Getenv(key); v != "" {
		return v
	}
	return fallback
}

func getEnvInt(key string, fallback int) int {
	if v, err := strconv.Atoi(os.Getenv(key)); err == nil {
		return v
	}
	return fallback
}
