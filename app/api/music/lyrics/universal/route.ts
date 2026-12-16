import { NextResponse } from "next/server";

export const runtime = "nodejs";
export const dynamic = "force-dynamic";

type VariantType =
  | "original"
  | "speedup"
  | "slowdown"
  | "dj_remix"
  | "cover"
  | "acoustic"
  | "instrumental";

interface NormalizedQuery {
  rawTitle: string;
  rawArtist: string;
  coreTitle: string;
  coreArtist: string;
  variant: VariantType;
  searchQueries: string[];
}

interface LyricCandidate {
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

const VARIANT_STRIP_PATTERNS: RegExp[] = [
  /[\(\[\{][^)\]}]*(?:official|music\s*video|lyric|lirik|audio|visualizer|mv|hd|4k|hq|video\s*klip|live|remaster|version|ver\.|edit|remix|slowed|reverb|sped\s*up|speed\s*up|nightcore|cover|acoustic|akustik|karaoke|instrumental|tiktok|viral|full\s*bass|jedag\s*jedug|bass\s*boost|8d|breakbeat|koplo|funkot|mengkane|terbaru|20\d{2})[^)\]}]*[\)\]\}]/gi,
  /\b(?:dj|remix|slow\s*remix|full\s*bass|jedag\s*jedug|jj|mengkane|funkot|breakbeat|koplo|sped\s*up|speed\s*up|slowed(?:\s*\+?\s*reverb)?|slow\s*down|reverb|nightcore|daycore|8d\s*audio|bass\s*boosted|acoustic|akustik|cover(?:\s*by)?|viral\s*tiktok|tiktok\s*viral|lagu\s*tiktok|tiktok|lirik\s*lagu|lirik|lyrics|official\s*(?:music\s*)?(?:video|audio)|visualizer|video\s*klip|mv|hd|4k|hq|terbaru|new\s*version)\b/gi,
  /\s*(?:\||\/\/|•|–|—)\s*.*$/g,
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
    .replace(/\s*[-:]\s*$/g, "")
    .replace(/^\s*[-:]\s*/g, "")
    .replace(/\s+/g, " ")
    .trim();
}

function cleanArtist(input: string): string {
  const cleaned = String(input || "")
    .replace(/\s*-\s*topic$/i, "")
    .replace(/\b(?:vevo|official|music|channel|records|entertainment|tv|production|pro|studio|dj|remix)\b/gi, " ")
    .replace(/\b(?:feat\.?|ft\.?|x|&|,)\b.*$/i, "")
    .replace(/\s+/g, " ")
    .trim();
  return cleaned.length >= 2 ? cleaned : String(input || "").trim();
}

