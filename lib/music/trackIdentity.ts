export type TrackVariant =
  | "original"
  | "dj_remix"
  | "slow_remix"
  | "funkot"
  | "nightcore"
  | "speedup"
  | "slowdown"
  | "cover"
  | "live"
  | "acoustic"
  | "instrumental";

export interface TrackLike {
  id?: string;
  videoId?: string;
  title?: string;
  artist?: string;
  uploader?: string;
  author?: string;
  album?: string | { name?: string; albumId?: string };
  thumbnail?: string;
  artwork?: string;
  duration?: number;
  isrc?: string;
  source?: string;
  [key: string]: unknown;
}

export interface CanonicalTrackInfo {
  canonicalId: string;
  videoId: string;
  title: string;
  artist: string;
  uploader: string;
  albumName: string;
  variant: TrackVariant;
  thumbnail: string;
  duration: number;
  verified: boolean;
  source: string;
}

export interface VerifiedServerMetadata {
  verified: boolean;
  canonicalId: string;
  videoId: string;
  title: string;
  artist: string;
  uploader: string;
  variant: TrackVariant;
  thumbnail: string;
  message?: string;
}

/** Placeholder WANZIFY konsisten (tidak pernah mempertahankan cover lagu sebelumnya) */
export const WANZIFY_PLACEHOLDER_ARTWORK =
  "data:image/svg+xml;utf8," +
  encodeURIComponent(
    `<svg xmlns="http://www.w3.org/2000/svg" width="256" height="256" viewBox="0 0 256 256">` +
      `<defs><linearGradient id="g" x1="0" y1="0" x2="1" y2="1">` +
      `<stop offset="0%" stop-color="#18181B"/><stop offset="100%" stop-color="#09090B"/>` +
      `</linearGradient><linearGradient id="w" x1="0" y1="0" x2="1" y2="1">` +
      `<stop offset="0%" stop-color="#A855F7"/><stop offset="100%" stop-color="#EC4899"/>` +
      `</linearGradient></defs>` +
      `<rect width="256" height="256" rx="44" fill="url(#g)"/>` +
      `<rect x="78" y="106" width="14" height="44" rx="7" fill="url(#w)"/>` +
      `<rect x="104" y="80" width="14" height="96" rx="7" fill="url(#w)"/>` +
      `<rect x="130" y="64" width="14" height="128" rx="7" fill="url(#w)"/>` +
      `<rect x="156" y="92" width="14" height="72" rx="7" fill="url(#w)"/>` +
      `</svg>`
  );

const VERIFY_CACHE_KEY = "wanzify_verified_meta_cache_v1";
const MAX_VERIFY_CACHE = 100;
const KNOWN_BAD_SEED_MAP: Record<string, { matchTitle: RegExp; fixedVideoId: string; fixedDuration?: number }> = {
  UceaB4D0jpo: { matchTitle: /starboy/i, fixedVideoId: "34Na4j8AVgA", fixedDuration: 274 },
};

export function isValidYouTubeId(id?: string | null): boolean {
  return typeof id === "string" && /^[A-Za-z0-9_-]{11}$/.test(id.trim());
}

export function extractYouTubeVideoIdFromUrl(url?: string | null): string {
  if (!url || typeof url !== "string") return "";
  const m = url.match(/(?:\/vi\/|\/vi_webp\/|[?&]v=|youtu\.be\/)([A-Za-z0-9_-]{11})/);
  return m ? m[1] : "";
}

export function detectTrackVariant(title: string, artist = ""): TrackVariant {
  const s = `${title} ${artist}`.toLowerCase();
  if (/\b(?:instrumental|minus\s*one|karaoke\s*version|no\s*vocals?|off\s*vocal)\b/.test(s)) return "instrumental";
  if (/\b(?:funkot|jedag\s*jedug|jj\s*viral|mengkane|breakbeat\s*indo|koplo)\b/.test(s)) return "funkot";
  if (/\b(?:nightcore)\b/.test(s)) return "nightcore";
  if (/\b(?:sped\s*up|speed\s*up|fast\s*version)\b/.test(s)) return "speedup";
  if (/\b(?:slow\s*remix|slow\s*bass|dj\s*slow)\b/.test(s)) return "slow_remix";
  if (/\b(?:slowed|slow\s*down|daycore|reverb)\b/.test(s)) return "slowdown";
  if (/\b(?:dj|remix|full\s*bass|mashup|bootleg|club\s*mix)\b/.test(s)) return "dj_remix";
  if (/\b(?:live\s*(?:at|in|from|performance|session|concert|version)?|konser|panggung|stage)\b/.test(s)) return "live";
  if (/\b(?:acoustic|akustik|unplugged)\b/.test(s)) return "acoustic";
  if (/\b(?:cover)\b/.test(s)) return "cover";
  return "original";
}

function stableSimpleHash(input: string): string {
  let h = 2166136261;
  for (let i = 0; i < input.length; i++) {
    h ^= input.charCodeAt(i);
    h = Math.imul(h, 16777619);
  }
  return (h >>> 0).toString(36);
}

