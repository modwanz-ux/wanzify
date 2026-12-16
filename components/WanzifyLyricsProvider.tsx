"use client";

import React, { useEffect, useRef, useState } from "react";
import {
  formatLrcTime,
  unifiedLyricsHub,
  type UnifiedLyricsState,
} from "../lib/lyrics/unifiedLyricsEngine";

interface SearchResultItem {
  id: string;
  trackName: string;
  artistName: string;
  duration: number;
  syncedLyrics: string;
  plainLyrics: string;
  isSynced: boolean;
  source: string;
}

function fmtSec(sec: number): string {
  if (!sec || sec <= 0) return "--:--";
  const m = Math.floor(sec / 60);
  const s = Math.floor(sec % 60);
  return `${m}:${String(s).padStart(2, "0")}`;
}

class LyricsSafeBoundary extends React.Component<
  { children: React.ReactNode },
  { hasError: boolean }
> {
  constructor(props: { children: React.ReactNode }) {
    super(props);
    this.state = { hasError: false };
  }
  static getDerivedStateFromError() {
    return { hasError: true };
  }
  componentDidCatch() {
    // Isolasi error agar tidak menjatuhkan pemutar utama
  }
  render() {
    return this.state.hasError ? null : this.props.children;
  }
}

function WanzifyLyricsProviderInner() {
  const [state, setState] = useState<UnifiedLyricsState>(unifiedLyricsHub.getState());
  const [drawerOpen, setDrawerOpen] = useState(false);
  const [tab, setTab] = useState<"live" | "search" | "edit">("live");

  const [searchQuery, setSearchQuery] = useState("");
  const [searching, setSearching] = useState(false);
  const [searchResults, setSearchResults] = useState<SearchResultItem[]>([]);

  const [editorText, setEditorText] = useState("");
  const activeLineRef = useRef<HTMLButtonElement | null>(null);

  useEffect(() => {
    unifiedLyricsHub.start();
    return unifiedLyricsHub.subscribe((next) => {
      setState(next);
    });
  }, []);

  // Smooth auto-scroll baris aktif ke tengah viewport di tampilan lirik premium
  useEffect(() => {
    if (!drawerOpen || tab !== "live") return;
    if (activeLineRef.current) {
      activeLineRef.current.scrollIntoView({
        behavior: "smooth",
        block: "center",
      });
    }
  }, [state.activeIndex, drawerOpen, tab]);

  // Sinkronkan input pencarian & editor saat modal dibuka atau lagu berganti
  useEffect(() => {
    if (!drawerOpen) return;
    setSearchQuery(`${state.title} ${state.artist !== "WANZIFY" ? state.artist : ""}`.trim());
    const manualRaw = unifiedLyricsHub.getManualLyricsRaw((state.trackId || state.trackKey));
    if (manualRaw) {
      setEditorText(manualRaw);
    } else if (state.lines.length > 0) {
      setEditorText(
        state.lines
          .map((item) => (state.isSynced ? `${formatLrcTime(item.t)} ${item.l}` : item.l))
          .join("\n")
      );
    } else {
      setEditorText("");
    }
  }, [drawerOpen, (state.trackId || state.trackKey)]);

  const runManualSearch = async (e?: React.FormEvent) => {
    if (e) e.preventDefault();
    const q = searchQuery.trim();
    if (!q) return;
    setSearching(true);
    try {
      const dur = state.audioDurationSec > 0 ? `&duration=${state.audioDurationSec}` : "";
      const res = await fetch(
        `/api/music/lyrics/universal?mode=search&q=${encodeURIComponent(q)}${dur}`
      );
      const data = res.ok ? await res.json() : null;
      setSearchResults(Array.isArray(data?.candidates) ? data.candidates : []);
    } catch {
      setSearchResults([]);
    } finally {
      setSearching(false);
    }
  };

  const applySearchCandidate = (item: SearchResultItem) => {
    const raw = item.syncedLyrics || item.plainLyrics;
    if (!raw) return;
    unifiedLyricsHub.saveManualLyrics(raw, item.source || "lrclib", item.duration || 0);
    setTab("live");
  };

  const saveEditorLyrics = () => {
    if (!editorText.trim()) return;
    unifiedLyricsHub.saveManualLyrics(editorText, "manual", state.audioDurationSec);
    setTab("live");
  };

  const insertCurrentTimestamp = () => {
    const stamp = formatLrcTime(unifiedLyricsHub.getCurrentAudioTimeMs());
    setEditorText((prev) => (prev.endsWith("\n") || prev.length === 0 ? `${prev}${stamp} ` : `${prev}\n${stamp} `));
  };

  const seekToLine = (timeMs: number) => {
    const audio = unifiedLyricsHub.getActiveAudio();
    if (!audio) return;
    const targetSec = Math.max(0, (timeMs - state.offsetMs) / 1000);
    audio.currentTime = targetSec;
  };

  if (!state.title || state.title === "WANZIFY") return null;

  return (
    <>
      {/* Tombol Akses Cepat Lirik Universal & Sync (minimalis, tidak menutupi kontrol utama) */}
      {!drawerOpen && (
        <button
          type="button"
          onClick={() => setDrawerOpen(true)}
          aria-label="Buka Lirik & Sinkronisasi WANZIFY"
          className="fixed right-0 top-[44%] z-[60] flex items-center gap-1.5 rounded-l-full border border-r-0 border-white/15 bg-zinc-950/80 py-1.5 pr-2.5 pl-3 text-[11px] font-medium text-white shadow-lg backdrop-blur-md transition active:scale-95"
        >
          <span className="inline-block h-2 w-2 rounded-full bg-fuchsia-400" />
          <span>Lirik</span>
        </button>
      )}

      {/* Sheet Lirik Premium + Pencarian Manual + Editor Lirik + Kontrol Sync Real-Time */}
      {drawerOpen && (
        <div className="fixed inset-0 z-[9990] flex flex-col bg-zinc-950/96 text-white backdrop-blur-xl">
          {/* Header */}
          <div className="flex items-center justify-between border-b border-white/10 px-4 pt-4 pb-3">
            <div className="min-w-0 pr-3">
              <div className="truncate text-sm font-semibold text-white">{state.title}</div>
              <div className="truncate text-xs text-zinc-400">
                {state.artist}
                {state.status === "ready" && (
                  <span>
                    {" · "}
                    {state.isManual ? "Manual" : state.source.toUpperCase()}
                    {state.tempoScale !== 1 ? ` · Tempo ${state.tempoScale}x` : ""}
                    {!state.isSynced ? " · Auto-Scroll" : ""}
                  </span>
                )}
              </div>
            </div>
            <button
              type="button"
              onClick={() => setDrawerOpen(false)}
              className="rounded-full border border-white/15 bg-white/10 px-3 py-1.5 text-xs font-medium text-white active:scale-95"
            >
              Tutup
            </button>
          </div>

          {/* Tab Navigasi + Bar Sinkronisasi Cepat */}
          <div className="flex flex-wrap items-center justify-between gap-2 border-b border-white/10 px-4 py-2.5">
            <div className="flex rounded-full bg-white/10 p-0.5 text-xs">
              {(["live", "search", "edit"] as const).map((t) => (
                <button
                  key={t}
                  type="button"
                  onClick={() => {
                    setTab(t);
                    if (t === "search" && searchResults.length === 0) {
                      void runManualSearch();
                    }
                  }}
                  className={`rounded-full px-3 py-1 font-medium transition ${
                    tab === t ? "bg-white text-black" : "text-zinc-300"
                  }`}
                >
                  {t === "live" ? "Lirik" : t === "search" ? "Cari Manual" : "Edit / Tambah"}
                </button>
              ))}
            </div>

            {tab === "live" && state.status === "ready" && (
              <div className="flex items-center gap-1 rounded-full border border-white/10 bg-white/5 px-2 py-1 text-[11px]">
                <span className="px-1 text-zinc-400">Sync</span>
                <button
                  type="button"
                  onClick={() => unifiedLyricsHub.setOffsetMs(state.offsetMs - 500)}
                  className="rounded-full bg-white/10 px-2 py-0.5 font-semibold active:scale-95"
                >
                  -0.5s
                </button>
                <button
                  type="button"
                  onClick={() => unifiedLyricsHub.setOffsetMs(0)}
                  className="min-w-[44px] text-center font-mono text-white"
                  title="Ketuk untuk reset ke 0s"
                >
                  {(state.offsetMs / 1000).toFixed(1)}s
                </button>
                <button
                  type="button"
                  onClick={() => unifiedLyricsHub.setOffsetMs(state.offsetMs + 500)}
                  className="rounded-full bg-white/10 px-2 py-0.5 font-semibold active:scale-95"
                >
                  +0.5s
                </button>
              </div>
            )}
          </div>

          {/* Konten Utama */}
          <div className="flex-1 overflow-y-auto px-5 py-6">
            {tab === "live" && (
              <>
                {state.status === "loading" && (
                  <div className="flex h-full flex-col items-center justify-center gap-3 text-center">
                    <div className="h-7 w-7 animate-spin rounded-full border-2 border-white/20 border-t-fuchsia-400" />
                    <p className="text-sm text-zinc-400">Mencari & menyinkronkan lirik...</p>
                  </div>
                )}

                {state.status === "unavailable" && (
                  <div className="flex h-full flex-col items-center justify-center gap-4 text-center">
                    <div className="rounded-2xl border border-white/10 bg-white/5 px-6 py-5">
                      <p className="text-base font-semibold text-white">Lyrics belum tersedia</p>
                      <p className="mt-1 text-xs text-zinc-400">
                        Lirik otomatis belum ditemukan untuk versi lagu ini. Kamu bisa mencari judul aslinya atau menambahkan lirik sendiri.
                      </p>
                      <div className="mt-4 flex justify-center gap-2">
                        <button
                          type="button"
                          onClick={() => {
                            setTab("search");
                            void runManualSearch();
                          }}
                          className="rounded-full bg-gradient-to-r from-violet-600 to-pink-500 px-4 py-2 text-xs font-semibold text-white"
                        >
                          Cari Lirik Manual
                        </button>
                        <button
                          type="button"
                          onClick={() => setTab("edit")}
                          className="rounded-full border border-white/15 bg-white/10 px-4 py-2 text-xs font-semibold text-white"
                        >
                          Tambah Lirik
                        </button>
                      </div>
                    </div>
                  </div>
                )}

                {state.status === "ready" && (
                  <div className="mx-auto flex max-w-xl flex-col gap-4 pb-28 pt-10">
                    {state.lines.map((line, idx) => {
                      const isActive = idx === state.activeIndex;
                      const isPast = state.activeIndex >= 0 && idx < state.activeIndex;
                      const dist = Math.abs(idx - state.activeIndex);
                      const opacityClass = isActive
                        ? "opacity-100 scale-[1.03] text-white"
                        : dist === 1
                          ? "opacity-60 text-zinc-200"
                          : isPast
                            ? "opacity-35 text-zinc-400"
                            : "opacity-45 text-zinc-300";

                      return (
                        <button
                          key={`${line.t}-${idx}`}
                          ref={isActive ? activeLineRef : null}
                          type="button"
                          onClick={() => seekToLine(line.t)}
                          data-active-lyric={isActive ? "true" : undefined}
                          className={`text-left text-[20px] leading-snug font-bold tracking-tight transition-all duration-300 ease-out sm:text-[22px] ${opacityClass}`}
                        >
                          {line.l}
                        </button>
                      );
                    })}
                  </div>
                )}
              </>
            )}

            {tab === "search" && (
              <div className="mx-auto max-w-xl">
                <form onSubmit={runManualSearch} className="flex gap-2">
                  <input
                    type="text"
                    value={searchQuery}
                    onChange={(e) => setSearchQuery(e.target.value)}
                    placeholder="Ketik judul asli lagu (contoh: Sahabat Jadi Cinta Zigaz)"
                    className="flex-1 rounded-xl border border-white/15 bg-white/5 px-3.5 py-2.5 text-xs text-white placeholder-zinc-500 outline-none focus:border-fuchsia-500"
                  />
                  <button
                    type="submit"
                    disabled={searching}
                    className="rounded-xl bg-gradient-to-r from-violet-600 to-pink-500 px-4 py-2.5 text-xs font-semibold text-white disabled:opacity-50"
                  >
                    {searching ? "..." : "Cari"}
                  </button>
                </form>

                <div className="mt-4 flex flex-col gap-2.5">
                  {!searching && searchResults.length === 0 && (
                    <p className="py-8 text-center text-xs text-zinc-400">
                      Coba ketik judul lagu tanpa kata &quot;DJ&quot;, &quot;Remix&quot;, atau &quot;Sped Up&quot;.
                    </p>
                  )}
                  {searchResults.map((item) => (
                    <div
                      key={item.id}
                      className="flex items-center justify-between gap-3 rounded-2xl border border-white/10 bg-white/5 p-3.5"
                    >
                      <div className="min-w-0">
                        <div className="truncate text-xs font-semibold text-white">
                          {item.trackName}
                        </div>
                        <div className="truncate text-[11px] text-zinc-400">
                          {item.artistName} · {fmtSec(item.duration)} ·{" "}
                          <span className={item.isSynced ? "text-emerald-400" : "text-amber-300"}>
                            {item.isSynced ? "Synced LRC" : "Plain"}
                          </span>
                        </div>
                      </div>
                      <button
                        type="button"
                        onClick={() => applySearchCandidate(item)}
                        className="shrink-0 rounded-full bg-white px-3.5 py-1.5 text-[11px] font-semibold text-black active:scale-95"
                      >
                        Pakai
                      </button>
                    </div>
                  ))}
                </div>
              </div>
            )}

            {tab === "edit" && (
              <div className="mx-auto flex max-w-xl flex-col gap-3">
                <div className="flex items-center justify-between gap-2">
                  <span className="text-xs text-zinc-400">
                    Mendukung format LRC <code>[mm:ss.xx]</code> atau teks lirik biasa
                  </span>
                  <button
                    type="button"
                    onClick={insertCurrentTimestamp}
                    className="rounded-full border border-fuchsia-500/40 bg-fuchsia-500/15 px-3 py-1 text-[11px] font-medium text-fuchsia-200 active:scale-95"
                  >
                    + Sisipkan Waktu
                  </button>
                </div>

                <textarea
                  value={editorText}
                  onChange={(e) => setEditorText(e.target.value)}
                  rows={12}
                  placeholder="[00:12.50] Baris pertama lirik lagu..."
                  className="w-full rounded-2xl border border-white/15 bg-white/5 p-3.5 font-mono text-xs leading-relaxed text-white placeholder-zinc-500 outline-none focus:border-fuchsia-500"
                />

                <div className="flex items-center justify-between gap-2">
                  {state.isManual ? (
                    <button
                      type="button"
                      onClick={() => {
                        unifiedLyricsHub.clearManualLyrics();
                        setTab("live");
                      }}
                      className="rounded-full border border-red-500/30 bg-red-500/10 px-4 py-2 text-xs font-medium text-red-300"
                    >
                      Hapus Lirik Manual
                    </button>
                  ) : (
                    <span />
                  )}
                  <button
                    type="button"
                    onClick={saveEditorLyrics}
                    className="rounded-full bg-gradient-to-r from-violet-600 to-pink-500 px-5 py-2 text-xs font-semibold text-white active:scale-95"
                  >
                    Simpan & Sinkronkan
                  </button>
                </div>
              </div>
            )}
          </div>
        </div>
      )}
    </>
  );
}


export default function WanzifyLyricsProvider() {
  return (
    <LyricsSafeBoundary>
      <WanzifyLyricsProviderInner />
    </LyricsSafeBoundary>
  );
}
