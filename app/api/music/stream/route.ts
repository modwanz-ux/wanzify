import { NextRequest, NextResponse } from 'next/server';

export const dynamic = 'force-dynamic';
export const runtime = 'nodejs';

interface ResolvedStream {
  url: string;
  mimeType: string;
  contentLength?: number;
  userAgent: string;
  expiresAt: number;
}

interface InnertubeFormat {
  url?: string;
  mimeType?: string;
  bitrate?: number;
  contentLength?: string;
}

interface PipedAudioStream {
  url?: string;
  mimeType?: string;
  bitrate?: number;
}

interface InvidiousFormat {
  url?: string;
  type?: string;
  bitrate?: string;
  clen?: string;
}

const streamCache = new Map<string, ResolvedStream>();
const CHUNK_SIZE = 1024 * 1024; // 1 MB per chunk agar bebas timeout di Vercel

const PIPED_INSTANCES = [
  'https://pipedapi.kavin.rocks',
  'https://pipedapi.adminforge.de',
  'https://api.piped.private.coffee',
  'https://pipedapi.r4fo.com',
];

const INVIDIOUS_INSTANCES = [
  'https://inv.nadeko.net',
  'https://invidious.nerdvpn.de',
  'https://yewtu.be',
];

async function tryInnertube(videoId: string): Promise<ResolvedStream | null> {
  const clients = [
    {
      ua: 'com.google.ios.youtube/19.45.4 (iPhone16,2; U; CPU iOS 18_1_0 like Mac OS X;)',
      context: {
        client: {
          clientName: 'IOS',
          clientVersion: '19.45.4',
          deviceMake: 'Apple',
          deviceModel: 'iPhone16,2',
          hl: 'en',
          gl: 'US',
        },
      },
    },
    {
      ua: 'com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip',
      context: {
        client: {
          clientName: 'ANDROID_VR',
          clientVersion: '1.60.19',
          deviceMake: 'Oculus',
          deviceModel: 'Quest 3',
          osName: 'Android',
          osVersion: '12L',
          androidSdkVersion: 32,
          hl: 'en',
          gl: 'US',
        },
      },
    },
  ];

  for (const cfg of clients) {
    try {
      const res = await fetch(
        'https://www.youtube.com/youtubei/v1/player?prettyPrint=false',
        {
          method: 'POST',
          headers: {
            'Content-Type': 'application/json',
            'User-Agent': cfg.ua,
          },
          body: JSON.stringify({
            videoId,
            context: cfg.context,
            contentCheckOk: true,
            racyCheckOk: true,
          }),
          signal: AbortSignal.timeout(7000),
        }
      );

      if (!res.ok) continue;
      const data = (await res.json()) as {
        streamingData?: { adaptiveFormats?: InnertubeFormat[] };
      };
      const formats = data.streamingData?.adaptiveFormats ?? [];
      const audioFormats = formats
        .filter((f) => Boolean(f.url) && Boolean(f.mimeType?.startsWith('audio/')))
        .sort((a, b) => {
          const aMp4 = a.mimeType?.includes('audio/mp4') ? 1 : 0;
          const bMp4 = b.mimeType?.includes('audio/mp4') ? 1 : 0;
          if (aMp4 !== bMp4) return bMp4 - aMp4;
          return (b.bitrate ?? 0) - (a.bitrate ?? 0);
        });

      const best = audioFormats[0];
      if (best?.url) {
        const mime = (best.mimeType ?? 'audio/mp4').split(';')[0].trim();
        const cl = best.contentLength ? Number(best.contentLength) : undefined;
        return {
          url: best.url,
          mimeType: mime,
          contentLength: Number.isFinite(cl) ? cl : undefined,
          userAgent: cfg.ua,
          expiresAt: Date.now() + 15 * 60 * 1000,
        };
      }
    } catch {
      // Coba client berikutnya
    }
  }

  return null;
}

async function tryPiped(videoId: string): Promise<ResolvedStream | null> {
  for (const base of PIPED_INSTANCES) {
    try {
      const res = await fetch(`${base}/streams/${encodeURIComponent(videoId)}`, {
        headers: { 'User-Agent': 'Mozilla/5.0' },
        signal: AbortSignal.timeout(5000),
      });
      if (!res.ok) continue;
      const data = (await res.json()) as { audioStreams?: PipedAudioStream[] };
      const streams = (data.audioStreams ?? [])
        .filter((s) => Boolean(s.url))
        .sort((a, b) => {
          const aMp4 = a.mimeType?.includes('mp4') ? 1 : 0;
          const bMp4 = b.mimeType?.includes('mp4') ? 1 : 0;
          if (aMp4 !== bMp4) return bMp4 - aMp4;
          return (b.bitrate ?? 0) - (a.bitrate ?? 0);
        });

      const best = streams[0];
      if (best?.url) {
        return {
          url: best.url,
          mimeType: (best.mimeType ?? 'audio/mp4').split(';')[0].trim(),
          userAgent: 'Mozilla/5.0',
          expiresAt: Date.now() + 15 * 60 * 1000,
        };
      }
    } catch {
      // Coba instance berikutnya
    }
  }
  return null;
}

