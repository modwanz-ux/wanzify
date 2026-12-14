const PLAYER_STATE = {
  UNSTARTED: -1,
  ENDED: 0,
  PLAYING: 1,
  PAUSED: 2,
  BUFFERING: 3,
  CUED: 5,
} as const;

const CLIENT_PIPED_APIS = [
  'https://api.piped.private.coffee',
  'https://pipedapi.kavin.rocks',
  'https://pipedapi.adminforge.de',
];

interface PlayerEvents {
  onReady?: (ev: { target: HybridAudioPlayer }) => void;
  onStateChange?: (ev: { data: number; target: HybridAudioPlayer }) => void;
  onError?: () => void;
}

interface PlayerOptions {
  height?: string | number;
  width?: string | number;
  videoId?: string;
  playerVars?: Record<string, string | number>;
  events?: PlayerEvents;
}

interface RealYTInstance {
  loadVideoById: (videoId: string) => void;
  cueVideoById?: (videoId: string) => void;
  playVideo: () => void;
  pauseVideo: () => void;
  seekTo: (seconds: number, allowSeekAhead?: boolean) => void;
  setVolume: (volume: number) => void;
  mute: () => void;
  unMute: () => void;
  setPlaybackRate: (rate: number) => void;
  getCurrentTime: () => number;
  getDuration: () => number;
  getPlayerState: () => number;
  getIframe?: () => HTMLIFrameElement | null;
  destroy: () => void;
}

type RealYTConstructor = new (
  el: string | HTMLElement,
  opts?: {
    height?: string | number;
    width?: string | number;
    videoId?: string;
    playerVars?: Record<string, string | number>;
    events?: {
      onReady?: (ev: { target: RealYTInstance }) => void;
      onStateChange?: (ev: { data: number; target: RealYTInstance }) => void;
      onError?: () => void;
    };
  }
) => RealYTInstance;

type ActiveEngine = 'audio' | 'youtube';

interface StreamWindow extends Window {
  YT?: {
    Player?: unknown;
    PlayerState?: typeof PLAYER_STATE;
    loading?: number;
    loaded?: number;
  };
  onYouTubeIframeAPIReady?: () => void;
}

let realYTConstructor: RealYTConstructor | null = null;
let realYTLoadPromise: Promise<RealYTConstructor | null> | null = null;
let streamFailureStreak = 0;
let streamCooldownUntil = 0;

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

async function fetchJsonWithTimeout<T>(url: string, timeoutMs: number): Promise<T | null> {
  const controller = new AbortController();
  const timer = window.setTimeout(() => controller.abort(), timeoutMs);
  try {
    const res = await fetch(url, { signal: controller.signal });
    if (!res.ok) return null;
    return (await res.json()) as T;
  } catch {
    return null;
  } finally {
    window.clearTimeout(timer);
  }
}

async function resolveClientAudioUrl(videoId: string): Promise<string | null> {
  const serverTask = fetchJsonWithTimeout<{
    ok?: boolean;
    directUrl?: string | null;
    proxyUrl?: string;
  }>(`/api/music/stream?videoId=${encodeURIComponent(videoId)}&mode=json`, 2800).then(
    (data) => {
      if (!data?.ok) return null;
      return data.directUrl || data.proxyUrl || null;
    }
  );

  const pipedTasks = CLIENT_PIPED_APIS.map((base) =>
    fetchJsonWithTimeout<{
      audioStreams?: Array<{ url?: string; mimeType?: string; bitrate?: number }>;
    }>(`${base}/streams/${encodeURIComponent(videoId)}`, 2600).then((data) => {
      const streams = (data?.audioStreams ?? [])
        .filter((s) => Boolean(s.url))
        .sort((a, b) => {
          const aMp4 = a.mimeType?.includes('mp4') ? 1 : 0;
          const bMp4 = b.mimeType?.includes('mp4') ? 1 : 0;
          if (aMp4 !== bMp4) return bMp4 - aMp4;
          return (b.bitrate ?? 0) - (a.bitrate ?? 0);
        });
      return streams[0]?.url ?? null;
    })
  );

  return firstNonNull([serverTask, ...pipedTasks]);
}

