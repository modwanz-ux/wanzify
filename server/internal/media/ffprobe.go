package media

import (
	"encoding/json"
	"os/exec"
	"strconv"
	"strings"
)

type Metadata struct {
	Title       string
	Artist      string
	Album       string
	DurationSec int
}

type ffprobeOutput struct {
	Format struct {
		Duration string            `json:"duration"`
		Tags     map[string]string `json:"tags"`
	} `json:"format"`
}

func ExtractMetadata(filePath, fallbackTitle string) Metadata {
	meta := Metadata{
		Title:  fallbackTitle,
		Artist: "Unknown Artist",
		Album:  "Unknown Album",
	}

	cmd := exec.Command("ffprobe", "-v", "quiet", "-print_format", "json", "-show_format", filePath)
	out, err := cmd.Output()
	if err != nil {
		return meta
	}

	var parsed ffprobeOutput
	if err := json.Unmarshal(out, &parsed); err != nil {
		return meta
	}

	if d, err := strconv.ParseFloat(parsed.Format.Duration, 64); err == nil {
		meta.DurationSec = int(d)
	}

	for k, v := range parsed.Format.Tags {
		v = strings.TrimSpace(v)
		if v == "" {
			continue
		}
		switch strings.ToLower(k) {
		case "title":
			meta.Title = v
		case "artist":
			meta.Artist = v
		case "album":
			meta.Album = v
		}
	}

	return meta
}
