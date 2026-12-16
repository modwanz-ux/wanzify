export type VariantType =
  | "original"
  | "speedup"
  | "slowdown"
  | "dj_remix"
  | "cover"
  | "acoustic"
  | "instrumental";

export interface ServerLyricLine {
  t: number; // milliseconds
  l: string;
}

export interface LyricCandidate {
  id: string;
  trackName: string;
  artistName: string;
  albumName: string;
  duration: number;
  syncedLyrics: string;
  plainLyrics: string;
  isSynced: boolean;
  source: string;
  score: number;
}

export interface UniversalLyricsResult {
  found: boolean;
  status: "ready" | "unavailable";
  variant: VariantType;
  normalized: { title: string; artist: string };
  best: LyricCandidate | null;
  candidates: LyricCandidate[];
}

interface NormalizedQuery {
  rawTitle: string;
  rawArtist: string;
  coreTitle: string;
  coreArtist: string;
  altArtist: string;
  variant: VariantType;
  searchQueries: string[];
}

const VARIANT_STRIP_PATTERNS: RegExp[] = [
  /[\(\[\{][^)\]}]*(?:official|music\s*video|lyric|lirik|audio|visualizer|mv|hd|4k|hq|video\s*klip|live|remaster|version|ver\.|edit|remix|slowed|reverb|sped\s*up|speed\s*up|nightcore|cover|acoustic|akustik|karaoke|instrumental|tiktok|viral|full\s*bass|jedag\s*jedug|bass\s*boost|8d|breakbeat|koplo|funkot|mengkane|terbaru|20\d{2})[^)\]}]*[\)\]\}]/gi,
  /\b(?:dj|remix|slow\s*remix|full\s*bass|jedag\s*jedug|jj|mengkane|funkot|breakbeat|koplo|sped\s*up|speed\s*up|slowed(?:\s*\+?\s*reverb)?|slow\s*down|reverb|nightcore|daycore|8d\s*audio|bass\s*boosted|acoustic|akustik|cover(?:\s*by)?|viral\s*tiktok|tiktok\s*viral|lagu\s*tiktok|tiktok|lirik\s*lagu|lirik|lyrics|official\s*(?:music\s*)?(?:video|audio)|visualizer|video\s*klip|mv|hd|4k|hq|terbaru|new\s*version)\b/gi,
  /\s*(?:\||\/\/|•)\s*.*$/g,
];

function detectVariant(text: string): VariantType {
  const s = text.toLowerCase();
  if (/\b(?:sped\s*up|speed\s*up|nightcore|fast\s*version|chipmunk)\b/.test(s)) return "speedup";
  if (/\b(?:slowed|slow\s*down|slow\s*remix|slow\s*bass|daycore|reverb)\b/.test(s)) return "slowdown";
  if (/\b(?:dj|remix|full\s*bass|jedag\s*jedug|mengkane|funkot|breakbeat|koplo|tiktok|viral|mashup)\b/.test(s)) return "dj_remix";
  if (/\b(?:acoustic|akustik|unplugged)\b/.test(s)) return "acoustic";
  if (/\b(?:cover)\b/.test(s)) return "cover";
  if (/\b(?:instrumental|karaoke|minus\s*one)\b/.test(s)) return "instrumental";
  return "original";
}