function ensureRealYouTubeAPI(): Promise<RealYTConstructor | null> {
  if (typeof window === 'undefined') return Promise.resolve(null);
  if (realYTConstructor) return Promise.resolve(realYTConstructor);

  const win = window as unknown as StreamWindow;
  if (typeof win.YT?.Player === 'function' && win.YT.Player !== HybridAudioPlayer) {
    realYTConstructor = win.YT.Player as RealYTConstructor;
    return Promise.resolve(realYTConstructor);
  }

  if (realYTLoadPromise) return realYTLoadPromise;

  realYTLoadPromise = new Promise((resolve) => {
    let done = false;
    const finish = (ctor: RealYTConstructor | null) => {
      if (done) return;
      done = true;
      if (ctor) realYTConstructor = ctor;
      resolve(ctor);
    };

    if (win.YT?.Player === HybridAudioPlayer) {
      delete win.YT.Player;
      win.YT.loading = 0;
      win.YT.loaded = 0;
    }

    const prevReady = win.onYouTubeIframeAPIReady;
    win.onYouTubeIframeAPIReady = () => {
      if (typeof prevReady === 'function') {
        try {
          prevReady();
        } catch {
          // ignore
        }
      }
      if (typeof win.YT?.Player === 'function' && win.YT.Player !== HybridAudioPlayer) {
        finish(win.YT.Player as RealYTConstructor);
      }
    };

    const existing = document.querySelector(
      'script[src="https://www.youtube.com/iframe_api"]'
    );
    if (!existing) {
      const tag = document.createElement('script');
      tag.src = 'https://www.youtube.com/iframe_api';
      tag.async = true;
      tag.onerror = () => finish(null);
      document.head.appendChild(tag);
    }

    const poll = window.setInterval(() => {
      if (typeof win.YT?.Player === 'function' && win.YT.Player !== HybridAudioPlayer) {
        window.clearInterval(poll);
        finish(win.YT.Player as RealYTConstructor);
      }
    }, 120);

    window.setTimeout(() => {
      window.clearInterval(poll);
      finish(
        typeof win.YT?.Player === 'function' && win.YT.Player !== HybridAudioPlayer
          ? (win.YT.Player as RealYTConstructor)
          : null
      );
    }, 8000);
  });

  return realYTLoadPromise;
}

class HybridAudioPlayer {
  private el: string | HTMLElement;
  private opts: PlayerOptions;
  private events: PlayerEvents;
  private audio: HTMLAudioElement;
  private ytPlayer: RealYTInstance | null = null;
  private ytReady = false;
  private ytInitInFlight = false;
  private activeEngine: ActiveEngine = 'audio';
  private state: number = PLAYER_STATE.UNSTARTED;
  private currentVideoId = '';
  private desiredAutoplay = true;
  private desiredVolume = 100;
  private desiredMuted = false;
  private desiredRate = 1;
  private pendingSeek: number | null = null;
  private loadSeq = 0;
  private switchingSource = false;
  private destroyed = false;

  constructor(el: string | HTMLElement, opts?: PlayerOptions) {
    this.el = el;
    this.opts = opts ?? {};
    this.events = opts?.events ?? {};

    this.audio = document.createElement('audio');
    this.audio.preload = 'auto';
    this.audio.setAttribute('playsinline', 'true');
    this.audio.style.display = 'none';
    document.body.appendChild(this.audio);

    this.bindAudioEvents();

    // Siapkan YouTube IFrame API asli di latar belakang untuk fallback instan
    window.setTimeout(() => {
      if (!this.destroyed) {
        void ensureRealYouTubeAPI();
      }
    }, 40);

    if (opts?.videoId) {
      const shouldAutoplay = Number(opts.playerVars?.autoplay ?? 0) === 1;
      if (shouldAutoplay) {
        this.loadVideoById(opts.videoId);
      } else {
        this.cueVideoById(opts.videoId);
      }
    }

    window.setTimeout(() => {
      if (!this.destroyed) {
        this.events.onReady?.({ target: this });
      }
    }, 0);
  }

