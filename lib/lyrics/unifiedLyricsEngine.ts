export interface UnifiedLyricLine {
  t: number; // timeMs
  l: string; // text
}

export interface UnifiedLyricsState {
  trackKey: string;
  title: string;
  artist: string;
  variant: string;
  source: string;
  isSynced: boolean;
  isManual: boolean;
  tempoScale: number;
  offsetMs: number;
  status: "idle" | "loading" | "ready" | "unavailable";
  lines: UnifiedLyricLine[];
  activeIndex: number;
  activeLine: string;
  audioDurationSec: number;
  lrcDurationSec: number;
}

export interface ManualLyricRecord {
  title: string;
  artist: string;
  rawText: string;
  isSynced: boolean;
  lrcDurationSec: number;
  source: string;
  updatedAt: number;
}

const CACHE_KEY = "wanzify_unified_lyrics_cache_v4";
const MANUAL_KEY = "wanzify_manual_lyrics_v1";
const OFFSET_KEY = "wanzify_lyric_offsets_v1";
const MAX_CACHE = 80;

type Listener = (state: UnifiedLyricsState) => void;

export function normalizeTrackKey(title: string, artist: string): string {
  const t = String(title || "").trim().toLowerCase().replace(/\s+/g, " ");
  const a = String(artist || "").trim().toLowerCase().replace(/\s+/g, " ");
  return `${t}|${a}`;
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
        out.push({ t, l: text });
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

/**
 * Fallback sinkronisasi untuk lirik polos (tanpa timestamp LRC):
 * Mendistribusikan waktu baris secara proporsional berdasarkan panjang vokal
 * terhadap durasi aktual audio agar tetap mengikuti posisi pemutaran & seek.
 */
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

/**
 * Menghitung skala tempo & alignment untuk lagu Speed Up, Slow Down, Nightcore,
 * DJ Remix, atau video YouTube dengan intro tambahan.
 */
export function alignLinesToAudio(
  rawLines: UnifiedLyricLine[],
  audioDurationSec: number,
  lrcDurationSec: number,
  variant: string
): { lines: UnifiedLyricLine[]; tempoScale: number } {
  if (rawLines.length === 0 || audioDurationSec <= 15 || lrcDurationSec <= 15) {
    return { lines: rawLines, tempoScale: 1 };
  }

  const ratio = audioDurationSec / lrcDurationSec;
  const shouldScaleSpeedUp = variant === "speedup" && ratio >= 0.64 && ratio <= 0.95;
  const shouldScaleSlowDown = variant === "slowdown" && ratio >= 1.05 && ratio <= 1.52;

  if (shouldScaleSpeedUp || shouldScaleSlowDown) {
    const scaled = rawLines.map((item) => ({
      t: Math.max(0, Math.round(item.t * ratio)),
      l: item.l,
    }));
    return { lines: scaled, tempoScale: Math.round(ratio * 100) / 100 };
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
    trackKey: "",
    title: "",
    artist: "",
    variant: "original",
    source: "",
    isSynced: false,
    isManual: false,
    tempoScale: 1,
    offsetMs: 0,
    status: "idle",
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

    // Bersihkan offset lama yang korup (misalnya bug 88s di localStorage lama)
    this.sanitizeLegacyOffsets();
    this.hookMediaSessionPosition();

    // Pasang global reference agar Android WebView & komponen lain berbagi 1 sumber kebenaran
    (window as unknown as Record<string, unknown>).__wanzifyLyricsHub = this;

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

  private sanitizeLegacyOffsets() {
    try {
            // Perbaiki cache localStorage lama (Starboy dengan videoId Rockstar & lyricsGlobalOffsetMs ekstrem)
      const seedFixed = localStorage.getItem("wanzify_starboy_seed_fix_v1");
      if (!seedFixed) {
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
          if (rec.videoId === "UceaB4D0jpo" && typeof rec.title === "string" && /starboy/i.test(rec.title)) {
            rec.videoId = "34Na4j8AVgA";
            changed = true;
          }
          if (typeof rec.lyricsGlobalOffsetMs === "number" && Math.abs(rec.lyricsGlobalOffsetMs) > 15000) {
            rec.lyricsGlobalOffsetMs = 0;
            changed = true;
          }
          for (const key of Object.keys(rec)) {
            if (patchNode(rec[key])) changed = true;
          }
          return changed;
        };

        for (let i = 0; i < localStorage.length; i++) {
          const k = localStorage.key(i);
          if (!k) continue;
          const raw = localStorage.getItem(k);
          if (!raw || (raw.indexOf("UceaB4D0jpo") === -1 && raw.indexOf("lyricsGlobalOffsetMs") === -1)) continue;
          try {
            const parsed = JSON.parse(raw);
            if (patchNode(parsed)) {
              localStorage.setItem(k, JSON.stringify(parsed));
            }
          } catch {
            // ignore
          }
        }
        localStorage.setItem("wanzify_starboy_seed_fix_v1", "1");
      }

      const migrated = localStorage.getItem("wanzify_lyrics_clean_v5");
      const keysToRemove: string[] = [];

      for (let i = 0; i < localStorage.length; i++) {
        const k = localStorage.key(i);
        if (!k || k === CACHE_KEY || k === MANUAL_KEY || k === OFFSET_KEY || k === "wanzify_lyrics_clean_v5") continue;

        // Hapus cache lirik lama sekali saja agar lirik salah (mis. Rockstar di Starboy) bersih total
        if (!migrated && /lyric.*cache|cached.*lyric|sonara.*lyric/i.test(k)) {
          keysToRemove.push(k);
          continue;
        }

        // Bersihkan semua offset Sync rusak (seperti 88s / 88000ms), baik format angka maupun objek JSON
        if (/offset|sync/i.test(k)) {
          const raw = localStorage.getItem(k);
          if (!raw) continue;
          const num = Number(raw);
          if (Number.isFinite(num) && (Math.abs(num) > 15000 || (Math.abs(num) > 15 && Math.abs(num) < 1000))) {
            localStorage.setItem(k, "0");
            continue;
          }
          if (raw.trim().startsWith("{")) {
            try {
              const obj = JSON.parse(raw) as Record<string, unknown>;
              let dirty = false;
              for (const prop of Object.keys(obj)) {
                const v = Number(obj[prop]);
                if (Number.isFinite(v) && (Math.abs(v) > 15000 || (Math.abs(v) > 15 && Math.abs(v) < 1000))) {
                  obj[prop] = 0;
                  dirty = true;
                }
              }
              if (dirty) localStorage.setItem(k, JSON.stringify(obj));
            } catch {
              // ignore
            }
          }
        }
      }

      for (const k of keysToRemove) {
        localStorage.removeItem(k);
      }
      if (!migrated) {
        localStorage.setItem("wanzify_lyrics_clean_v5", "1");
      }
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
    const nativeBridge = (window as unknown as Record<string, Record<string, (...args: unknown[]) => void>>).WanzifyNative;
    if (!nativeBridge) return;
    const st = statusOverride || this.state.status;
    try {
      if (typeof nativeBridge.setSyncedLyrics === "function") {
        nativeBridge.setSyncedLyrics(
          this.state.trackKey,
          JSON.stringify(this.state.lines),
          st
        );
      }
      if (typeof nativeBridge.updateLyricOffset === "function") {
        nativeBridge.updateLyricOffset(this.state.offsetMs);
      }
    } catch {
      // ignore
    }
  }

  private pushNativeAudioPosition(audio: HTMLAudioElement, force: boolean) {
    const nativeBridge = (window as unknown as Record<string, Record<string, (...args: unknown[]) => void>>).WanzifyNative;
    if (!nativeBridge || typeof nativeBridge.updatePosition !== "function") return;
    const now = Date.now();
    if (!force && now - this.lastNativePosSentAt < 180) return;
    this.lastNativePosSentAt = now;

    const cur = Number.isFinite(audio.currentTime) ? audio.currentTime : 0;
    const dur = Number.isFinite(audio.duration) ? audio.duration : 0;
    const rate = Number.isFinite(audio.playbackRate) ? audio.playbackRate : 1;

    try {
      nativeBridge.updatePosition(cur * 1000, dur * 1000, rate);
      if (typeof nativeBridge.setPlaybackRate === "function") {
        nativeBridge.setPlaybackRate(rate);
      }
      // Pastikan status buffering otomatis bersih jika waktu pemutaran benar-benar bergerak
      if (cur > this.lastKnownAudioTime + 0.05 && typeof nativeBridge.setBuffering === "function") {
        nativeBridge.setBuffering(false);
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
    audio.addEventListener("loadedmetadata", () => {
      onSync(true);
      if (
        this.state.title &&
        Number.isFinite(audio.duration) &&
        audio.duration > 10 &&
        Math.abs(audio.duration - this.state.audioDurationSec) > 3
      ) {
        this.loadTrack(this.state.title, this.state.artist, true);
      }
    });
  }

  private updateActiveLineFromAudio(audio: HTMLAudioElement | null) {
    if (this.state.lines.length === 0) return;
    const liveSec = audio && Number.isFinite(audio.duration) && audio.duration > 0
      ? audio.currentTime
      : this.getLivePlaybackSec();
    const posMs = Math.max(0, Math.round(liveSec * 1000) + this.state.offsetMs + 90);
    const idx = findActiveIndex(this.state.lines, posMs);
    const nextLine = idx >= 0 && idx < this.state.lines.length ? this.state.lines[idx].l : "";
    if (idx !== this.state.activeIndex || nextLine !== this.state.activeLine) {
      this.state = {
        ...this.state,
        activeIndex: idx,
        activeLine: nextLine,
      };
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

    const ms = typeof navigator !== "undefined" ? navigator.mediaSession : null;
    const title = ms?.metadata?.title?.trim() || "";
    const artist = ms?.metadata?.artist?.trim() || "WANZIFY";
    if (title && title !== "WANZIFY") {
      const nextKey = normalizeTrackKey(title, artist);
      if (nextKey !== this.state.trackKey) {
        this.loadTrack(title, artist, false);
      }
    }
  }

  public getSavedOffsetMs(trackKey: string): number {
    const db = safeReadJson<Record<string, number>>(OFFSET_KEY, {});
    const val = Number(db[trackKey] || 0);
    return Number.isFinite(val) && Math.abs(val) <= 30000 ? val : 0;
  }

  public setOffsetMs(nextOffsetMs: number) {
    if (!this.state.trackKey) return;
    const clamped = Math.max(-30000, Math.min(30000, Math.round(nextOffsetMs)));
    const db = safeReadJson<Record<string, number>>(OFFSET_KEY, {});
    db[this.state.trackKey] = clamped;
    safeWriteJson(OFFSET_KEY, db);

    this.state = { ...this.state, offsetMs: clamped };
    this.pushNativeLyrics();
    this.updateActiveLineFromAudio(this.getActiveAudio());
    this.emit();
  }

  public saveManualLyrics(rawText: string, source = "manual", lrcDurationSec = 0) {
    if (!this.state.trackKey) return;
    const cleaned = rawText.trim();
    const audio = this.getActiveAudio();
    const audioDur = audio && Number.isFinite(audio.duration) ? audio.duration : this.state.audioDurationSec;

    const lrcLines = parseLrcString(cleaned);
    const isSynced = lrcLines.length > 0;
    const rawLines = isSynced ? lrcLines : buildPlainFallbackLines(cleaned, audioDur);

    const db = safeReadJson<Record<string, ManualLyricRecord>>(MANUAL_KEY, {});
    db[this.state.trackKey] = {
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
      source,
      lrcDurationSec: lrcDurationSec || audioDur,
      status: aligned.lines.length > 0 ? "ready" : "unavailable",
      activeIndex: -1,
      activeLine: "",
    };
    this.pushNativeLyrics();
    this.updateActiveLineFromAudio(audio);
    this.emit();
  }

  public getManualLyricsRaw(trackKey: string): string {
    const db = safeReadJson<Record<string, ManualLyricRecord>>(MANUAL_KEY, {});
    return db[trackKey]?.rawText || "";
  }

  public clearManualLyrics() {
    if (!this.state.trackKey) return;
    const db = safeReadJson<Record<string, ManualLyricRecord>>(MANUAL_KEY, {});
    delete db[this.state.trackKey];
    safeWriteJson(MANUAL_KEY, db);
    this.loadTrack(this.state.title, this.state.artist, true);
  }

  public async loadTrack(title: string, artist: string, forceRefresh = false) {
    const key = normalizeTrackKey(title, artist);
    const audio = this.getActiveAudio();
    const audioDur = this.getLiveDurationSec();
    const savedOffset = this.getSavedOffsetMs(key);

    // Batalkan request lagu sebelumnya agar tidak menimpa lagu baru
    this.abortController?.abort();
    const controller = new AbortController();
    this.abortController = controller;
    const token = ++this.fetchToken;

    // 1. Cek database lirik manual terlebih dulu (prioritas tertinggi)
    const manualDb = safeReadJson<Record<string, ManualLyricRecord>>(MANUAL_KEY, {});
    const manual = manualDb[key];
    if (manual && manual.rawText.trim().length > 0) {
      const parsed = manual.isSynced
        ? parseLrcString(manual.rawText)
        : buildPlainFallbackLines(manual.rawText, audioDur);
      const aligned = manual.isSynced
        ? alignLinesToAudio(parsed, audioDur, manual.lrcDurationSec, "original")
        : { lines: parsed, tempoScale: 1 };

      this.state = {
        trackKey: key,
        title,
        artist,
        variant: "original",
        source: manual.source || "manual",
        isSynced: manual.isSynced,
        isManual: true,
        tempoScale: aligned.tempoScale,
        offsetMs: savedOffset,
        status: aligned.lines.length > 0 ? "ready" : "unavailable",
        lines: aligned.lines,
        activeIndex: -1,
        activeLine: "",
        audioDurationSec: audioDur,
        lrcDurationSec: manual.lrcDurationSec,
      };
      this.pushNativeLyrics();
      this.updateActiveLineFromAudio(audio);
      this.emit();
      return;
    }

    // 2. Cek cache lokal berdasarkan lagu & bucket durasi
    const cacheId = `${key}|${Math.round(audioDur / 6)}`;
    if (!forceRefresh) {
      const cacheDb = safeReadJson<Record<string, { state: Partial<UnifiedLyricsState>; ts: number }>>(CACHE_KEY, {});
      const hit = cacheDb[cacheId];
      if (hit && Array.isArray(hit.state.lines) && hit.state.lines.length > 0) {
        this.state = {
          trackKey: key,
          title,
          artist,
          variant: hit.state.variant || "original",
          source: hit.state.source || "cache",
          isSynced: Boolean(hit.state.isSynced),
          isManual: false,
          tempoScale: hit.state.tempoScale || 1,
          offsetMs: savedOffset,
          status: "ready",
          lines: hit.state.lines,
          activeIndex: -1,
          activeLine: "",
          audioDurationSec: audioDur,
          lrcDurationSec: hit.state.lrcDurationSec || 0,
        };
        this.pushNativeLyrics();
        this.updateActiveLineFromAudio(audio);
        this.emit();
        return;
      }
    }

    // Bersihkan lirik lagu sebelumnya segera sebelum mengambil lirik baru
    this.state = {
      trackKey: key,
      title,
      artist,
      variant: "original",
      source: "",
      isSynced: false,
      isManual: false,
      tempoScale: 1,
      offsetMs: savedOffset,
      status: "loading",
      lines: [],
      activeIndex: -1,
      activeLine: "",
      audioDurationSec: audioDur,
      lrcDurationSec: 0,
    };
    this.pushNativeLyrics("loading");
    this.emit();

    try {
      const url = `/api/music/lyrics/universal?title=${encodeURIComponent(title)}&artist=${encodeURIComponent(artist)}${audioDur > 0 ? `&duration=${audioDur}` : ""}`;
      const res = await fetch(url, { signal: controller.signal });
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
          ? alignLinesToAudio(rawLines, audioDur, lrcDur, variant)
          : { lines: rawLines, tempoScale: 1 };

        if (aligned.lines.length > 0) {
          this.state = {
            trackKey: key,
            title,
            artist,
            variant,
            source: String(best.source || "lrclib"),
            isSynced,
            isManual: false,
            tempoScale: aligned.tempoScale,
            offsetMs: savedOffset,
            status: "ready",
            lines: aligned.lines,
            activeIndex: -1,
            activeLine: "",
            audioDurationSec: audioDur,
            lrcDurationSec: lrcDur,
          };

          // Simpan ke cache LRU
          const cacheDb = safeReadJson<Record<string, { state: Partial<UnifiedLyricsState>; ts: number }>>(CACHE_KEY, {});
          const keys = Object.keys(cacheDb);
          if (keys.length >= MAX_CACHE && !cacheDb[cacheId]) {
            delete cacheDb[keys[0]];
          }
          cacheDb[cacheId] = {
            ts: Date.now(),
            state: {
              variant: this.state.variant,
              source: this.state.source,
              isSynced: this.state.isSynced,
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
        status: "unavailable",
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
