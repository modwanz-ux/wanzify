import { NextResponse } from "next/server";
import {
  alignLinesToAudioServer,
  buildPlainFallbackMsLines,
  fetchUniversalLyrics,
  parseLrcToMsLines,
  resolveYouTubeMetadata,
} from "../../../../lib/lyrics/serverLyricsFetcher";

export const runtime = "nodejs";
export const dynamic = "force-dynamic";

const TIME_IN_MS = false;

export async function GET(request: Request) {
  try {
    const { searchParams } = new URL(request.url);
    let title = (
      searchParams.get("title") ||
      searchParams.get("track") ||
      searchParams.get("trackName") ||
      ""
    ).trim();
    let artist = (
      searchParams.get("artist") ||
      searchParams.get("artistName") ||
      ""
    ).trim();
    const uploader = (searchParams.get("uploader") || "").trim();
    const videoId = (searchParams.get("videoId") || searchParams.get("id") || "").trim();
    const duration = Number(searchParams.get("duration") || 0) || 0;

    if (!title && videoId) {
      const meta = await resolveYouTubeMetadata(videoId);
      if (meta) {
        title = meta.title;
        if (!artist) artist = meta.artist;
      }
    }

    if (!title) {
      return NextResponse.json({
        found: false,
        synced: false,
        isSynced: false,
        hasSyncedLyrics: false,
        source: "NONE",
        message: "Lyrics belum tersedia",
        provider: "NONE",
        lines: [],
        plainLyrics: "",
        plainLines: [],
        syncedLyrics: "",
        offset: 0,
      });
    }

    const result = await fetchUniversalLyrics({ title, artist, uploader, duration });
    const best = result.best;

    if (!best) {
      return NextResponse.json({
        found: false,
        synced: false,
        isSynced: false,
        hasSyncedLyrics: false,
        source: "NONE",
        message: "Lyrics belum tersedia",
        provider: "NONE",
        lines: [],
        plainLyrics: "",
        plainLines: [],
        syncedLyrics: "",
        offset: 0,
      });
    }

    const parsedSynced = best.syncedLyrics ? parseLrcToMsLines(best.syncedLyrics) : [];
    const isSynced = parsedSynced.length > 0;
    const baseMsLines = isSynced
      ? parsedSynced
      : buildPlainFallbackMsLines(best.plainLyrics || "", duration);
    const aligned = isSynced
      ? alignLinesToAudioServer(baseMsLines, duration, best.duration || 0, result.variant, videoId)
      : { lines: baseMsLines, tempoScale: 1 };

    const lines = aligned.lines.map((item, idx) => {
      const tSec = Number((item.t / 1000).toFixed(3));
      const nextItem = aligned.lines[idx + 1];
      const endTimeSec = nextItem
        ? Number((nextItem.t / 1000).toFixed(3))
        : Number(((item.t + 4000) / 1000).toFixed(3));
      return {
        timeSec: tSec,
        endTimeSec,
        time: tSec,
        startTime: tSec,
        timeMs: item.t,
        startTimeMs: item.t,
        text: item.l,
      };
    });

    const sourceLabel = isSynced ? "LRCLIB" : best.source.toUpperCase();

    return NextResponse.json({
      found: lines.length > 0,
      synced: isSynced,
      isSynced,
      hasSyncedLyrics: isSynced,
      source: sourceLabel,
      provider: sourceLabel,
      title: best.trackName,
      artist: best.artistName,
      duration: best.duration,
      variant: result.variant,
      tempoScale: aligned.tempoScale,
      lines,
      syncedLyrics: best.syncedLyrics || "",
      plainLyrics: best.plainLyrics || lines.map((x) => x.text).join("\n"),
      offset: 0,
    });
  } catch {
    return NextResponse.json({
      found: false,
      synced: false,
      isSynced: false,
      hasSyncedLyrics: false,
      source: "NONE",
        message: "Lyrics belum tersedia",
      provider: "NONE",
      lines: [],
      plainLyrics: "",
      plainLines: [],
      syncedLyrics: "",
      offset: 0,
    });
  }
}