async function tryInvidious(videoId: string): Promise<ResolvedStream | null> {
  for (const base of INVIDIOUS_INSTANCES) {
    try {
      const res = await fetch(`${base}/api/v1/videos/${encodeURIComponent(videoId)}`, {
        headers: { 'User-Agent': 'Mozilla/5.0' },
        signal: AbortSignal.timeout(5000),
      });
      if (!res.ok) continue;
      const data = (await res.json()) as { adaptiveFormats?: InvidiousFormat[] };
      const formats = (data.adaptiveFormats ?? [])
        .filter((f) => Boolean(f.url) && Boolean(f.type?.startsWith('audio/')))
        .sort((a, b) => {
          const aMp4 = a.type?.includes('audio/mp4') ? 1 : 0;
          const bMp4 = b.type?.includes('audio/mp4') ? 1 : 0;
          if (aMp4 !== bMp4) return bMp4 - aMp4;
          return Number(b.bitrate ?? 0) - Number(a.bitrate ?? 0);
        });

      const best = formats[0];
      if (best?.url) {
        const cl = best.clen ? Number(best.clen) : undefined;
        return {
          url: best.url,
          mimeType: (best.type ?? 'audio/mp4').split(';')[0].trim(),
          contentLength: Number.isFinite(cl) ? cl : undefined,
          userAgent: 'Mozilla/5.0',
          expiresAt: Date.now() + 15 * 60 * 1000,
        };
      }
    } catch {
      // Coba instance berikutnya
    }
  }
  return null;
}

async function resolveAudioStream(videoId: string, forceRefresh = false): Promise<ResolvedStream | null> {
  const cached = streamCache.get(videoId);
  if (!forceRefresh && cached && cached.expiresAt > Date.now()) {
    return cached;
  }

  const resolved =
    (await tryInnertube(videoId)) ??
    (await tryPiped(videoId)) ??
    (await tryInvidious(videoId));

  if (resolved) {
    streamCache.set(videoId, resolved);
  }
  return resolved;
}

function buildRangeHeader(clientRange: string | null, totalLength?: number): string | null {
  if (!clientRange) return null;
  const match = /^bytes=(\d+)-(\d*)$/i.exec(clientRange.trim());
  if (!match) return clientRange;

  const start = Number(match[1]);
  let end = match[2] ? Number(match[2]) : start + CHUNK_SIZE - 1;

  if (end - start >= CHUNK_SIZE) {
    end = start + CHUNK_SIZE - 1;
  }
  if (totalLength && end >= totalLength) {
    end = totalLength - 1;
  }
  return `bytes=${start}-${end}`;
}

export async function GET(req: NextRequest) {
  const { searchParams } = new URL(req.url);
  const videoId = (searchParams.get('videoId') ?? '').trim();

  if (!/^[a-zA-Z0-9_-]{6,20}$/.test(videoId)) {
    return NextResponse.json({ error: 'Invalid videoId' }, { status: 400 });
  }

  const clientRange = req.headers.get('range');

  for (let attempt = 0; attempt < 2; attempt++) {
    const resolved = await resolveAudioStream(videoId, attempt === 1);
    if (!resolved) {
      return NextResponse.json({ error: 'Audio stream unavailable' }, { status: 502 });
    }

    const upstreamHeaders = new Headers({
      'User-Agent': resolved.userAgent,
      Accept: '*/*',
    });
    const rangeToSend = buildRangeHeader(clientRange, resolved.contentLength);
    if (rangeToSend) {
      upstreamHeaders.set('Range', rangeToSend);
    }

    try {
      const upstreamRes = await fetch(resolved.url, {
        headers: upstreamHeaders,
        signal: AbortSignal.timeout(15000),
      });

      if ((upstreamRes.status === 403 || upstreamRes.status === 410) && attempt === 0) {
        streamCache.delete(videoId);
        continue;
      }

      if (!upstreamRes.ok && upstreamRes.status !== 206) {
        if (attempt === 0) {
          streamCache.delete(videoId);
          continue;
        }
        return NextResponse.json(
          { error: `Upstream returned ${upstreamRes.status}` },
          { status: 502 }
        );
      }

      const resHeaders = new Headers();
      resHeaders.set(
        'Content-Type',
        upstreamRes.headers.get('content-type') || resolved.mimeType
      );
      resHeaders.set('Accept-Ranges', 'bytes');
      resHeaders.set('Cache-Control', 'no-store');

      const contentLength = upstreamRes.headers.get('content-length');
      if (contentLength) resHeaders.set('Content-Length', contentLength);

      const contentRange = upstreamRes.headers.get('content-range');
      if (contentRange) resHeaders.set('Content-Range', contentRange);

      return new NextResponse(upstreamRes.body, {
        status: upstreamRes.status,
        headers: resHeaders,
      });
    } catch {
      if (attempt === 0) {
        streamCache.delete(videoId);
        continue;
      }
      return NextResponse.json({ error: 'Failed to stream audio' }, { status: 502 });
    }
  }

  return NextResponse.json({ error: 'Audio stream failed' }, { status: 502 });
}