  private emitState(nextState: number) {
    if (this.destroyed) return;
    this.state = nextState;
    this.events.onStateChange?.({ data: nextState, target: this });
  }

  private bindAudioEvents() {
    this.audio.addEventListener('loadedmetadata', () => {
      if (this.activeEngine !== 'audio') return;
      if (this.pendingSeek !== null) {
        const target = this.pendingSeek;
        this.pendingSeek = null;
        if (Number.isFinite(target)) {
          this.audio.currentTime = Math.max(0, target);
        }
      }
    });

    this.audio.addEventListener('waiting', () => {
      if (this.destroyed || this.activeEngine !== 'audio' || !this.currentVideoId) return;
      this.emitState(PLAYER_STATE.BUFFERING);
    });

    this.audio.addEventListener('playing', () => {
      if (this.destroyed || this.activeEngine !== 'audio') return;
      this.switchingSource = false;
      streamFailureStreak = 0;
      this.emitState(PLAYER_STATE.PLAYING);
    });

    this.audio.addEventListener('pause', () => {
      if (
        this.destroyed ||
        this.activeEngine !== 'audio' ||
        this.switchingSource ||
        this.audio.ended
      ) {
        return;
      }
      this.emitState(PLAYER_STATE.PAUSED);
    });

    this.audio.addEventListener('ended', () => {
      if (this.destroyed || this.activeEngine !== 'audio') return;
      this.emitState(PLAYER_STATE.ENDED);
    });

    this.audio.addEventListener('error', () => {
      if (
        this.destroyed ||
        this.activeEngine !== 'audio' ||
        !this.currentVideoId ||
        !this.audio.getAttribute('src')
      ) {
        return;
      }
      // Stream HTML5 gagal -> langsung alihkan ke YouTube IFrame tanpa melompati lagu
      this.switchingSource = false;
      this.recordStreamFailure();
      const seq = this.loadSeq;
      void this.fallbackToYouTube(this.currentVideoId, this.desiredAutoplay, seq);
    });
  }

  private recordStreamFailure() {
    streamFailureStreak += 1;
    if (streamFailureStreak >= 2) {
      streamCooldownUntil = Date.now() + 10 * 60 * 1000;
    }
  }

  private stopAudioElement() {
    this.switchingSource = true;
    this.audio.pause();
    this.audio.removeAttribute('src');
    this.audio.load();
    this.switchingSource = false;
  }

  private pauseYouTubeElement() {
    if (this.ytPlayer && this.ytReady) {
      try {
        this.ytPlayer.pauseVideo();
      } catch {
        // ignore
      }
    }
  }

  private applyYouTubeSettings() {
    if (!this.ytPlayer || !this.ytReady) return;
    try {
      this.ytPlayer.setVolume(this.desiredVolume);
      if (this.desiredMuted) {
        this.ytPlayer.mute();
      } else {
        this.ytPlayer.unMute();
      }
      this.ytPlayer.setPlaybackRate(this.desiredRate);
    } catch {
      // ignore
    }
  }