export function getCanonicalTrackId(track: TrackLike | null | undefined): string {
  if (!track) return "";
  if (isValidYouTubeId(track.videoId)) return `yt:${track.videoId!.trim()}`;
  if (typeof track.id === "string" && track.id.trim().length > 0) {
    const cleanId = track.id.trim();
    if (isValidYouTubeId(cleanId)) return `yt:${cleanId}`;
    return `id:${cleanId}`;
  }
  const fromThumb = extractYouTubeVideoIdFromUrl(track.thumbnail || track.artwork);
  if (fromThumb) return `yt:${fromThumb}`;
  const sig = `${String(track.title || "").trim().toLowerCase()}|${String(track.artist || "").trim().toLowerCase()}|${Math.round(Number(track.duration) || 0)}`;
  return sig.length > 2 ? `local:${stableSimpleHash(sig)}` : "";
}

/** Validasi cover art agar TIDAK pernah memakai poster dari lagu lain */
export function verifyTrackArtwork(videoId: string, rawArtwork?: string | null): string {
  const art = typeof rawArtwork === "string" ? rawArtwork.trim() : "";
  const hasYtId = isValidYouTubeId(videoId);

  if (art) {
    const embeddedYtId = extractYouTubeVideoIdFromUrl(art);
    // Tolak keras jika URL thumbnail milik videoId lain!
    if (hasYtId && embeddedYtId && embeddedYtId !== videoId) {
      return `https://i.ytimg.com/vi/${videoId}/hqdefault.jpg`;
    }
    if (/^(?:https?:\/\/|data:image\/|blob:|\/)/i.test(art)) {
      return art;
    }
  }

  if (hasYtId) {
    return `https://i.ytimg.com/vi/${videoId}/hqdefault.jpg`;
  }
  return WANZIFY_PLACEHOLDER_ARTWORK;
}

/** Normalisasi & perbaikan otomatis track (termasuk artwork mismatch & bad seed ID) */
export function verifyAndNormalizeTrack<T extends TrackLike>(raw: T): T {
  if (!raw || typeof raw !== "object") return raw;
  const copy: TrackLike = { ...raw };

  let vid = typeof copy.videoId === "string" ? copy.videoId.trim() : "";
  const titleStr = typeof copy.title === "string" ? copy.title.trim() : "";

  if (vid && KNOWN_BAD_SEED_MAP[vid] && KNOWN_BAD_SEED_MAP[vid].matchTitle.test(titleStr)) {
    const fix = KNOWN_BAD_SEED_MAP[vid];
    vid = fix.fixedVideoId;
    copy.videoId = vid;
    if (fix.fixedDuration && (!copy.duration || Number(copy.duration) === 230)) {
      copy.duration = fix.fixedDuration;
    }
  }

  const rawArt = typeof copy.thumbnail === "string" ? copy.thumbnail : typeof copy.artwork === "string" ? copy.artwork : "";
  const safeArt = verifyTrackArtwork(vid, rawArt);
  if (typeof copy.thumbnail === "string" || vid) {
    copy.thumbnail = safeArt;
  }
  if (typeof copy.artwork === "string") {
    copy.artwork = safeArt;
  }

  return copy as T;
}

export function buildCanonicalTrackInfo(track: TrackLike | null | undefined): CanonicalTrackInfo | null {
  if (!track) return null;
  const fixed = verifyAndNormalizeTrack(track);
  const videoId = isValidYouTubeId(fixed.videoId)
    ? fixed.videoId!.trim()
    : extractYouTubeVideoIdFromUrl(fixed.thumbnail || fixed.artwork);
  const canonicalId = getCanonicalTrackId(fixed);
  const rawTitle = typeof fixed.title === "string" ? fixed.title.trim() : "";
  const rawArtist = typeof fixed.artist === "string" ? fixed.artist.trim() : "";
  const rawUploader =
    typeof fixed.uploader === "string" && fixed.uploader.trim()
      ? fixed.uploader.trim()
      : typeof fixed.author === "string" && fixed.author.trim()
        ? fixed.author.trim()
        : rawArtist;

  const albumName =
    typeof fixed.album === "string"
      ? fixed.album.trim()
      : fixed.album && typeof fixed.album === "object" && typeof fixed.album.name === "string"
        ? fixed.album.name.trim()
        : "";

  const thumbnail = verifyTrackArtwork(videoId, fixed.thumbnail || fixed.artwork);
  const variant = detectTrackVariant(rawTitle, rawArtist);
  const duration = Number.isFinite(Number(fixed.duration)) ? Math.max(0, Math.round(Number(fixed.duration))) : 0;

  return {
    canonicalId,
    videoId,
    title: rawTitle || "Data belum tersedia",
    artist: rawArtist || rawUploader || "Data belum tersedia",
    uploader: rawUploader || "Data belum tersedia",
    albumName,
    variant,
    thumbnail,
    duration,
    verified: Boolean(canonicalId && rawTitle),
    source: videoId ? "youtube" : String(fixed.source || "upload"),
  };
}