function normalizeQuery(rawTitle: string, rawArtist: string): NormalizedQuery {
  const combined = `${rawTitle} ${rawArtist}`;
  const variant = detectVariant(combined);

  let workingTitle = rawTitle.trim();
  let workingArtist = rawArtist.trim();

  // Tangani format YouTube / Upload: "Artist - Title (Remix)"
  const dashSplit = workingTitle.split(/\s+-\s+/);
  if (dashSplit.length >= 2) {
    const left = cleanText(dashSplit[0]);
    const right = cleanText(dashSplit.slice(1).join(" - "));
    const artistLower = workingArtist.toLowerCase();
    if (
      !workingArtist ||
      artistLower === "wanzify" ||
      /dj|channel|music|official|viral|tiktok|remix|cover|topic|lyrics|lirik/i.test(artistLower)
    ) {
      if (left.length >= 2 && right.length >= 2) {
        workingArtist = left;
        workingTitle = right;
      }
    } else if (left.toLowerCase().includes(cleanArtist(workingArtist).toLowerCase())) {
      workingTitle = right;
    }
  }

  let coreTitle = cleanText(workingTitle);
  // Bersihkan awalan "DJ " yang kadang tertinggal
  coreTitle = coreTitle.replace(/^(?:dj\s+|lagu\s+)/i, "").trim();
  if (coreTitle.length < 2) coreTitle = rawTitle.trim();

  const coreArtist =
    workingArtist && workingArtist.toLowerCase() !== "wanzify"
      ? cleanArtist(workingArtist)
      : "";

  const queries = new Set<string>();
  if (coreTitle && coreArtist) queries.add(`${coreTitle} ${coreArtist}`);
  if (coreTitle) queries.add(coreTitle);

  // Untuk lagu cover/DJ/TikTok, nama channel upload sering bukan penyanyi asli -> utamakan judul bersih
  const shortTitle = coreTitle.split(/\s+/).slice(0, 6).join(" ");
  if (shortTitle.length >= 3) queries.add(shortTitle);

  return {
    rawTitle,
    rawArtist,
    coreTitle,
    coreArtist,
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

  // Tolak tegas lagu yang berbeda judulnya agar tidak menampilkan lirik salah
  const minTitleSim = norm.coreTitle.split(/\s+/).length <= 2 ? 0.65 : 0.48;
  if (titleSim < minTitleSim) return -1;

  const artistSim =
    norm.coreArtist && cArtist
      ? tokenSimilarity(norm.coreArtist, cArtist)
      : 0.4;

  // Untuk lagu original, pastikan artis tidak sepenuhnya bertabrakan jika judul terlalu umum (1 kata)
  if (
    norm.variant === "original" &&
    norm.coreTitle.split(/\s+/).length === 1 &&
    norm.coreArtist &&
    cArtist &&
    artistSim < 0.25 &&
    titleSim < 0.95
  ) {
    return -1;
  }

  let score = titleSim * 65 + artistSim * 25;

  // Prioritaskan lirik tersinkronisasi (LRC)
  if (cand.syncedLyrics && cand.syncedLyrics.includes("[")) {
    score += 24;
  } else if (cand.plainLyrics && cand.plainLyrics.trim().length > 25) {
    score += 6;
  } else {
    return -1;
  }

  // Penilaian durasi (toleran untuk Speed Up / Slow Down / DJ Remix)
  const candDur = Number(cand.duration) || 0;
  if (targetDurationSec > 10 && candDur > 10) {
    const delta = Math.abs(candDur - targetDurationSec);
    const ratio = targetDurationSec / candDur;

    if (norm.variant === "speedup") {
      // Audio speed up biasanya 0.62x - 0.96x dari durasi original
      if (ratio >= 0.58 && ratio <= 1.02) score += 12;
      else score -= 10;
    } else if (norm.variant === "slowdown") {
      // Audio slow down biasanya 1.04x - 1.55x dari durasi original
      if (ratio >= 1.0 && ratio <= 1.62) score += 12;
      else score -= 10;
    } else if (norm.variant === "dj_remix") {
      if (ratio >= 0.55 && ratio <= 1.85) score += 8;
    } else {
      if (delta <= 3) score += 18;
      else if (delta <= 8) score += 12;
      else if (delta <= 16) score += 5;
      else if (delta > 60) score -= 15;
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
        "User-Agent": "WANZIFY-Music/2.0 (https://wanzify.vercel.app)",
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

export async function GET(request: Request) {
  try {
    const { searchParams } = new URL(request.url);
    const rawTitle = (searchParams.get("title") || "").trim();
    const rawArtist = (searchParams.get("artist") || "").trim();
    const customQuery = (searchParams.get("q") || "").trim();
    const mode = (searchParams.get("mode") || "auto").toLowerCase();
    const targetDuration = Number(searchParams.get("duration") || 0) || 0;

    if (!rawTitle && !customQuery) {
      return NextResponse.json(
        { found: false, status: "unavailable", candidates: [], best: null },
        { status: 400 }
      );
    }

    // Mode pencarian manual untuk UI modal "Cari Lirik Manual"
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
          isSynced: Boolean(item.syncedLyrics && String(item.syncedLyrics).includes("[")),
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

      return NextResponse.json({
        found: candidates.length > 0,
        status: candidates.length > 0 ? "ready" : "unavailable",
        candidates,
      });
    }

    // Mode otomatis untuk semua jenis lagu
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
        if (sc > 0) {
          scored.push({
            id,
            ...candObj,
            isSynced: candObj.syncedLyrics.includes("["),
            source: "lrclib",
            score: sc,
          });
        }
      }
    }

    scored.sort((a, b) => b.score - a.score);

    // Fallback ke lyrics.ovh (plain lyrics) hanya jika LRCLIB tidak menemukan hasil valid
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
    return NextResponse.json({
      found: Boolean(best),
      status: best ? "ready" : "unavailable",
      variant: norm.variant,
      normalized: {
        title: norm.coreTitle,
        artist: norm.coreArtist,
      },
      best,
      candidates: scored.slice(0, 8),
    });
  } catch {
    return NextResponse.json(
      { found: false, status: "unavailable", best: null, candidates: [] },
      { status: 200 }
    );
  }
}