  private async fallbackToYouTube(videoId: string, autoplay: boolean, seq: number) {
    if (this.destroyed || seq !== this.loadSeq) return;

    this.stopAudioElement();
    this.activeEngine = 'youtube';

    const Ctor = await ensureRealYouTubeAPI();
    if (this.destroyed || seq !== this.loadSeq) return;

    if (!Ctor) {
      this.events.onError?.();
      return;
    }

    if (this.ytPlayer && this.ytReady) {
      try {
        if (autoplay) {
          this.ytPlayer.loadVideoById(videoId);
        } else if (this.ytPlayer.cueVideoById) {
          this.ytPlayer.cueVideoById(videoId);
        } else {
          this.ytPlayer.loadVideoById(videoId);
          this.ytPlayer.pauseVideo();
        }
        this.applyYouTubeSettings();
        if (this.pendingSeek !== null) {
          this.ytPlayer.seekTo(this.pendingSeek, true);
          this.pendingSeek = null;
        }
      } catch {
        this.events.onError?.();
      }
      return;
    }

    if (this.ytInitInFlight) return;
    this.ytInitInFlight = true;

    try {
      this.ytPlayer = new Ctor(this.el, {
        height: this.opts.height ?? '100%',
        width: this.opts.width ?? '100%',
        videoId,
        playerVars: {
          ...(this.opts.playerVars ?? {}),
          autoplay: autoplay ? 1 : 0,
          playsinline: 1,
          enablejsapi: 1,
          origin: window.location.origin,
        },
        events: {
          onReady: (ev) => {
            this.ytInitInFlight = false;
            this.ytReady = true;
            this.ytPlayer = ev.target;
            this.applyYouTubeSettings();
            if (this.activeEngine !== 'youtube' || this.destroyed) {
              this.pauseYouTubeElement();
              return;
            }
            if (this.currentVideoId && this.currentVideoId !== videoId) {
              if (this.desiredAutoplay) {
                ev.target.loadVideoById(this.currentVideoId);
              } else if (ev.target.cueVideoById) {
                ev.target.cueVideoById(this.currentVideoId);
              }
            } else if (this.desiredAutoplay) {
              ev.target.playVideo();
            }
            if (this.pendingSeek !== null) {
              ev.target.seekTo(this.pendingSeek, true);
              this.pendingSeek = null;
            }
          },
          onStateChange: (ev) => {
            if (this.destroyed || this.activeEngine !== 'youtube') return;
            this.emitState(ev.data);
          },
          onError: () => {
            if (this.destroyed || this.activeEngine !== 'youtube') return;
            this.events.onError?.();
          },
        },
      });
    } catch {
      this.ytInitInFlight = false;
      this.events.onError?.();
    }
  }

  private async startTrack(videoId: string, autoplay: boolean) {
    if (this.destroyed || !videoId) return;

    const seq = ++this.loadSeq;
    this.currentVideoId = videoId;
    this.desiredAutoplay = autoplay;
    this.pendingSeek = null;

    if (autoplay) {
      this.emitState(PLAYER_STATE.BUFFERING);
    }

    // Jika stream sedang dalam cooldown, langsung pakai YouTube IFrame agar instan
    if (Date.now() < streamCooldownUntil) {
      void this.fallbackToYouTube(videoId, autoplay, seq);
      return;
    }

    const audioUrl = await resolveClientAudioUrl(videoId);
    if (this.destroyed || seq !== this.loadSeq) return;

    if (!audioUrl) {
      this.recordStreamFailure();
      void this.fallbackToYouTube(videoId, autoplay, seq);
      return;
    }

    this.pauseYouTubeElement();
    this.activeEngine = 'audio';
    this.switchingSource = true;
    this.audio.src = audioUrl;
    this.audio.volume = Math.max(0, Math.min(1, this.desiredVolume / 100));
    this.audio.muted = this.desiredMuted;
    this.audio.playbackRate = this.desiredRate;
    this.audio.load();

    if (autoplay) {
      const p = this.audio.play();
      if (p && typeof p.catch === 'function') {
        p.catch(() => {
          if (this.destroyed || seq !== this.loadSeq || this.activeEngine !== 'audio') return;
          this.switchingSource = false;
          this.emitState(PLAYER_STATE.PAUSED);
        });
      }
    } else {
      this.switchingSource = false;
      this.emitState(PLAYER_STATE.CUED);
    }
  }

  loadVideoById(videoId: string) {
    void this.startTrack(videoId, true);
  }

  cueVideoById(videoId: string) {
    void this.startTrack(videoId, false);
  }

  playVideo() {
    if (this.destroyed) return;
    this.desiredAutoplay = true;
    if (this.activeEngine === 'youtube') {
      if (this.ytPlayer && this.ytReady) {
        try {
          this.ytPlayer.playVideo();
        } catch {
          // ignore
        }
      }
      return;
    }
    const p = this.audio.play();
    if (p && typeof p.catch === 'function') {
      p.catch(() => {
        this.switchingSource = false;
        this.emitState(PLAYER_STATE.PAUSED);
      });
    }
  }

  pauseVideo() {
    if (this.destroyed) return;
    this.desiredAutoplay = false;
    if (this.activeEngine === 'youtube') {
      this.pauseYouTubeElement();
      return;
    }
    this.switchingSource = false;
    this.audio.pause();
  }