/** Siarkan satu sumber kebenaran lagu aktif ke seluruh komponen Web + Android */
export function publishActiveTrack(track: TrackLike | null | undefined): CanonicalTrackInfo | null {
  if (typeof window === "undefined") return null;
  const info = buildCanonicalTrackInfo(track);
  const win = window as unknown as Record<string, unknown>;
  win.__wanzifyActiveTrack = info;

  try {
    const nb = win.WanzifyNative as Record<string, (...args: unknown[]) => void> | undefined;
    if (nb && typeof nb.setActiveTrackId === "function") {
      nb.setActiveTrackId(info?.canonicalId || "");
    }
  } catch {
    // ignore
  }

  try {
    window.dispatchEvent(new CustomEvent("wanzify:active-track", { detail: info }));
  } catch {
    // ignore
  }
  return info;
}

/** Verifikasi metadata resmi berdasarkan unique videoId (dengan cache LRU) */
export async function verifyTrackViaServer(
  videoId: string,
  signal?: AbortSignal
): Promise<VerifiedServerMetadata | null> {
  if (!isValidYouTubeId(videoId)) return null;
  const cacheKey = `yt:${videoId}`;

  try {
    const raw = localStorage.getItem(VERIFY_CACHE_KEY);
    if (raw) {
      const db = JSON.parse(raw) as Record<string, { data: VerifiedServerMetadata; ts: number }>;
      const hit = db[cacheKey];
      if (hit && hit.data && Date.now() - hit.ts < 7 * 24 * 60 * 60 * 1000) {
        return hit.data;
      }
    }
  } catch {
    // ignore
  }

  try {
    const res = await fetch(`/api/music/verify?videoId=${encodeURIComponent(videoId)}`, { signal });
    if (!res.ok) return null;
    const data = (await res.json()) as VerifiedServerMetadata;
    if (!data || !data.verified) return null;

    try {
      const raw = localStorage.getItem(VERIFY_CACHE_KEY);
      const db = raw ? (JSON.parse(raw) as Record<string, { data: VerifiedServerMetadata; ts: number }>) : {};
      const keys = Object.keys(db);
      if (keys.length >= MAX_VERIFY_CACHE && !db[cacheKey]) {
        delete db[keys[0]];
      }
      db[cacheKey] = { data, ts: Date.now() };
      localStorage.setItem(VERIFY_CACHE_KEY, JSON.stringify(db));
    } catch {
      // ignore
    }
    return data;
  } catch {
    return null;
  }
}

/** Perbaiki cache localStorage secara sinkron agar Home, Playlist, Favorite, Recently Played, & Queue bersih */
export function sanitizeStoredTracksInLocalStorage(): void {
  if (typeof window === "undefined") return;
  try {
    const patchNode = (node: unknown): boolean => {
      if (!node || typeof node !== "object") return false;
      let changed = false;
      if (Array.isArray(node)) {
        for (const item of node) {
          if (patchNode(item)) changed = true;
        }
        return changed;
      }
      const rec = node as Record<string, unknown>;

      if (typeof rec.videoId === "string" && isValidYouTubeId(rec.videoId)) {
        const title = typeof rec.title === "string" ? rec.title : "";
        const bad = KNOWN_BAD_SEED_MAP[rec.videoId];
        if (bad && bad.matchTitle.test(title)) {
          rec.videoId = bad.fixedVideoId;
          if (bad.fixedDuration && Number(rec.duration) === 230) {
            rec.duration = bad.fixedDuration;
          }
          changed = true;
        }

        if (typeof rec.thumbnail === "string") {
          const safeArt = verifyTrackArtwork(rec.videoId as string, rec.thumbnail);
          if (safeArt !== rec.thumbnail) {
            rec.thumbnail = safeArt;
            changed = true;
          }
        }
      }

      if (typeof rec.lyricsGlobalOffsetMs === "number" && Math.abs(rec.lyricsGlobalOffsetMs) > 15000) {
        rec.lyricsGlobalOffsetMs = 0;
        changed = true;
      }

      for (const key of Object.keys(rec)) {
        if (rec[key] && typeof rec[key] === "object") {
          if (patchNode(rec[key])) changed = true;
        }
      }
      return changed;
    };

    for (let i = 0; i < window.localStorage.length; i++) {
      const k = window.localStorage.key(i);
      if (!k || k.startsWith("wanzify_verified_meta")) continue;
      const raw = window.localStorage.getItem(k);
      if (!raw || raw.length < 2) continue;
      if (raw[0] !== "{" && raw[0] !== "[") continue;
      if (raw.indexOf("videoId") === -1 && raw.indexOf("lyricsGlobalOffsetMs") === -1) continue;
      try {
        const parsed = JSON.parse(raw);
        if (patchNode(parsed)) {
          window.localStorage.setItem(k, JSON.stringify(parsed));
        }
      } catch {
        // ignore
      }
    }
  } catch {
    // ignore
  }
}
