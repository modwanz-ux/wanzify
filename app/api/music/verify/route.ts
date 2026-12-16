import { NextResponse } from "next/server";
import {
  detectTrackVariant,
  isValidYouTubeId,
  verifyTrackArtwork,
} from "../../../../lib/music/trackIdentity";

export const runtime = "nodejs";
export const dynamic = "force-dynamic";

function parseOfficialTitleAndArtist(rawTitle: string, uploader: string): { title: string; artist: string } {
  const cleanUploader = uploader
    .replace(/\s*-\s*topic$/i, "")
    .replace(/\b(?:vevo|official\s*channel)\b/gi, "")
    .replace(/\s+/g, " ")
    .trim();

  const dashSplit = rawTitle.split(/\s+[-–—]\s+/);
  if (dashSplit.length >= 2) {
    const left = dashSplit[0].trim();
    const right = dashSplit.slice(1).join(" - ").trim();
    if (left.length >= 2 && right.length >= 2) {
      return { artist: left, title: right };
    }
  }
  return {
    title: rawTitle.trim() || "Data belum tersedia",
    artist: cleanUploader || "Data belum tersedia",
  };
}

export async function GET(request: Request) {
  try {
    const { searchParams } = new URL(request.url);
    const videoId = (searchParams.get("videoId") || "").trim();

    if (!isValidYouTubeId(videoId)) {
      return NextResponse.json(
        {
          verified: false,
          canonicalId: "",
          videoId,
          title: "Data belum tersedia",
          artist: "Data belum tersedia",
          uploader: "Data belum tersedia",
          variant: "original",
          thumbnail: "",
          message: "ID lagu tidak valid",
        },
        { status: 400 }
      );
    }

    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), 4500);
    let data: Record<string, unknown> | null = null;
    try {
      const res = await fetch(
        `https://www.youtube.com/oembed?url=${encodeURIComponent(`https://www.youtube.com/watch?v=${videoId}`)}&format=json`,
        {
          signal: controller.signal,
          headers: {
            "User-Agent": "WANZIFY-Music/3.0 (https://wanzify.vercel.app)",
            Accept: "application/json",
          },
          cache: "no-store",
        }
      );
      if (res.ok) {
        data = (await res.json()) as Record<string, unknown>;
      }
    } finally {
      clearTimeout(timer);
    }

    if (!data || typeof data.title !== "string") {
      return NextResponse.json({
        verified: false,
        canonicalId: `yt:${videoId}`,
        videoId,
        title: "Data belum tersedia",
        artist: "Data belum tersedia",
        uploader: "Data belum tersedia",
        variant: "original",
        thumbnail: verifyTrackArtwork(videoId, ""),
        message: "Data belum tersedia",
      });
    }

    const rawTitle = data.title.trim();
    const uploader = typeof data.author_name === "string" ? data.author_name.trim() : "";
    const parsed = parseOfficialTitleAndArtist(rawTitle, uploader);
    const thumbRaw = typeof data.thumbnail_url === "string" ? data.thumbnail_url : "";
    const thumbnail = verifyTrackArtwork(videoId, thumbRaw);
    const variant = detectTrackVariant(rawTitle, uploader);

    return NextResponse.json({
      verified: true,
      canonicalId: `yt:${videoId}`,
      videoId,
      rawTitle,
      title: parsed.title,
      artist: parsed.artist,
      uploader: uploader || parsed.artist,
      variant,
      thumbnail,
    });
  } catch {
    return NextResponse.json({
      verified: false,
      canonicalId: "",
      videoId: "",
      title: "Data belum tersedia",
      artist: "Data belum tersedia",
      uploader: "Data belum tersedia",
      variant: "original",
      thumbnail: "",
      message: "Data belum tersedia",
    });
  }
}
