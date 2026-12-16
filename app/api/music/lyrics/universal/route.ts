import { NextResponse } from "next/server";
import { fetchUniversalLyrics, getKnownVideoIntroOffsetMs } from "../../../../../lib/lyrics/serverLyricsFetcher";

export const runtime = "nodejs";
export const dynamic = "force-dynamic";

export async function GET(request: Request) {
  try {
    const { searchParams } = new URL(request.url);
    const title = (searchParams.get("title") || "").trim();
    const artist = (searchParams.get("artist") || "").trim();
    const uploader = (searchParams.get("uploader") || "").trim();
    const q = (searchParams.get("q") || "").trim();
    const mode = (searchParams.get("mode") || "auto").toLowerCase();
    const duration = Number(searchParams.get("duration") || 0) || 0;
    const videoId = (searchParams.get("videoId") || "").trim();

    if (!title && !q) {
      return NextResponse.json(
        { found: false, status: "unavailable", candidates: [], best: null },
        { status: 400 }
      );
    }

    const result = await fetchUniversalLyrics({ title, artist, uploader, duration, mode, q });
    const introOffsetMs = getKnownVideoIntroOffsetMs(videoId, result.best?.duration || 0);
    return NextResponse.json({ ...result, introOffsetMs });
  } catch {
    return NextResponse.json(
      { found: false, status: "unavailable", best: null, candidates: [] },
      { status: 200 }
    );
  }
}
