const PLAYER_STATE = {
  UNSTARTED: -1,
  ENDED: 0,
  PLAYING: 1,
  PAUSED: 2,
  BUFFERING: 3,
  CUED: 5,
} as const;

interface PlayerEvents {
  onReady?: (ev: { target: Html5AudioPlayer }) => void;
  onStateChange?: (ev: { data: number; target: Html5AudioPlayer }) => void;
  onError?: () => void;
}

interface PlayerOptions {
  height?: string | number;
  width?: string | number;
  videoId?: string;
  playerVars?: Record<string, string | number>;
  events?: PlayerEvents;
}

class Html5AudioPlayer {
  private audio: HTMLAudioElement;
  private events: PlayerEvents;
  private state: number = PLAYER_STATE.UNSTARTED;
  private currentVideoId: string = '';
  private pendingSeek: number | null = null;
  private switchingSource: boolean = false;
  private destroyed: boolean = false;

  constructor(_el: string | HTMLElement, opts?: PlayerOptions) {
    this.events = opts?.events ?? {};
    this.audio = document.createElement('audio');
    this.audio.preload = 'auto';
    this.audio.setAttribute('playsinline', 'true');
    this.audio.style.display = 'none';
    document.body.appendChild(this.audio);

    this.bindEvents();

    if (opts?.videoId) {
      const shouldAutoplay = Number(opts.playerVars?.autoplay ?? 0) === 1;
      if (shouldAutoplay) {
        this.loadVideoById(opts.videoId);
      } else {
        this.cueVideoById(opts.videoId);
      }
    }

    setTimeout(() => {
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

  private bindEvents() {
    this.audio.addEventListener('loadedmetadata', () => {
      if (this.pendingSeek !== null) {
        const target = this.pendingSeek;
        this.pendingSeek = null;
        if (Number.isFinite(target)) {
          this.audio.currentTime = Math.max(0, target);
        }
      }
    });

    this.audio.addEventListener('waiting', () => {
      if (!this.destroyed && this.currentVideoId) {
        this.emitState(PLAYER_STATE.BUFFERING);
      }
    });

    this.audio.addEventListener('playing', () => {
      this.switchingSource = false;
      this.emitState(PLAYER_STATE.PLAYING);
    });

    this.audio.addEventListener('pause', () => {
      if (this.destroyed || this.switchingSource || this.audio.ended) return;
      this.emitState(PLAYER_STATE.PAUSED);
    });

    this.audio.addEventListener('ended', () => {
      this.emitState(PLAYER_STATE.ENDED);
    });

    this.audio.addEventListener('error', () => {
      if (this.destroyed || !this.currentVideoId || !this.audio.getAttribute('src')) {
        return;
      }
      this.switchingSource = false;
      this.events.onError?.();
    });
  }

  private streamUrl(videoId: string): string {
    return `/api/music/stream?videoId=${encodeURIComponent(videoId)}`;
  }

  loadVideoById(videoId: string) {
    if (this.destroyed || !videoId) return;
    if (this.currentVideoId === videoId && this.audio.getAttribute('src')) {
      this.audio.currentTime = 0;
      this.playVideo();
      return;
    }

    this.switchingSource = true;
    this.currentVideoId = videoId;
    this.pendingSeek = null;
    this.emitState(PLAYER_STATE.BUFFERING);

    this.audio.src = this.streamUrl(videoId);
    this.audio.load();
    this.playVideo();
  }

  cueVideoById(videoId: string) {
    if (this.destroyed || !videoId) return;
    this.switchingSource = true;
    this.currentVideoId = videoId;
    this.pendingSeek = null;
    this.audio.pause();
    this.audio.src = this.streamUrl(videoId);
    this.emitState(PLAYER_STATE.CUED);
  }

  playVideo() {
    if (this.destroyed) return;
    const playPromise = this.audio.play();
    if (playPromise && typeof playPromise.catch === 'function') {
      playPromise.catch(() => {
        // Browser memblokir autoplay sebelum interaksi pertama pengguna
        this.switchingSource = false;
        this.emitState(PLAYER_STATE.PAUSED);
      });
    }
  }

  pauseVideo() {
    if (this.destroyed) return;
    this.switchingSource = false;
    this.audio.pause();
  }

  seekTo(seconds: number, _allowSeekAhead?: boolean) {
    if (this.destroyed || !Number.isFinite(seconds)) return;
    const safeSec = Math.max(0, seconds);
    if (this.audio.readyState < 1) {
      this.pendingSeek = safeSec;
      return;
    }
    this.audio.currentTime = safeSec;
  }

  setVolume(volume: number) {
    if (this.destroyed || !Number.isFinite(volume)) return;
    this.audio.volume = Math.max(0, Math.min(1, volume / 100));
  }

  mute() {
    if (this.destroyed) return;
    this.audio.muted = true;
  }

  unMute() {
    if (this.destroyed) return;
    this.audio.muted = false;
  }

  setPlaybackRate(rate: number) {
    if (this.destroyed || !Number.isFinite(rate) || rate <= 0) return;
    this.audio.playbackRate = rate;
  }

  getCurrentTime(): number {
    return Number.isFinite(this.audio.currentTime) ? this.audio.currentTime : 0;
  }

  getDuration(): number {
    return Number.isFinite(this.audio.duration) ? this.audio.duration : 0;
  }

  getPlayerState(): number {
    return this.state;
  }

  getIframe(): HTMLIFrameElement | null {
    return null;
  }

  destroy() {
    this.destroyed = true;
    this.currentVideoId = '';
    this.audio.pause();
    this.audio.removeAttribute('src');
    this.audio.load();
    this.audio.remove();
  }
}

export function installHtml5AudioYTShim() {
  if (typeof window === 'undefined') return;
  const win = window as unknown as Record<string, unknown>;
  win.YT = {
    Player: Html5AudioPlayer,
    PlayerState: PLAYER_STATE,
  };
}
