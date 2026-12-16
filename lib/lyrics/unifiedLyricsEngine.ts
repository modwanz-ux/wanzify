import {
  extractYouTubeVideoIdFromUrl,
  isValidYouTubeId,
  verifyTrackViaServer,
  type CanonicalTrackInfo,
} from "../music/trackIdentity";

export interface UnifiedLyricLine {
  t: number; // timeMs
  l: string; // text
}

export interface UnifiedLyricsState {
  trackId: string;
  trackKey: string;
  videoId: string;
  title: string;
  artist: string;
  uploader: string;
  artwork: string;
  variant: string;
  source: string;
  isSynced: boolean;
  isManual: boolean;
  verified: boolean;
  tempoScale: number;
  offsetMs: number;
  status: "idle" | "loading" | "ready" | "unavailable";
  statusMessage: string;
  lines: UnifiedLyricLine[];
  activeIndex: number;
  activeLine: string;
  audioDurationSec: number;
  lrcDurationSec: number;
}

export interface ManualLyricRecord {
  trackId: string;
  title: string;
  artist: string;
  rawText: string;
  isSynced: boolean;
  lrcDurationSec: number;
  source: string;
  updatedAt: number;
}

const CACHE_KEY = "wanzify_unified_lyrics_cache_v6";
const MANUAL_KEY = "wanzify_manual_lyrics_v2";
const OFFSET_KEY = "wanzify_lyric_offsets_v2";
const MAX_CACHE = 80;

type Listener = (state: UnifiedLyricsState) => void;

export function normalizeTrackKey(title: string, artist: string): string {
  const t = String(title || "").trim().toLowerCase().replace(/\s+/g, " ");
  const a = String(artist || "").trim().toLowerCase().replace(/\s+/g, " ");
  return `${t}|${a}`;
}

function isNonVocalLine(text: string, timeMs: number): boolean {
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

export function parseLrcString(lrc: string): UnifiedLyricLine[] {
  if (!lrc || typeof lrc !== "string") return [];
  let headerOffsetMs = 0;
  const offMatch = lrc.match(/\[offset:\s*([+-]?\d+)\s*\]/i);
  if (offMatch) {
    const parsedOff = parseInt(offMatch[1], 10);
    if (Number.isFinite(parsedOff) && Math.abs(parsedOff) <= 15000) {
      headerOffsetMs = parsedOff;
    }
  }

  const out: UnifiedLyricLine[] = [];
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
        if (!isNonVocalLine(text, t)) {
          out.push({ t, l: text });
        }
      }
    }
  }

  out.sort((a, b) => a.t - b.t);
  const deduped: UnifiedLyricLine[] = [];
  for (const item of out) {
    const prev = deduped[deduped.length - 1];
    if (prev && Math.abs(prev.t - item.t) < 120 && prev.l === item.l) continue;
    deduped.push(item);
  }
  return deduped;
}

