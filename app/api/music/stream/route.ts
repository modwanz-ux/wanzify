import { NextRequest, NextResponse } from 'next/server';

export const dynamic = 'force-dynamic';
export const runtime = 'nodejs';

interface ResolvedStream {
  url: string;
  mimeType: string;
  contentLength?: number;
  userAgent: string;
  directPlayable: boolean;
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
const CHUNK_SIZE = 1024 * 1024;

const PIPED_INSTANCES = [
  'https://api.piped.private.coffee',
  'https://pipedapi.kavin.rocks',
  'https://pipedapi.adminforge.de',
  'https://pipedapi.r4fo.com',
];

const INVIDIOUS_INSTANCES = [
  'https://inv.nadeko.net',
  'https://invidious.nerdvpn.de',
  'https://yewtu.be',
];

async function fetchWithTimeout(
  url: string,
  init: RequestInit,
  timeoutMs: number
): Promise<Response> {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  try {
    return await fetch(url, { ...init, signal: controller.signal });
  } finally {
    clearTimeout(timer);
  }
}

function firstNonNull<T>(promises: Array<Promise<T | null>>): Promise<T | null> {
  if (promises.length === 0) return Promise.resolve(null);
  return new Promise((resolve) => {
    let remaining = promises.length;
    let settled = false;
    for (const p of promises) {
      p.then((val) => {
        if (!settled && val !== null) {
          settled = true;
          resolve(val);
        } else {
          remaining -= 1;
          if (!settled && remaining === 0) {
            settled = true;
            resolve(null);
          }
        }
      }).catch(() => {
        remaining -= 1;
        if (!settled && remaining === 0) {
          settled = true;
          resolve(null);
        }
      });
    }
  });
}

async function tryInnertubeClient(
  videoId: string,
  ua: string,
  client: Record<string, string | number>
): Promise<ResolvedStream | null> {
  try {
    const res = await fetchWithTimeout(
      'https://www.youtube.com/youtubei/v1/player?prettyPrint=false',
      {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'User-Agent': ua,
        },
        body: JSON.stringify({
          videoId,
          context: { client },
          contentCheckOk: true,
          racyCheckOk: true,
        }),
      },
      3000
    );

    if (!res.ok) return null;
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
    if (!best?.url) return null;

    const cl = best.contentLength ? Number(best.contentLength) : undefined;
    return {
      url: best.url,
      mimeType: (best.mimeType ?? 'audio/mp4').split(';')[0].trim(),
      contentLength: Number.isFinite(cl) ? cl : undefined,
      userAgent: ua,
      directPlayable: false,
      expiresAt: Date.now() + 15 * 60 * 1000,
    };
  } catch {
    return null;
  }
}

async function tryPipedInstance(videoId: string, base: string): Promise<ResolvedStream | null> {
  try {
    const res = await fetchWithTimeout(
      `${base}/streams/${encodeURIComponent(videoId)}`,
      { headers: { 'User-Agent': 'Mozilla/5.0' } },
      2800
    );
    if (!res.ok) return null;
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
    if (!best?.url) return null;

    return {
      url: best.url,
      mimeType: (best.mimeType ?? 'audio/mp4').split(';')[0].trim(),
      userAgent: 'Mozilla/5.0',
      directPlayable: true,
      expiresAt: Date.now() + 15 * 60 * 1000,
    };
  } catch {
    return null;
  }
}

async function tryInvidiousInstance(videoId: string, base: string): Promise<ResolvedStream | null> {
  try {
    const res = await fetchWithTimeout(
      `${base}/api/v1/videos/${encodeURIComponent(videoId)}`,
      { headers: { 'User-Agent': 'Mozilla/5.0' } },
      2800
    );
    if (!res.ok) return null;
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
    if (!best?.url) return null;

    const cl = best.clen ? Number(best.clen) : undefined;
    return {
      url: best.url,
      mimeType: (best.type ?? 'audio/mp4').split(';')[0].trim(),
      contentLength: Number.isFinite(cl) ? cl : undefined,
      userAgent: 'Mozilla/5.0',
      directPlayable: false,
      expiresAt: Date.now() + 15 * 60 * 1000,
    };
  } catch {
    return null;
  }
}

async function resolveAudioStream(
  videoId: string,
  forceRefresh = false
): Promise<ResolvedStream | null> {
  const cached = streamCache.get(videoId);
  if (!forceRefresh && cached && cached.expiresAt > Date.now()) {
    return cached;
  }

  const tasks: Array<Promise<ResolvedStream | null>> = [
    tryInnertubeClient(
      videoId,
      'com.google.ios.youtube/19.45.4 (iPhone16,2; U; CPU iOS 18_1_0 like Mac OS X;)',
      {
        clientName: 'IOS',
        clientVersion: '19.45.4',
        deviceMake: 'Apple',
        deviceModel: 'iPhone16,2',
        hl: 'en',
        gl: 'US',
      }
    ),
    tryInnertubeClient(
      videoId,
      'com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip',
      {
        clientName: 'ANDROID_VR',
        clientVersion: '1.60.19',
        deviceMake: 'Oculus',
        deviceModel: 'Quest 3',
        osName: 'Android',
        osVersion: '12L',
        androidSdkVersion: 32,
        hl: 'en',
        gl: 'US',
      }
    ),
    ...PIPED_INSTANCES.map((base) => tryPipedInstance(videoId, base)),
    ...INVIDIOUS_INSTANCES.map((base) => tryInvidiousInstance(videoId, base)),
  ];

  const resolved = await firstNonNull(tasks);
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
  const mode = searchParams.get('mode');

  if (!/^[a-zA-Z0-9_-]{6,20}$/.test(videoId)) {
    return NextResponse.json({ ok: false, error: 'Invalid videoId' }, { status: 400 });
  }

  if (mode === 'json') {
    const resolved = await resolveAudioStream(videoId, false);
    if (!resolved) {
      return NextResponse.json({ ok: false }, { status: 502 });
    }
    return NextResponse.json({
      ok: true,
      directUrl: resolved.directPlayable ? resolved.url : null,
      proxyUrl: `/api/music/stream?videoId=${encodeURIComponent(videoId)}`,
    });
  }

  const resolved = await resolveAudioStream(videoId, false);
  if (!resolved) {
    return NextResponse.json({ error: 'Audio stream unavailable' }, { status: 502 });
  }

  const upstreamHeaders = new Headers({
    'User-Agent': resolved.userAgent,
    Accept: '*/*',
  });
  const rangeToSend = buildRangeHeader(req.headers.get('range'), resolved.contentLength);
  if (rangeToSend) {
    upstreamHeaders.set('Range', rangeToSend);
  }

  try {
    const upstreamRes = await fetchWithTimeout(
      resolved.url,
      { headers: upstreamHeaders },
      6500
    );

    if (!upstreamRes.ok && upstreamRes.status !== 206) {
      streamCache.delete(videoId);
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
    streamCache.delete(videoId);
    return NextResponse.json({ error: 'Failed to stream audio' }, { status: 502 });
  }
}