  seekTo(seconds: number, allowSeekAhead = true) {
    if (this.destroyed || !Number.isFinite(seconds)) return;
    const safeSec = Math.max(0, seconds);
    if (this.activeEngine === 'youtube') {
      if (this.ytPlayer && this.ytReady) {
        try {
          this.ytPlayer.seekTo(safeSec, allowSeekAhead);
        } catch {
          // ignore
        }
      } else {
        this.pendingSeek = safeSec;
      }
      return;
    }
    if (this.audio.readyState < 1) {
      this.pendingSeek = safeSec;
      return;
    }
    this.audio.currentTime = safeSec;
  }

  setVolume(volume: number) {
    if (this.destroyed || !Number.isFinite(volume)) return;
    this.desiredVolume = Math.max(0, Math.min(100, volume));
    this.audio.volume = this.desiredVolume / 100;
    if (this.ytPlayer && this.ytReady) {
      try {
        this.ytPlayer.setVolume(this.desiredVolume);
      } catch {
        // ignore
      }
    }
  }

  mute() {
    if (this.destroyed) return;
    this.desiredMuted = true;
    this.audio.muted = true;
    if (this.ytPlayer && this.ytReady) {
      try {
        this.ytPlayer.mute();
      } catch {
        // ignore
      }
    }
  }

  unMute() {
    if (this.destroyed) return;
    this.desiredMuted = false;
    this.audio.muted = false;
    if (this.ytPlayer && this.ytReady) {
      try {
        this.ytPlayer.unMute();
      } catch {
        // ignore
      }
    }
  }

  setPlaybackRate(rate: number) {
    if (this.destroyed || !Number.isFinite(rate) || rate <= 0) return;
    this.desiredRate = rate;
    this.audio.playbackRate = rate;
    if (this.ytPlayer && this.ytReady) {
      try {
        this.ytPlayer.setPlaybackRate(rate);
      } catch {
        // ignore
      }
    }
  }

  getCurrentTime(): number {
    if (this.activeEngine === 'youtube' && this.ytPlayer && this.ytReady) {
      try {
        const t = this.ytPlayer.getCurrentTime();
        return Number.isFinite(t) ? t : 0;
      } catch {
        return 0;
      }
    }
    return Number.isFinite(this.audio.currentTime) ? this.audio.currentTime : 0;
  }

  getDuration(): number {
    if (this.activeEngine === 'youtube' && this.ytPlayer && this.ytReady) {
      try {
        const d = this.ytPlayer.getDuration();
        return Number.isFinite(d) ? d : 0;
      } catch {
        return 0;
      }
    }
    return Number.isFinite(this.audio.duration) ? this.audio.duration : 0;
  }

  getPlayerState(): number {
    if (this.activeEngine === 'youtube' && this.ytPlayer && this.ytReady) {
      try {
        return this.ytPlayer.getPlayerState();
      } catch {
        return this.state;
      }
    }
    return this.state;
  }

  getIframe(): HTMLIFrameElement | null {
    if (this.activeEngine === 'youtube' && this.ytPlayer?.getIframe) {
      try {
        return this.ytPlayer.getIframe();
      } catch {
        return null;
      }
    }
    return null;
  }

  destroy() {
    this.destroyed = true;
    this.loadSeq += 1;
    this.currentVideoId = '';
    this.stopAudioElement();
    this.audio.remove();
    if (this.ytPlayer) {
      try {
        this.ytPlayer.destroy();
      } catch {
        // ignore
      }
      this.ytPlayer = null;
    }
  }
}

export function installHtml5AudioYTShim() {
  if (typeof window === 'undefined') return;
  const win = window as unknown as StreamWindow;
  if (typeof win.YT?.Player === 'function' && win.YT.Player !== HybridAudioPlayer) {
    realYTConstructor = win.YT.Player as RealYTConstructor;
  }
  win.YT = {
    Player: HybridAudioPlayer,
    PlayerState: PLAYER_STATE,
    loading: 0,
    loaded: 0,
  };
}