export function buildPlainFallbackLines(plain: string, audioDurationSec: number): UnifiedLyricLine[] {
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

export function alignLinesToAudio(
  rawLines: UnifiedLyricLine[],
  audioDurationSec: number,
  lrcDurationSec: number,
  variant: string,
  introOffsetMs = 0
): { lines: UnifiedLyricLine[]; tempoScale: number } {
  if (rawLines.length === 0) return { lines: rawLines, tempoScale: 1 };
  if (introOffsetMs > 0) {
    return {
      lines: rawLines.map((item) => ({ t: Math.max(0, item.t + introOffsetMs), l: item.l })),
      tempoScale: 1,
    };
  }
  if (audioDurationSec <= 15 || lrcDurationSec <= 15) {
    return { lines: rawLines, tempoScale: 1 };
  }

  const ratio = audioDurationSec / lrcDurationSec;
  const isFast = variant === "speedup" || variant === "nightcore";
  const isSlow = variant === "slowdown" || variant === "slow_remix";
  if ((isFast && ratio >= 0.62 && ratio <= 0.95) || (isSlow && ratio >= 1.05 && ratio <= 1.55)) {
    return {
      lines: rawLines.map((item) => ({ t: Math.max(0, Math.round(item.t * ratio)), l: item.l })),
      tempoScale: Math.round(ratio * 100) / 100,
    };
  }
  return { lines: rawLines, tempoScale: 1 };
}

export function findActiveIndex(lines: UnifiedLyricLine[], posMs: number): number {
  if (lines.length === 0) return -1;
  if (posMs < lines[0].t) return -1;
  let low = 0;
  let high = lines.length - 1;
  let ans = 0;
  while (low <= high) {
    const mid = (low + high) >>> 1;
    if (lines[mid].t <= posMs) {
      ans = mid;
      low = mid + 1;
    } else {
      high = mid - 1;
    }
  }
  return ans;
}

export function formatLrcTime(ms: number): string {
  const safe = Math.max(0, Math.floor(ms));
  const m = Math.floor(safe / 60000);
  const s = Math.floor((safe % 60000) / 1000);
  const cs = Math.floor((safe % 1000) / 10);
  return `[${String(m).padStart(2, "0")}:${String(s).padStart(2, "0")}.${String(cs).padStart(2, "0")}]`;
}

function safeReadJson<T>(key: string, fallback: T): T {
  try {
    const raw = localStorage.getItem(key);
    return raw ? (JSON.parse(raw) as T) : fallback;
  } catch {
    return fallback;
  }
}

function safeWriteJson(key: string, val: unknown) {
  try {
    localStorage.setItem(key, JSON.stringify(val));
  } catch {
    // ignore quota errors
  }
}

class UnifiedLyricsHub {
  private state: UnifiedLyricsState = {
    trackId: "",
    trackKey: "",
    videoId: "",
    title: "",
    artist: "",
    uploader: "",
    artwork: "",
    variant: "original",
    source: "",
    isSynced: false,
    isManual: false,
    verified: false,
    tempoScale: 1,
    offsetMs: 0,
    status: "idle",
    statusMessage: "",
    lines: [],
    activeIndex: -1,
    activeLine: "",
    audioDurationSec: 0,
    lrcDurationSec: 0,
  };

  private listeners = new Set<Listener>();
  private fetchToken = 0;
  private abortController: AbortController | null = null;
  private boundAudio: HTMLAudioElement | null = null;
  private lastNativePosSentAt = 0;
  private lastKnownAudioTime = -1;
  private msPosSec = 0;
  private msDurSec = 0;
  private msRate = 1;
  private msAnchorAt = 0;
  private pollTimer: number | null = null;
  private started = false;

  public start() {
    if (this.started || typeof window === "undefined") return;
    this.started = true;

    this.hookMediaSessionPosition();
    (window as unknown as Record<string, unknown>).__wanzifyLyricsHub = this;

    // Dengarkan satu sumber kebenaran dari MusicProvider
    window.addEventListener("wanzify:active-track", (ev: Event) => {
      const custom = ev as CustomEvent<CanonicalTrackInfo | null>;
      if (custom.detail) {
        void this.loadCanonicalTrack(custom.detail, false);
      }
    });

    const initial = (window as unknown as Record<string, unknown>).__wanzifyActiveTrack as CanonicalTrackInfo | undefined;
    if (initial && initial.canonicalId) {
      void this.loadCanonicalTrack(initial, false);
    }

    this.pollTimer = window.setInterval(() => {
      this.tick();
    }, 350);
    this.tick();
  }

  private hookMediaSessionPosition() {
    try {
      const ms = typeof navigator !== "undefined" ? navigator.mediaSession : null;
      if (!ms || typeof ms.setPositionState !== "function") return;
      const rawMs = ms as unknown as Record<string, unknown>;
      if (rawMs.__wanzifyHubPosHooked) return;
      rawMs.__wanzifyHubPosHooked = true;

      const origSetPos = ms.setPositionState.bind(ms);
      ms.setPositionState = (state?: MediaPositionState) => {
        try {
          if (state) {
            const dur = Number(state.duration) || 0;
            const pos = Number(state.position) || 0;
            const rate = Number(state.playbackRate) || 1;
            if (dur > 0) this.msDurSec = dur;
            this.msPosSec = Math.max(0, pos);
            this.msRate = rate > 0 ? rate : 1;
            this.msAnchorAt = Date.now();
            this.updateActiveLineFromAudio(this.getActiveAudio());
          }
        } catch {
          // ignore
        }
        return origSetPos(state);
      };
    } catch {
      // ignore
    }
  }

  public subscribe(fn: Listener): () => void {
    this.listeners.add(fn);
    fn(this.state);
    return () => {
      this.listeners.delete(fn);
    };
  }

  public getState(): UnifiedLyricsState {
    return this.state;
  }

  public getActiveAudio(): HTMLAudioElement | null {
    if (typeof document === "undefined") return null;
    const audios = Array.from(document.querySelectorAll("audio"));
    const playing = audios.find((a) => !a.paused && a.readyState >= 1);
    if (playing) return playing;
    const loaded = audios.find((a) => a.currentSrc && Number.isFinite(a.duration) && a.duration > 0);
    return loaded || audios[0] || null;
  }

  private getLivePlaybackSec(): number {
    const a = this.getActiveAudio();
    if (a && Number.isFinite(a.duration) && a.duration > 0) {
      return Number.isFinite(a.currentTime) ? a.currentTime : 0;
    }
    if (this.msAnchorAt > 0) {
      const ms = typeof navigator !== "undefined" ? navigator.mediaSession : null;
      const isPlaying = ms?.playbackState === "playing";
      const elapsedSec = isPlaying ? Math.max(0, (Date.now() - this.msAnchorAt) / 1000) * this.msRate : 0;
      const live = this.msPosSec + elapsedSec;
      return this.msDurSec > 0 ? Math.min(live, this.msDurSec) : live;
    }
    return 0;
  }

  private getLiveDurationSec(): number {
    const a = this.getActiveAudio();
    if (a && Number.isFinite(a.duration) && a.duration > 10) {
      return Math.round(a.duration);
    }
    return this.msDurSec > 10 ? Math.round(this.msDurSec) : 0;
  }

  public getCurrentAudioTimeMs(): number {
    return Math.round(this.getLivePlaybackSec() * 1000);
  }

  private emit() {
    for (const fn of this.listeners) {
      try {
        fn(this.state);
      } catch {
        // ignore
      }
    }
  }

  private pushNativeLyrics(statusOverride?: UnifiedLyricsState["status"]) {
    const nb = (window as unknown as Record<string, Record<string, (...args: unknown[]) => void>>).WanzifyNative;
    if (!nb) return;
    const st = statusOverride || this.state.status;
    const keyToPush = this.state.trackId || this.state.trackKey;
    try {
      if (typeof nb.setActiveTrackId === "function" && this.state.trackId) {
        nb.setActiveTrackId(this.state.trackId);
      }
      if (typeof nb.setSyncedLyrics === "function") {
        nb.setSyncedLyrics(keyToPush, JSON.stringify(this.state.lines), st);
      }
      if (typeof nb.updateLyricOffset === "function") {
        nb.updateLyricOffset(this.state.offsetMs);
      }
    } catch {
      // ignore
    }
  }

  private pushNativeAudioPosition(audio: HTMLAudioElement, force: boolean) {
    const nb = (window as unknown as Record<string, Record<string, (...args: unknown[]) => void>>).WanzifyNative;
    if (!nb || typeof nb.updatePosition !== "function") return;
    const now = Date.now();
    if (!force && now - this.lastNativePosSentAt < 180) return;
    this.lastNativePosSentAt = now;

    const cur = Number.isFinite(audio.currentTime) ? audio.currentTime : 0;
    const dur = Number.isFinite(audio.duration) ? audio.duration : 0;
    const rate = Number.isFinite(audio.playbackRate) ? audio.playbackRate : 1;

    try {
      nb.updatePosition(cur * 1000, dur * 1000, rate);
      if (typeof nb.setPlaybackRate === "function") nb.setPlaybackRate(rate);
      if (cur > this.lastKnownAudioTime + 0.05 && typeof nb.setBuffering === "function") {
        nb.setBuffering(false);
      }
      this.lastKnownAudioTime = cur;
    } catch {
      // ignore
    }
  }

  private bindAudioElement(audio: HTMLAudioElement) {
    if (this.boundAudio === audio) return;
    this.boundAudio = audio;
    this.lastKnownAudioTime = -1;

    const onSync = (force: boolean) => {
      this.pushNativeAudioPosition(audio, force);
      this.updateActiveLineFromAudio(audio);
    };

    audio.addEventListener("timeupdate", () => onSync(false));
    audio.addEventListener("seeked", () => onSync(true));
    audio.addEventListener("ratechange", () => onSync(true));
    audio.addEventListener("play", () => {
      const nb = (window as unknown as Record<string, Record<string, (...args: unknown[]) => void>>).WanzifyNative;
      nb?.updatePlaybackState?.("playing");
      nb?.setBuffering?.(false);
      onSync(true);
    });
    audio.addEventListener("pause", () => {
      const nb = (window as unknown as Record<string, Record<string, (...args: unknown[]) => void>>).WanzifyNative;
      nb?.updatePlaybackState?.("paused");
      onSync(true);
    });
    audio.addEventListener("playing", () => {
      const nb = (window as unknown as Record<string, Record<string, (...args: unknown[]) => void>>).WanzifyNative;
      nb?.setBuffering?.(false);
      onSync(true);
    });
    audio.addEventListener("waiting", () => {
      if (audio.readyState < 3) {
        const nb = (window as unknown as Record<string, Record<string, (...args: unknown[]) => void>>).WanzifyNative;
        nb?.setBuffering?.(true);
      }
    });
  }

  private updateActiveLineFromAudio(audio: HTMLAudioElement | null) {
    if (this.state.lines.length === 0) return;
    const liveSec =
      audio && Number.isFinite(audio.duration) && audio.duration > 0
        ? audio.currentTime
        : this.getLivePlaybackSec();
    const posMs = Math.max(0, Math.round(liveSec * 1000) + this.state.offsetMs + 90);
    const idx = findActiveIndex(this.state.lines, posMs);
    const nextLine = idx >= 0 && idx < this.state.lines.length ? this.state.lines[idx].l : "";
    if (idx !== this.state.activeIndex || nextLine !== this.state.activeLine) {
      this.state = { ...this.state, activeIndex: idx, activeLine: nextLine };
      this.emit();
    }
  }

  private tick() {
    const audio = this.getActiveAudio();
    if (audio && Number.isFinite(audio.duration) && audio.duration > 0) {
      this.bindAudioElement(audio);
      if (!audio.paused) {
        this.pushNativeAudioPosition(audio, false);
        this.updateActiveLineFromAudio(audio);
      }
    } else if (this.msAnchorAt > 0) {
      this.updateActiveLineFromAudio(null);
    }

    // Fallback sinkronisasi jika mediaSession berubah tanpa event MusicProvider
    const active = (window as unknown as Record<string, unknown>).__wanzifyActiveTrack as CanonicalTrackInfo | undefined;
    if (active && active.canonicalId && active.canonicalId !== this.state.trackId) {
      void this.loadCanonicalTrack(active, false);
      return;
    }

    const ms = typeof navigator !== "undefined" ? navigator.mediaSession : null;
    const title = ms?.metadata?.title?.trim() || "";
    const artist = ms?.metadata?.artist?.trim() || "Data belum tersedia";
    if (!active && title && title !== "WANZIFY") {
      let vid = "";
      try {
        for (const art of ms?.metadata?.artwork || []) {
          const found = extractYouTubeVideoIdFromUrl(art?.src);
          if (found) {
            vid = found;
            break;
          }
        }
      } catch {
        // ignore
      }
      const fallbackId = vid ? `yt:${vid}` : normalizeTrackKey(title, artist);
      if (fallbackId !== this.state.trackId) {
        void this.loadTrack(title, artist, false, vid);
      }
    }
  }

  private getStorageKey(): string {
    return this.state.trackId || this.state.trackKey;
  }

  public getSavedOffsetMs(idOrKey: string): number {
    const db = safeReadJson<Record<string, number>>(OFFSET_KEY, {});
    const val = Number(db[idOrKey] || 0);
    return Number.isFinite(val) && Math.abs(val) <= 30000 ? val : 0;
  }

  public setOffsetMs(nextOffsetMs: number) {
    const storageKey = this.getStorageKey();
    if (!storageKey) return;
    const clamped = Math.max(-30000, Math.min(30000, Math.round(nextOffsetMs)));
    const db = safeReadJson<Record<string, number>>(OFFSET_KEY, {});
    db[storageKey] = clamped;
    safeWriteJson(OFFSET_KEY, db);

    this.state = { ...this.state, offsetMs: clamped };
    this.pushNativeLyrics();
    this.updateActiveLineFromAudio(this.getActiveAudio());
    this.emit();
  }

  public saveManualLyrics(rawText: string, source = "manual", lrcDurationSec = 0) {
    const storageKey = this.getStorageKey();
    if (!storageKey) return;
    const cleaned = rawText.trim();
    const audioDur = this.getLiveDurationSec() || this.state.audioDurationSec;

    const lrcLines = parseLrcString(cleaned);
    const isSynced = lrcLines.length > 0;
    const rawLines = isSynced ? lrcLines : buildPlainFallbackLines(cleaned, audioDur);

    const db = safeReadJson<Record<string, ManualLyricRecord>>(MANUAL_KEY, {});
    db[storageKey] = {
      trackId: storageKey,
      title: this.state.title,
      artist: this.state.artist,
      rawText: cleaned,
      isSynced,
      lrcDurationSec: lrcDurationSec || audioDur,
      source,
      updatedAt: Date.now(),
    };
    safeWriteJson(MANUAL_KEY, db);

    const aligned = isSynced
      ? alignLinesToAudio(rawLines, audioDur, lrcDurationSec, this.state.variant)
      : { lines: rawLines, tempoScale: 1 };

    this.state = {
      ...this.state,
      lines: aligned.lines,
      tempoScale: aligned.tempoScale,
      isSynced,
      isManual: true,
      verified: true,
      source,
      lrcDurationSec: lrcDurationSec || audioDur,
      status: aligned.lines.length > 0 ? "ready" : "unavailable",
      statusMessage: aligned.lines.length > 0 ? "" : "Lyrics belum tersedia",
      activeIndex: -1,
      activeLine: "",
    };
    this.pushNativeLyrics();
    this.updateActiveLineFromAudio(this.getActiveAudio());
    this.emit();
  }

  public getManualLyricsRaw(idOrKey: string): string {
    const db = safeReadJson<Record<string, ManualLyricRecord>>(MANUAL_KEY, {});
    return db[idOrKey]?.rawText || db[this.getStorageKey()]?.rawText || "";
  }

  public clearManualLyrics() {
    const storageKey = this.getStorageKey();
    if (!storageKey) return;
    const db = safeReadJson<Record<string, ManualLyricRecord>>(MANUAL_KEY, {});
    delete db[storageKey];
    safeWriteJson(MANUAL_KEY, db);
    void this.loadTrack(this.state.title, this.state.artist, true, this.state.videoId);
  }

  public async loadCanonicalTrack(info: CanonicalTrackInfo, forceRefresh = false) {
    await this.loadTrack(
      info.title,
      info.artist,
      forceRefresh,
      info.videoId,
      info.canonicalId,
      info.uploader,
      info.thumbnail,
      info.duration
    );
  }

  public async loadTrack(
    title: string,
    artist: string,
    forceRefresh = false,
    explicitVideoId = "",
    explicitCanonicalId = "",
    explicitUploader = "",
    explicitArtwork = "",
    explicitDurationSec = 0
  ) {
    const videoId = isValidYouTubeId(explicitVideoId) ? explicitVideoId.trim() : "";
    const trackKey = normalizeTrackKey(title, artist);
    const trackId = explicitCanonicalId || (videoId ? `yt:${videoId}` : trackKey);
    const audioDur = explicitDurationSec > 10 ? Math.round(explicitDurationSec) : this.getLiveDurationSec();
    const savedOffset = this.getSavedOffsetMs(trackId);

    // Batalkan request lama seketika (mencegah data lagu lama masuk ke lagu baru)
    this.abortController?.abort();
    const controller = new AbortController();
    this.abortController = controller;
    const token = ++this.fetchToken;

    // 1. Cek database lirik manual berbasis Unique Track ID
    const manualDb = safeReadJson<Record<string, ManualLyricRecord>>(MANUAL_KEY, {});
    const manual = manualDb[trackId];
    if (manual && manual.rawText.trim().length > 0) {
      const parsed = manual.isSynced
        ? parseLrcString(manual.rawText)
        : buildPlainFallbackLines(manual.rawText, audioDur);
      const aligned = manual.isSynced
        ? alignLinesToAudio(parsed, audioDur, manual.lrcDurationSec, "original")
        : { lines: parsed, tempoScale: 1 };

      this.state = {
        trackId,
        trackKey,
        videoId,
        title,
        artist,
        uploader: explicitUploader || artist,
        artwork: explicitArtwork,
        variant: "original",
        source: manual.source || "manual",
        isSynced: manual.isSynced,
        isManual: true,
        verified: true,
        tempoScale: aligned.tempoScale,
        offsetMs: savedOffset,
        status: aligned.lines.length > 0 ? "ready" : "unavailable",
        statusMessage: aligned.lines.length > 0 ? "" : "Lyrics belum tersedia",
        lines: aligned.lines,
        activeIndex: -1,
        activeLine: "",
        audioDurationSec: audioDur,
        lrcDurationSec: manual.lrcDurationSec,
      };
      this.pushNativeLyrics();
      this.updateActiveLineFromAudio(this.getActiveAudio());
      this.emit();
      return;
    }

    // 2. Cek cache lokal berbasis Unique Track ID (tidak pernah tertukar antar lagu)
    const cacheId = `${trackId}|${Math.round(audioDur / 10)}`;
    if (!forceRefresh) {
      const cacheDb = safeReadJson<Record<string, { state: Partial<UnifiedLyricsState>; ts: number }>>(CACHE_KEY, {});
      const hit = cacheDb[cacheId];
      if (hit && hit.state) {
        const lines = Array.isArray(hit.state.lines) ? hit.state.lines : [];
        const status = lines.length > 0 ? "ready" : "unavailable";
        this.state = {
          trackId,
          trackKey,
          videoId,
          title: hit.state.title || title,
          artist: hit.state.artist || artist,
          uploader: hit.state.uploader || explicitUploader || artist,
          artwork: explicitArtwork,
          variant: hit.state.variant || "original",
          source: hit.state.source || "cache",
          isSynced: Boolean(hit.state.isSynced),
          isManual: false,
          verified: Boolean(hit.state.verified),
          tempoScale: hit.state.tempoScale || 1,
          offsetMs: savedOffset,
          status,
          statusMessage: status === "ready" ? "" : "Lyrics belum tersedia",
          lines,
          activeIndex: -1,
          activeLine: "",
          audioDurationSec: audioDur,
          lrcDurationSec: hit.state.lrcDurationSec || 0,
        };
        this.pushNativeLyrics(status);
        this.updateActiveLineFromAudio(this.getActiveAudio());
        this.emit();
        return;
      }
    }

    // 3. Bersihkan data lagu sebelumnya segera sebelum request baru
    this.state = {
      trackId,
      trackKey,
      videoId,
      title: title || "Data belum tersedia",
      artist: artist || "Data belum tersedia",
      uploader: explicitUploader || artist || "Data belum tersedia",
      artwork: explicitArtwork,
      variant: "original",
      source: "",
      isSynced: false,
      isManual: false,
      verified: false,
      tempoScale: 1,
      offsetMs: savedOffset,
      status: "loading",
      statusMessage: "Memuat lirik...",
      lines: [],
      activeIndex: -1,
      activeLine: "",
      audioDurationSec: audioDur,
      lrcDurationSec: 0,
    };
    this.pushNativeLyrics("loading");
    this.emit();

    try {
      // 4. Verifikasi metadata resmi berdasarkan unique videoId (bila tersedia)
      let queryTitle = title;
      let queryArtist = artist;
      let queryUploader = explicitUploader || artist;
      let isVerifiedMeta = false;

      if (videoId) {
        const verifiedMeta = await verifyTrackViaServer(videoId, controller.signal);
        if (token !== this.fetchToken) return;
        if (verifiedMeta && verifiedMeta.verified) {
          isVerifiedMeta = true;
          if (!queryTitle || queryTitle === "Data belum tersedia" || queryTitle === "WANZIFY") {
            queryTitle = verifiedMeta.title;
          }
          if (!queryArtist || queryArtist === "Data belum tersedia" || queryArtist === "WANZIFY") {
            queryArtist = verifiedMeta.artist;
          }
          if (verifiedMeta.uploader) {
            queryUploader = verifiedMeta.uploader;
          }
        }
      }

      if (!queryTitle || queryTitle === "Data belum tersedia") {
        this.state = {
          ...this.state,
          status: "unavailable",
          statusMessage: "Lyrics belum tersedia",
          lines: [],
        };
        this.pushNativeLyrics("unavailable");
        this.emit();
        return;
      }

      // 5. Ambil lirik terverifikasi menggunakan ID + judul + artis + uploader + durasi
      const qs = new URLSearchParams();
      qs.set("title", queryTitle);
      if (queryArtist && queryArtist !== "Data belum tersedia") qs.set("artist", queryArtist);
      if (queryUploader && queryUploader !== "Data belum tersedia") qs.set("uploader", queryUploader);
      if (audioDur > 0) qs.set("duration", String(audioDur));
      if (videoId) qs.set("videoId", videoId);

      const res = await fetch(`/api/music/lyrics/universal?${qs.toString()}`, {
        signal: controller.signal,
      });
      if (token !== this.fetchToken) return;
      const data = res.ok ? await res.json() : null;
      if (token !== this.fetchToken) return;

      const best = data?.best;
      if (best) {
        const syncedLines = best.syncedLyrics ? parseLrcString(best.syncedLyrics) : [];
        const isSynced = syncedLines.length > 0;
        const rawLines = isSynced ? syncedLines : buildPlainFallbackLines(best.plainLyrics || "", audioDur);
        const variant = String(data.variant || "original");
        const lrcDur = Number(best.duration) || 0;
        const aligned = isSynced
          ? alignLinesToAudio(rawLines, audioDur, lrcDur, variant, Number(data?.introOffsetMs) || 0)
          : { lines: rawLines, tempoScale: 1 };

        if (aligned.lines.length > 0) {
          this.state = {
            trackId,
            trackKey,
            videoId,
            title: queryTitle,
            artist: queryArtist,
            uploader: queryUploader,
            artwork: explicitArtwork,
            variant,
            source: String(best.source || "lrclib"),
            isSynced,
            isManual: false,
            verified: isVerifiedMeta || Boolean(best.confidence >= 60),
            tempoScale: aligned.tempoScale,
            offsetMs: savedOffset,
            status: "ready",
            statusMessage: "",
            lines: aligned.lines,
            activeIndex: -1,
            activeLine: "",
            audioDurationSec: audioDur,
            lrcDurationSec: lrcDur,
          };

          const cacheDb = safeReadJson<Record<string, { state: Partial<UnifiedLyricsState>; ts: number }>>(CACHE_KEY, {});
          const keys = Object.keys(cacheDb);
          if (keys.length >= MAX_CACHE && !cacheDb[cacheId]) delete cacheDb[keys[0]];
          cacheDb[cacheId] = {
            ts: Date.now(),
            state: {
              title: this.state.title,
              artist: this.state.artist,
              uploader: this.state.uploader,
              variant: this.state.variant,
              source: this.state.source,
              isSynced: this.state.isSynced,
              verified: this.state.verified,
              tempoScale: this.state.tempoScale,
              lines: this.state.lines,
              lrcDurationSec: this.state.lrcDurationSec,
            },
          };
          safeWriteJson(CACHE_KEY, cacheDb);

          this.pushNativeLyrics("ready");
          this.updateActiveLineFromAudio(this.getActiveAudio());
          this.emit();
          return;
        }
      }

      this.state = {
        ...this.state,
        title: queryTitle,
        artist: queryArtist,
        uploader: queryUploader,
        verified: isVerifiedMeta,
        status: "unavailable",
        statusMessage: "Lyrics belum tersedia",
        lines: [],
        activeIndex: -1,
        activeLine: "",
      };
      this.pushNativeLyrics("unavailable");
      this.emit();
    } catch {
      if (token !== this.fetchToken) return;
      this.state = {
        ...this.state,
        status: "unavailable",
        statusMessage: "Lyrics belum tersedia",
        lines: [],
        activeIndex: -1,
        activeLine: "",
      };
      this.pushNativeLyrics("unavailable");
      this.emit();
    }
  }
}

export const unifiedLyricsHub = new UnifiedLyricsHub();