function cleanText(input: string): string {
  let out = String(input || "");
  for (const rx of VARIANT_STRIP_PATTERNS) {
    out = out.replace(rx, " ");
  }
  return out
    .replace(/\b(?:feat\.?|ft\.?|featuring|prod\.?\s*by)\b.*$/i, " ")
    .replace(/[\(\[\{\)\]\}]/g, " ")
    .replace(/[_#~*]+/g, " ")
    .replace(/\s*[-:–—]\s*$/g, "")
    .replace(/^\s*[-:–—]\s*/g, "")
    .replace(/\s+/g, " ")
    .trim();
}

function cleanArtist(input: string): string {
  const cleaned = String(input || "")
    .replace(/\s*-\s*topic$/i, "")
    .replace(/\b(?:vevo|official|music|channel|records|entertainment|tv|production|pro|studio|dj|remix|cover)\b/gi, " ")
    .replace(/\b(?:feat\.?|ft\.?|x|&|,)\b.*$/i, "")
    .replace(/\s+/g, " ")
    .trim();
  return cleaned.length >= 2 ? cleaned : String(input || "").trim();
}

function normalizeQuery(rawTitle: string, rawArtist: string): NormalizedQuery {
  const combined = `${rawTitle} ${rawArtist}`;
  const variant = detectVariant(combined);

  let coreTitle = rawTitle.trim();
  let coreArtist =
    rawArtist && rawArtist.trim().toLowerCase() !== "wanzify"
      ? cleanArtist(rawArtist)
      : "";
  let altArtist = "";

  const dashSplit = coreTitle.split(/\s+[-–—]\s+/);
  if (dashSplit.length >= 2) {
    const left = cleanText(dashSplit[0]);
    const right = cleanText(dashSplit.slice(1).join(" - "));
    if (left.length >= 2 && right.length >= 2) {
      const leftArtist = cleanArtist(left);
      if (coreArtist && coreArtist.toLowerCase() !== leftArtist.toLowerCase()) {
        altArtist = coreArtist;
      }
      coreArtist = leftArtist;
      coreTitle = right;
    }
  }

  coreTitle = cleanText(coreTitle).replace(/^(?:dj\s+|lagu\s+)/i, "").trim();
  if (coreTitle.length < 2) coreTitle = cleanText(rawTitle) || rawTitle.trim();

  const queries = new Set<string>();
  if (coreTitle && coreArtist) queries.add(`${coreTitle} ${coreArtist}`);
  if (coreTitle && altArtist) queries.add(`${coreTitle} ${altArtist}`);
  if (coreTitle) queries.add(coreTitle);

  return {
    rawTitle,
    rawArtist,
    coreTitle,
    coreArtist,
    altArtist,
    variant,
    searchQueries: Array.from(queries).slice(0, 3),
  };
}

function tokenize(str: string): string[] {
  return str
    .toLowerCase()
    .normalize("NFKD")
    .replace(/[\u0300-\u036f]/g, "")
    .replace(/[^a-z0-9\s]/g, " ")
    .split(/\s+/)
    .filter((w) => w.length >= 2);
}

function tokenSimilarity(a: string, b: string): number {
  const ta = tokenize(a);
  const tb = tokenize(b);
  if (ta.length === 0 || tb.length === 0) return 0;
  const setA = new Set(ta);
  const setB = new Set(tb);
  let overlap = 0;
  for (const tok of setA) {
    if (setB.has(tok)) overlap++;
  }
  const precision = overlap / setA.size;
  const recall = overlap / setB.size;
  if (precision + recall === 0) return 0;
  return (2 * precision * recall) / (precision + recall);
}

export function inspectSyncedLrcQuality(lrc: string): { valid: boolean; lineCount: number; spanSec: number } {
  if (!lrc || !lrc.includes("[")) return { valid: false, lineCount: 0, spanSec: 0 };
  const rows = lrc.split(/\r?\n/);
  const tagRx = /\[(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?\]/g;
  const times: number[] = [];
  const uniqueTexts = new Set<string>();

  for (const row of rows) {
    let m: RegExpExecArray | null;
    tagRx.lastIndex = 0;
    const text = row.replace(tagRx, "").trim();
    if (!text) continue;
    tagRx.lastIndex = 0;
    while ((m = tagRx.exec(row)) !== null) {
      const sec = (parseInt(m[1], 10) || 0) * 60 + (parseInt(m[2], 10) || 0);
      times.push(sec);
      uniqueTexts.add(text.toLowerCase());
    }
  }

  if (times.length < 4 || uniqueTexts.size < 3) {
    return { valid: false, lineCount: times.length, spanSec: 0 };
  }
  times.sort((a, b) => a - b);
  return { valid: times[times.length - 1] - times[0] >= 15, lineCount: times.length, spanSec: times[times.length - 1] - times[0] };
}

const KNOWN_MV_INTRO_OFFSETS_MS: Record<string, number> = {
  "34Na4j8AVgA": 43000, // The Weeknd - Starboy (Official Video) 43s cinematic intro
};

export function getKnownVideoIntroOffsetMs(videoId?: string, lrcDurationSec = 0): number {
  const cleanId = String(videoId || "").trim();
  if (!cleanId) return 0;
  const known = KNOWN_MV_INTRO_OFFSETS_MS[cleanId] || 0;
  if (known <= 0) return 0;
  // Hanya geser jika LRC berasal dari versi studio (bukan yang sudah versi MV panjang)
  if (lrcDurationSec > 0 && lrcDurationSec >= 255) return 0;
  return known;
}

export function isNonVocalLyricLine(text: string, timeMs: number): boolean {
  const s = text.trim();
  if (!s) return true;
  if (/^[♪♫♬♩🎵🎶•·.\-_*~\s()\[\]]+$/.test(s)) return true;
  if (/^[\(\[\s]*(?:intro|outro|instrumental|interlude|music|musik|beat|solo|fade\s*out)[\)\]\s]*$/i.test(s)) {
    return true;
  }
  if (timeMs < 15000 && /^(?:lyrics?\s*by|composed\s*by|written\s*by|prod(?:uced)?\s*by|作词|作曲|编曲)/i.test(s)) {
    return true;
  }
  return false;
}

export function parseLrcToMsLines(lrc: string): ServerLyricLine[] {
  if (!lrc || typeof lrc !== "string") return [];
  let headerOffsetMs = 0;
  const offMatch = lrc.match(/\[offset:\s*([+-]?\d+)\s*\]/i);
  if (offMatch) {
    const parsedOff = parseInt(offMatch[1], 10);
    if (Number.isFinite(parsedOff) && Math.abs(parsedOff) <= 15000) {
      headerOffsetMs = parsedOff;
    }
  }

  const out: ServerLyricLine[] = [];
  const rows = lrc.split(/\r?\n/);
  const tagRegex = /\[(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?\]/g;

  for (const row of rows) {
    const times: number[] = [];
    let m: RegExpExecArray | null;
    tagRegex.lastIndex = 0;
    while ((m = tagRegex.exec(row)) !== null) {
      const min = parseInt(m[1], 10) || 0;
      const sec = parseInt(m[2], 10) || 0;
      const frac = m[3] || "0";
      const ms =
        frac.length === 1
          ? parseInt(frac, 10) * 100
          : frac.length === 2
            ? parseInt(frac, 10) * 10
            : parseInt(frac.slice(0, 3), 10);
      times.push(Math.max(0, min * 60000 + sec * 1000 + ms + headerOffsetMs));
    }
    const text = row.replace(tagRegex, "").trim();
    if (times.length > 0 && text.length > 0) {
      for (const t of times) {
        if (!isNonVocalLyricLine(text, t)) {
          out.push({ t, l: text });
        }
      }
    }
  }

  out.sort((a, b) => a.t - b.t);
  const deduped: ServerLyricLine[] = [];
  for (const item of out) {
    const prev = deduped[deduped.length - 1];
    if (prev && Math.abs(prev.t - item.t) < 120 && prev.l === item.l) continue;
    deduped.push(item);
  }
  return deduped;
}

export function buildPlainFallbackMsLines(plain: string, audioDurationSec: number): ServerLyricLine[] {
  const rawLines = String(plain || "")
    .split(/\r?\n/)
    .map((s) => s.trim())
    .filter((s) => s.length > 0 && !/^\[.*\]$/.test(s));

  if (rawLines.length === 0) return [];
  const totalSec = audioDurationSec > 20 ? audioDurationSec : Math.max(60, rawLines.length * 3.5);
  const startMs = Math.min(8000, totalSec * 1000 * 0.06);
  const usableMs = Math.max(15000, totalSec * 1000 * 0.86);

  const weights = rawLines.map((l) => Math.max(8, l.length));
  const totalWeight = weights.reduce((a, b) => a + b, 0);

  let acc = startMs;
  return rawLines.map((l, idx) => {
    const t = Math.round(acc);
    acc += (weights[idx] / totalWeight) * usableMs;
    return { t, l };
  });
}

export function alignLinesToAudioServer(
  rawLines: ServerLyricLine[],
  audioDurationSec: number,
  lrcDurationSec: number,
  variant: VariantType,
  videoId?: string
): { lines: ServerLyricLine[]; tempoScale: number; introOffsetMs: number } {
  if (rawLines.length === 0) {
    return { lines: rawLines, tempoScale: 1, introOffsetMs: 0 };
  }

  const introOffsetMs = getKnownVideoIntroOffsetMs(videoId, lrcDurationSec);
  let working = rawLines;
  let tempoScale = 1;

  if (introOffsetMs > 0) {
    working = rawLines.map((item) => ({
      t: Math.max(0, item.t + introOffsetMs),
      l: item.l,
    }));
    return { lines: working, tempoScale: 1, introOffsetMs };
  }

  if (audioDurationSec > 15 && lrcDurationSec > 15) {
    const ratio = audioDurationSec / lrcDurationSec;
    const shouldScaleSpeedUp = variant === "speedup" && ratio >= 0.64 && ratio <= 0.95;
    const shouldScaleSlowDown = variant === "slowdown" && ratio >= 1.05 && ratio <= 1.52;
    if (shouldScaleSpeedUp || shouldScaleSlowDown) {
      working = rawLines.map((item) => ({
        t: Math.max(0, Math.round(item.t * ratio)),
        l: item.l,
      }));
      tempoScale = Math.round(ratio * 100) / 100;
    }
  }

  return { lines: working, tempoScale, introOffsetMs: 0 };
}

function scoreCandidate(
  cand: { trackName?: string; artistName?: string; duration?: number; syncedLyrics?: string; plainLyrics?: string },
  norm: NormalizedQuery,
  targetDurationSec: number
): number {
  const cTitle = cleanText(cand.trackName || "");
  const cArtist = cleanArtist(cand.artistName || "");

  const titleSim = Math.max(
    tokenSimilarity(norm.coreTitle, cTitle),
    tokenSimilarity(norm.rawTitle, cand.trackName || "")
  );

  // Tolak tegas lagu yang berbeda judulnya (mis. Starboy tidak akan pernah cocok dengan Rockstar)
  const minTitleSim = norm.coreTitle.split(/\s+/).length <= 2 ? 0.65 : 0.5;
  if (titleSim < minTitleSim) return -1;

  const primaryArtistSim = norm.coreArtist && cArtist ? tokenSimilarity(norm.coreArtist, cArtist) : 0;
  const altArtistSim = norm.altArtist && cArtist ? tokenSimilarity(norm.altArtist, cArtist) : 0;
  const artistSim = Math.max(primaryArtistSim, altArtistSim);

  if (norm.coreArtist && cArtist && artistSim < 0.25 && titleSim < 0.99) {
    return -1;
  }

  let score = titleSim * 60 + primaryArtistSim * 35 + altArtistSim * 15;
  if (norm.coreArtist && cArtist && primaryArtistSim === 0 && altArtistSim === 0) {
    score -= 28;
  }

  const lrcQuality = inspectSyncedLrcQuality(cand.syncedLyrics || "");
  if (lrcQuality.valid) {
    score += 26;
  } else if (cand.plainLyrics && cand.plainLyrics.trim().length > 30) {
    score += 6;
  } else {
    return -1;
  }

  const candDur = Number(cand.duration) || 0;
  if (targetDurationSec > 10 && candDur > 10) {
    const delta = Math.abs(candDur - targetDurationSec);
    const ratio = targetDurationSec / candDur;

    if (norm.variant === "speedup") {
      if (ratio >= 0.62 && ratio <= 0.98) score += 12;
      else score -= 8;
    } else if (norm.variant === "slowdown") {
      if (ratio >= 1.02 && ratio <= 1.55) score += 12;
      else score -= 8;
    } else if (norm.variant === "cover" || norm.variant === "acoustic" || norm.variant === "dj_remix") {
      if (delta <= 15) score += 10;
      else if (delta <= 45) score += 4;
    } else {
      if (delta <= 3) score += 18;
      else if (delta <= 8) score += 12;
      else if (delta <= 16) score += 5;
      else if (delta > 60) score -= 14;
    }
  }

  return Math.round(score * 10) / 10;
}

async function fetchJsonWithTimeout(url: string, timeoutMs = 5500): Promise<unknown> {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  try {
    const res = await fetch(url, {
      signal: controller.signal,
      headers: {
        "User-Agent": "WANZIFY-Music/2.2 (https://wanzify.vercel.app)",
        Accept: "application/json",
      },
      cache: "no-store",
    });
    if (!res.ok) return null;
    return await res.json();
  } catch {
    return null;
  } finally {
    clearTimeout(timer);
  }
}

export async function resolveYouTubeMetadata(videoId: string): Promise<{ title: string; artist: string } | null> {
  const cleanId = videoId.trim();
  if (!/^[A-Za-z0-9_-]{8,15}$/.test(cleanId)) return null;
  const data = (await fetchJsonWithTimeout(
    `https://www.youtube.com/oembed?url=${encodeURIComponent(`https://www.youtube.com/watch?v=${cleanId}`)}&format=json`,
    4000
  )) as Record<string, unknown> | null;
  if (!data || typeof data.title !== "string") return null;
  return {
    title: data.title.trim(),
    artist: typeof data.author_name === "string" ? data.author_name.trim() : "",
  };
}

export async function fetchUniversalLyrics(params: {
  title: string;
  artist?: string;
  duration?: number;
  mode?: string;
  q?: string;
}): Promise<UniversalLyricsResult> {
  const rawTitle = (params.title || "").trim();
  const rawArtist = (params.artist || "").trim();
  const customQuery = (params.q || "").trim();
  const mode = (params.mode || "auto").toLowerCase();
  const targetDuration = Number(params.duration || 0) || 0;

  if (mode === "search") {
    const q = customQuery || `${rawTitle} ${rawArtist}`.trim();
    const data = await fetchJsonWithTimeout(
      `https://lrclib.net/api/search?q=${encodeURIComponent(q)}`,
      6500
    );
    const rows = Array.isArray(data) ? data : [];
    const candidates: LyricCandidate[] = rows
      .filter((item) => item && (item.syncedLyrics || item.plainLyrics))
      .slice(0, 15)
      .map((item, idx) => ({
        id: String(item.id ?? idx),
        trackName: String(item.trackName || ""),
        artistName: String(item.artistName || ""),
        albumName: String(item.albumName || ""),
        duration: Number(item.duration) || 0,
        syncedLyrics: String(item.syncedLyrics || ""),
        plainLyrics: String(item.plainLyrics || ""),
        isSynced: inspectSyncedLrcQuality(String(item.syncedLyrics || "")).valid,
        source: "lrclib",
        score: item.syncedLyrics ? 100 : 50,
      }))
      .sort((a, b) => {
        if (a.isSynced !== b.isSynced) return a.isSynced ? -1 : 1;
        if (targetDuration > 0 && a.duration > 0 && b.duration > 0) {
          return Math.abs(a.duration - targetDuration) - Math.abs(b.duration - targetDuration);
        }
        return 0;
      });

    return {
      found: candidates.length > 0,
      status: candidates.length > 0 ? "ready" : "unavailable",
      variant: "original",
      normalized: { title: rawTitle, artist: rawArtist },
      best: candidates[0] || null,
      candidates,
    };
  }

  const norm = normalizeQuery(rawTitle, rawArtist);
  const urls: string[] = [];

  if (norm.coreTitle && norm.coreArtist) {
    const durPart =
      targetDuration > 15 && norm.variant === "original"
        ? `&duration=${Math.round(targetDuration)}`
        : "";
    urls.push(
      `https://lrclib.net/api/get?track_name=${encodeURIComponent(norm.coreTitle)}&artist_name=${encodeURIComponent(norm.coreArtist)}${durPart}`
    );
    urls.push(
      `https://lrclib.net/api/search?track_name=${encodeURIComponent(norm.coreTitle)}&artist_name=${encodeURIComponent(norm.coreArtist)}`
    );
  }
  for (const q of norm.searchQueries) {
    urls.push(`https://lrclib.net/api/search?q=${encodeURIComponent(q)}`);
  }

  const results = await Promise.all(urls.map((u) => fetchJsonWithTimeout(u, 5500)));

  const seen = new Set<string>();
  const scored: LyricCandidate[] = [];

  for (const res of results) {
    if (!res) continue;
    const list = Array.isArray(res) ? res : [res];
    for (const item of list) {
      if (!item || typeof item !== "object") continue;
      const rec = item as Record<string, unknown>;
      const id = String(rec.id ?? `${rec.trackName}|${rec.artistName}|${rec.duration}`);
      if (seen.has(id)) continue;
      seen.add(id);

      const candObj = {
        trackName: String(rec.trackName || ""),
        artistName: String(rec.artistName || ""),
        albumName: String(rec.albumName || ""),
        duration: Number(rec.duration) || 0,
        syncedLyrics: String(rec.syncedLyrics || ""),
        plainLyrics: String(rec.plainLyrics || ""),
      };

      const sc = scoreCandidate(candObj, norm, targetDuration);
      if (sc > 25) {
        scored.push({
          id,
          ...candObj,
          isSynced: inspectSyncedLrcQuality(candObj.syncedLyrics).valid,
          source: "lrclib",
          score: sc,
        });
      }
    }
  }

  scored.sort((a, b) => b.score - a.score);

  if (scored.length === 0 && norm.coreTitle && norm.coreArtist) {
    const ovh = (await fetchJsonWithTimeout(
      `https://api.lyrics.ovh/v1/${encodeURIComponent(norm.coreArtist)}/${encodeURIComponent(norm.coreTitle)}`,
      4500
    )) as Record<string, unknown> | null;
    const plain = ovh && typeof ovh.lyrics === "string" ? ovh.lyrics.trim() : "";
    if (plain.length > 25) {
      scored.push({
        id: `ovh-${norm.coreTitle}`,
        trackName: norm.coreTitle,
        artistName: norm.coreArtist,
        albumName: "",
        duration: targetDuration,
        syncedLyrics: "",
        plainLyrics: plain,
        isSynced: false,
        source: "lyrics.ovh",
        score: 40,
      });
    }
  }

  const best = scored[0] || null;
  return {
    found: Boolean(best),
    status: best ? "ready" : "unavailable",
    variant: norm.variant,
    normalized: { title: norm.coreTitle, artist: norm.coreArtist },
    best,
    candidates: scored.slice(0, 8),
  };
}
