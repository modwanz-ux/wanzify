package wanzify.vercel.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var rootContainer: FrameLayout
    private lateinit var webView: BackgroundWebView
    private var cutoutVarsJs: String = ""
    private var hideWebIslandNow: Boolean = false
    private var lastAutoCutoutTopDp: Int = 10

    private val visibilityAndMediaBridgeJs = """
        (function() {
            try {
                Object.defineProperty(document, 'hidden', { get: function() { return false; }, configurable: true });
                Object.defineProperty(document, 'visibilityState', { get: function() { return 'visible'; }, configurable: true });
                var block = function(e) { e.stopImmediatePropagation(); };
                window.addEventListener('visibilitychange', block, true);
                document.addEventListener('visibilitychange', block, true);
                window.addEventListener('pagehide', block, true);
                window.addEventListener('freeze', block, true);
            } catch (e) {}

            try {
                if (window.__wanzifyBridgeInstalled) return;
                window.__wanzifyBridgeInstalled = true;
                window.__wanzifyMediaHandlers = {};
                window.__wanzifyLastState = 'none';

                // === WANZIFY GLOBAL DYNAMIC LYRICS AUTO-FETCHER & ADAPTIVE SYNC ENGINE ===
                (function installWanzifyDynamicLyricsEngine() {
                    if (window.__wanzifyDynamicLyricsInstalled) return;
                    window.__wanzifyDynamicLyricsInstalled = true;

                    var CACHE_KEY = 'wanzify_dynamic_lyrics_cache_v2';
                    var activeFetchKey = '';
                    var currentLyricsState = { key: '', lines: [], status: 'idle', score: 9999 };
                    var pendingDurTimer = null;

                    function normKey(title, artist) {
                        var t = String(title || '').trim().toLowerCase().replace(/\s+/g, ' ');
                        var a = String(artist || '').trim().toLowerCase().replace(/\s+/g, ' ');
                        return t + '|' + a;
                    }

                    function cleanTitle(raw) {
                        return String(raw || '')
                            .replace(/\s*[\(\[](?:official\s*(?:music\s*)?(?:video|audio|lyric\s*video|visualizer)|lyrics?|audio|mv|hd|4k|hq|video\s*klip)[\)\]]/gi, '')
                            .replace(/\s*\|.*$/g, '')
                            .replace(/\s+/g, ' ')
                            .trim();
                    }

                    function cleanArtist(raw) {
                        return String(raw || '')
                            .replace(/\s*-\s*topic$/i, '')
                            .replace(/\s+(?:vevo|official)$/i, '')
                            .replace(/\s+/g, ' ')
                            .trim();
                    }

                    function getActiveAudio() {
                        var audios = document.querySelectorAll('audio');
                        for (var i = 0; i < audios.length; i++) {
                            if (!audios[i].paused && audios[i].readyState >= 1) return audios[i];
                        }
                        for (var j = 0; j < audios.length; j++) {
                            if (audios[j].currentSrc && Number.isFinite(audios[j].duration) && audios[j].duration > 0) return audios[j];
                        }
                        return audios.length > 0 ? audios[0] : null;
                    }

                    function readCache() {
                        try {
                            var raw = localStorage.getItem(CACHE_KEY);
                            return raw ? JSON.parse(raw) : {};
                        } catch (e) {
                            return {};
                        }
                    }

                    function writeCache(cacheId, lines) {
                        try {
                            var db = readCache();
                            var keys = Object.keys(db);
                            if (keys.length >= 60 && !db[cacheId]) {
                                delete db[keys[0]];
                            }
                            db[cacheId] = { lines: lines, ts: Date.now() };
                            localStorage.setItem(CACHE_KEY, JSON.stringify(db));
                        } catch (e) {}
                    }

                    function parseLrcText(lrc) {
                        if (!lrc || typeof lrc !== 'string') return [];
                        var out = [];
                        var rows = lrc.split(/\r?\n/);
                        var tagRegex = /\[(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?\]/g;
                        for (var i = 0; i < rows.length; i++) {
                            var row = rows[i];
                            var times = [];
                            var m;
                            tagRegex.lastIndex = 0;
                            while ((m = tagRegex.exec(row)) !== null) {
                                var min = parseInt(m[1], 10) || 0;
                                var sec = parseInt(m[2], 10) || 0;
                                var fracStr = m[3] || '0';
                                var ms = fracStr.length === 1
                                    ? parseInt(fracStr, 10) * 100
                                    : fracStr.length === 2
                                        ? parseInt(fracStr, 10) * 10
                                        : parseInt(fracStr.slice(0, 3), 10);
                                times.push(min * 60000 + sec * 1000 + ms);
                            }
                            var text = row.replace(tagRegex, '').trim();
                            if (times.length > 0 && text.length > 0) {
                                for (var j = 0; j < times.length; j++) {
                                    out.push({ t: times[j], l: text });
                                }
                            }
                        }
                        out.sort(function(a, b) { return a.t - b.t; });
                        return out;
                    }

                    function normalizeApiPayload(data) {
                        if (!data) return [];
                        if (Array.isArray(data)) {
                            return normalizeApiPayload({ lines: data });
                        }
                        var rawLines = data.lines || data.syncedLines || (data.lyrics && data.lyrics.lines);
                        if (Array.isArray(rawLines) && rawLines.length > 0) {
                            var lastRaw = Number(
                                rawLines[rawLines.length - 1].timeMs ??
                                rawLines[rawLines.length - 1].startTimeMs ??
                                rawLines[rawLines.length - 1].time ??
                                rawLines[rawLines.length - 1].startTime ?? 0
                            );
                            var alreadyMs = lastRaw > 1200;
                            var parsed = [];
                            for (var i = 0; i < rawLines.length; i++) {
                                var item = rawLines[i];
                                if (!item) continue;
                                var r = Number(item.timeMs ?? item.startTimeMs ?? item.time ?? item.startTime ?? -1);
                                var txt = String(item.text ?? item.words ?? item.content ?? item.l ?? '').trim();
                                if (r >= 0 && txt.length > 0) {
                                    parsed.push({ t: Math.round(alreadyMs ? r : r * 1000), l: txt });
                                }
                            }
                            parsed.sort(function(a, b) { return a.t - b.t; });
                            if (parsed.length > 0) return parsed;
                        }
                        var lrcStr = data.syncedLyrics || data.lrc || (typeof data.lyrics === 'string' ? data.lyrics : '');
                        if (lrcStr && lrcStr.indexOf('[') !== -1) {
                            return parseLrcText(lrcStr);
                        }
                        return [];
                    }

                    function pickBestLrclibSearch(list, targetDurSec) {
                        if (!Array.isArray(list) || list.length === 0) return null;
                        var best = null;
                        var bestDelta = 99999;
                        for (var i = 0; i < list.length; i++) {
                            var item = list[i];
                            if (!item || !item.syncedLyrics) continue;
                            var lines = parseLrcText(item.syncedLyrics);
                            if (lines.length < 3) continue;
                            var candDur = Number(item.duration) || 0;
                            var delta = (targetDurSec > 0 && candDur > 0) ? Math.abs(candDur - targetDurSec) : 12;
                            if (delta < bestDelta) {
                                bestDelta = delta;
                                best = { lines: lines, delta: delta };
                            }
                        }
                        return best;
                    }

                    function pushLyricsToNative(key, lines, status, score) {
                        currentLyricsState = {
                            key: key,
                            lines: lines || [],
                            status: status,
                            score: typeof score === 'number' ? score : 9999
                        };
                        if (window.WanzifyNative && window.WanzifyNative.setSyncedLyrics) {
                            try {
                                window.WanzifyNative.setSyncedLyrics(
                                    key,
                                    JSON.stringify(lines || []),
                                    status
                                );
                            } catch (e) {}
                        }
                    }

                    function runFetchWithDuration(title, artist, key, durSec) {
                        if (window.__wanzifyLyricsHub) return; // delegated to hub
                        var durBucket = durSec > 0 ? Math.round(durSec / 5) : 0;
                        var cacheId = key + '|' + durBucket;

                        var db = readCache();
                        if (db[cacheId] && Array.isArray(db[cacheId].lines) && db[cacheId].lines.length > 0) {
                            pushLyricsToNative(key, db[cacheId].lines, 'ready', 0);
                            return;
                        }

                        activeFetchKey = key;
                        if (currentLyricsState.key !== key) {
                            pushLyricsToNative(key, [], 'loading', 9999);
                        }

                        var cTitle = cleanTitle(title) || title;
                        var cArtist = cleanArtist(artist && artist !== 'WANZIFY' ? artist : '');
                        var qTitle = encodeURIComponent(cTitle);
                        var qArtist = encodeURIComponent(cArtist);

                        var internalUrl = '/api/music/lyrics?title=' + qTitle + '&artist=' + qArtist + (durSec > 0 ? '&duration=' + durSec : '');
                        var lrclibGetUrl = 'https://lrclib.net/api/get?track_name=' + qTitle + '&artist_name=' + qArtist + (durSec > 0 ? '&duration=' + durSec : '');
                        var lrclibSearchUrl = 'https://lrclib.net/api/search?q=' + encodeURIComponent((cTitle + ' ' + cArtist).trim());

                        var bestScore = 99999;
                        var hasAny = false;
                        var finished = 0;

                        function acceptCandidate(lines, deltaScore) {
                            finished++;
                            if (activeFetchKey !== key) return;
                            if (lines && lines.length >= 2) {
                                // Tolak LRC jika timestamp terakhir jauh melampaui durasi lagu
                                var lastSec = lines[lines.length - 1].t / 1000;
                                var plausible = (durSec <= 0) || (lastSec <= durSec + 18);
                                var score = plausible ? deltaScore : deltaScore + 40;
                                if (!hasAny || score < bestScore) {
                                    hasAny = true;
                                    bestScore = score;
                                    writeCache(cacheId, lines);
                                    pushLyricsToNative(key, lines, 'ready', score);
                                }
                            }
                            if (!hasAny && finished >= 3 && activeFetchKey === key) {
                                pushLyricsToNative(key, [], 'unavailable', 9999);
                            }
                        }

                        // 1. LRCLIB exact get (paling akurat jika cocok durasi)
                        fetch(lrclibGetUrl)
                            .then(function(r) { return r.ok ? r.json() : null; })
                            .then(function(d) {
                                var lines = normalizeApiPayload(d);
                                var dDur = d && Number(d.duration) ? Math.abs(Number(d.duration) - durSec) : 2;
                                acceptCandidate(lines, durSec > 0 ? dDur : 2);
                            })
                            .catch(function() { acceptCandidate([], 9999); });

                        // 2. LRCLIB search (pilih versi paling dekat durasinya untuk lagu cepat/lambat/MV)
                        fetch(lrclibSearchUrl)
                            .then(function(r) { return r.ok ? r.json() : null; })
                            .then(function(list) {
                                var best = pickBestLrclibSearch(list, durSec);
                                if (best) {
                                    acceptCandidate(best.lines, best.delta + 0.5);
                                } else {
                                    acceptCandidate([], 9999);
                                }
                            })
                            .catch(function() { acceptCandidate([], 9999); });

                        // 3. API internal WANZIFY
                        fetch(internalUrl)
                            .then(function(r) { return r.ok ? r.json() : null; })
                            .then(function(d) {
                                var lines = normalizeApiPayload(d);
                                var dDur = (d && Number(d.duration) && durSec > 0) ? Math.abs(Number(d.duration) - durSec) : 6;
                                acceptCandidate(lines, dDur + 1.5);
                            })
                            .catch(function() { acceptCandidate([], 9999); });
                    }

                    window.__wanzifyTriggerLyricsFetch = fetchLyricsForTrack;
                    function fetchLyricsForTrack(title, artist) {
                        if (!title || title === 'WANZIFY') return;
                        if (window.__wanzifyLyricsHub && typeof window.__wanzifyLyricsHub.loadTrack === 'function') {
                            window.__wanzifyLyricsHub.loadTrack(title, artist, false);
                            return;
                        }
                        var key = normKey(title, artist);
                        if (currentLyricsState.key === key && currentLyricsState.status === 'ready' && currentLyricsState.score <= 3) {
                            return;
                        }
                        if (pendingDurTimer) {
                            clearTimeout(pendingDurTimer);
                            pendingDurTimer = null;
                        }

                        var audio = getActiveAudio();
                        var durSec = (audio && Number.isFinite(audio.duration) && audio.duration > 10)
                            ? Math.round(audio.duration)
                            : 0;

                        if (durSec > 0) {
                            runFetchWithDuration(title, artist, key, durSec);
                        } else {
                            // Tunggu singkat max 600ms agar durasi audio asli terbaca terlebih dulu
                            pushLyricsToNative(key, [], 'loading', 9999);
                            activeFetchKey = key;
                            pendingDurTimer = setTimeout(function() {
                                pendingDurTimer = null;
                                if (activeFetchKey !== key) return;
                                var a2 = getActiveAudio();
                                var d2 = (a2 && Number.isFinite(a2.duration) && a2.duration > 10) ? Math.round(a2.duration) : 0;
                                runFetchWithDuration(title, artist, key, d2);
                            }, 600);
                        }
                    }

                    if (window.fetch && !window.__wanzifyFetchHooked) {
                        window.__wanzifyFetchHooked = true;
                        var origFetch = window.fetch.bind(window);
                        window.fetch = function(input, init) {
                            var urlStr = typeof input === 'string' ? input : (input && input.url ? input.url : '');
                            var p = origFetch(input, init);
                            if (!window.__wanzifyLyricsHub && urlStr.indexOf('/api/music/lyrics') !== -1) {
                                p.then(function(res) {
                                    try {
                                        var clone = res.clone();
                                        clone.json().then(function(json) {
                                            var lines = normalizeApiPayload(json);
                                            var ms = navigator.mediaSession;
                                            var t = (ms && ms.metadata && ms.metadata.title) ? ms.metadata.title : '';
                                            var a = (ms && ms.metadata && ms.metadata.artist) ? ms.metadata.artist : '';
                                            if (t && lines.length > 0 && currentLyricsState.status !== 'ready') {
                                                var k = normKey(t, a);
                                                pushLyricsToNative(k, lines, 'ready', 8);
                                            }
                                        }).catch(function() {});
                                    } catch (e) {}
                                }).catch(function() {});
                            }
                            return p;
                        };
                    }

                    var boundAudio = null;
                    var lastPosSentAt = 0;
                    function bindAudioSync() {
                        var audio = getActiveAudio();
                        if (!audio || audio === boundAudio) return;
                        boundAudio = audio;

                        var syncPos = function(force) {
                            if (window.__wanzifyLyricsHub) return;
                            if (!window.WanzifyNative || !window.WanzifyNative.updatePosition) return;
                            var now = Date.now();
                            if (!force && (now - lastPosSentAt) < 180) return;
                            lastPosSentAt = now;
                            var cur = Number(audio.currentTime) || 0;
                            var dur = Number.isFinite(audio.duration) ? audio.duration : 0;
                            var rate = Number(audio.playbackRate) || 1;
                            window.WanzifyNative.updatePosition(cur * 1000, dur * 1000, rate);
                            if (!audio.paused && audio.readyState >= 3 && window.WanzifyNative.setBuffering) {
                                window.WanzifyNative.setBuffering(false);
                            }
                            if (window.WanzifyNative.setPlaybackRate) {
                                window.WanzifyNative.setPlaybackRate(rate);
                            }
                        };

                        audio.addEventListener('play', function() {
                            syncPos(true);
                            if (window.WanzifyNative && window.WanzifyNative.updatePlaybackState) {
                                window.WanzifyNative.updatePlaybackState('playing');
                            }
                        });
                        audio.addEventListener('pause', function() {
                            syncPos(true);
                            if (window.WanzifyNative && window.WanzifyNative.updatePlaybackState) {
                                window.WanzifyNative.updatePlaybackState('paused');
                            }
                        });
                        audio.addEventListener('seeked', function() { syncPos(true); });
                        audio.addEventListener('timeupdate', function() { syncPos(false); });
                        audio.addEventListener('ratechange', function() { syncPos(true); });
                        audio.addEventListener('loadedmetadata', function() {
                            syncPos(true);
                            var ms = navigator.mediaSession;
                            if (ms && ms.metadata && ms.metadata.title && pendingDurTimer) {
                                clearTimeout(pendingDurTimer);
                                pendingDurTimer = null;
                                var t = ms.metadata.title;
                                var a = ms.metadata.artist || 'WANZIFY';
                                var d = Number.isFinite(audio.duration) && audio.duration > 10 ? Math.round(audio.duration) : 0;
                                runFetchWithDuration(t, a, normKey(t, a), d);
                            }
                        });
                        audio.addEventListener('durationchange', function() { syncPos(true); });
                        audio.addEventListener('playing', function() {
                            syncPos(true);
                            if (window.WanzifyNative && window.WanzifyNative.setBuffering) {
                                window.WanzifyNative.setBuffering(false);
                            }
                        });
                        audio.addEventListener('waiting', function() {
                            syncPos(true);
                            if (audio.readyState < 3 && window.WanzifyNative && window.WanzifyNative.setBuffering) {
                                window.WanzifyNative.setBuffering(true);
                            }
                        });
                        // stalled diabaikan agar clock audio tidak membeku saat prefetch
                    }

                    var lastMetaKey = '';
                    var lastSyncOffsetStr = '';
                    setInterval(function() {
                        bindAudioSync();
                        var ms = navigator.mediaSession;
                        if (ms && ms.metadata && ms.metadata.title) {
                            var t = ms.metadata.title;
                            var a = ms.metadata.artist || 'WANZIFY';
                            var mk = normKey(t, a);
                            if (mk !== lastMetaKey) {
                                lastMetaKey = mk;
                                fetchLyricsForTrack(t, a);
                            }
                        }

                        if (!window.__wanzifyLyricsHub && boundAudio && !boundAudio.paused && window.WanzifyNative && window.WanzifyNative.updatePosition) {
                            var cur = Number(boundAudio.currentTime) || 0;
                            var dur = Number.isFinite(boundAudio.duration) ? boundAudio.duration : 0;
                            window.WanzifyNative.updatePosition(cur * 1000, dur * 1000, boundAudio.playbackRate || 1);
                        }

                        try {
                            var buttons = document.querySelectorAll('button');
                            for (var i = 0; i < buttons.length; i++) {
                                var bTxt = (buttons[i].textContent || '').trim();
                                if (/^[+-]?\d+(?:\.\d+)?(?:ms|s)$/.test(bTxt) && buttons[i].parentElement && (buttons[i].parentElement.textContent || '').indexOf('Sync') !== -1) {
                                    if (bTxt !== lastSyncOffsetStr) {
                                        lastSyncOffsetStr = bTxt;
                                        var num = parseFloat(bTxt);
                                        var offMs = bTxt.indexOf('ms') !== -1 ? num : num * 1000;
                                        if (Number.isFinite(offMs) && Math.abs(offMs) <= 15000 && window.WanzifyNative && window.WanzifyNative.updateLyricOffset) {
                                            window.WanzifyNative.updateLyricOffset(Math.round(offMs));
                                        }
                                    }
                                    break;
                                }
                            }
                        } catch (e) {}
                    }, 400);
                })();

                // Tahan ikon Pengaturan (pojok kanan atas) 0.5 detik untuk buka Pengaturan Dynamic Island
                var lpTimer = null;
                document.addEventListener('touchstart', function(e) {
                    var btn = e.target && e.target.closest ? e.target.closest('button') : null;
                    if (!btn) return;
                    var rect = btn.getBoundingClientRect();
                    if (rect.top < 190 && rect.right > window.innerWidth - 95) {
                        lpTimer = setTimeout(function() {
                            if (window.WanzifyNative && window.WanzifyNative.openIslandSettings) {
                                window.WanzifyNative.openIslandSettings();
                            }
                        }, 550);
                    }
                }, { passive: true });
                document.addEventListener('touchend', function() {
                    if (lpTimer) { clearTimeout(lpTimer); lpTimer = null; }
                }, { passive: true });
                document.addEventListener('touchmove', function() {
                    if (lpTimer) { clearTimeout(lpTimer); lpTimer = null; }
                }, { passive: true });

                function sendMeta(meta) {
                    if (!meta || !window.WanzifyNative) return;
                    try {
                        var art = '';
                        if (meta.artwork && meta.artwork.length > 0) {
                            art = meta.artwork[meta.artwork.length - 1].src || meta.artwork[0].src || '';
                        }
                        if (window.__wanzifyEnsureLyricsForTrack) { window.__wanzifyEnsureLyricsForTrack(meta.title, meta.artist); }
                        var mTitle = String(meta.title || 'WANZIFY');
                        try {
                            var activeTrackId = (window.__wanzifyActiveTrack && window.__wanzifyActiveTrack.canonicalId) ? String(window.__wanzifyActiveTrack.canonicalId) : '';
                            if (!activeTrackId && art) {
                                var vidMatch = String(art).match(/\/vi\/([A-Za-z0-9_-]{11})\//);
                                if (vidMatch) activeTrackId = 'yt:' + vidMatch[1];
                            }
                            if (activeTrackId && window.WanzifyNative && window.WanzifyNative.setActiveTrackId) {
                                window.WanzifyNative.setActiveTrackId(activeTrackId);
                            }
                        } catch (e) {}
                        var mArtist = String(meta.artist || 'WANZIFY');
                        window.WanzifyNative.updateMetadata(
                            mTitle,
                            mArtist,
                            String(meta.album || 'WANZIFY'),
                            String(art)
                        );
                        if (window.__wanzifyTriggerLyricsFetch && mTitle !== 'WANZIFY') {
                            window.__wanzifyTriggerLyricsFetch(mTitle, mArtist);
                        }
                    } catch (e) {}
                }

                function sendState(state) {
                    window.__wanzifyLastState = state || 'none';
                    if (!window.WanzifyNative) return;
                    try {
                        if (window.__wanzifyOnPlaybackState) { window.__wanzifyOnPlaybackState(String(state || 'none')); }
                        window.WanzifyNative.updatePlaybackState(String(state || 'none'));
                    } catch (e) {}
                }

                function sendPos(pos) {
                    if (!pos || !window.WanzifyNative) return;
                    try {
                        var audios = document.querySelectorAll('audio');
                        for (var ai = 0; ai < audios.length; ai++) {
                            if (audios[ai].readyState >= 1 && Number.isFinite(audios[ai].duration) && audios[ai].duration > 0) {
                                return;
                            }
                        }
                        var dur = Number(pos.duration) || 0;
                        var cur = Number(pos.position) || 0;
                        var rate = Number(pos.playbackRate) || 1;
                        if (window.__wanzifyOnPositionState) { window.__wanzifyOnPositionState(cur, dur, rate); }
                        window.WanzifyNative.updatePosition(cur * 1000, dur * 1000, rate);
                    } catch (e) {}
                }

                if (typeof window.MediaMetadata === 'undefined') {
                    window.MediaMetadata = function(init) {
                        this.title = (init && init.title) || '';
                        this.artist = (init && init.artist) || '';
                        this.album = (init && init.album) || '';
                        this.artwork = (init && init.artwork) || [];
                    };
                }

                // 1. Hook HTMLMediaElement.prototype agar objek new Audio() di memori tetap terlacak
                (function() {
                    if (window.__wanzifyAudioHooked || typeof HTMLMediaElement === 'undefined') return;
                    window.__wanzifyAudioHooked = true;
                    window.__wanzifyActiveAudio = null;

                    function attachAudioTracker(el) {
                        if (!el || el.__wanzifyTracked) return;
                        el.__wanzifyTracked = true;
                        var onUpdate = function() {
                            window.__wanzifyActiveAudio = el;
                            var cur = Number(el.currentTime) || 0;
                            var dur = (el.duration && isFinite(el.duration) && el.duration > 0) ? Number(el.duration) : 0;
                            if (window.WanzifyNative && window.WanzifyNative.updatePosition) {
                                window.WanzifyNative.updatePosition(cur * 1000, dur * 1000, Number(el.playbackRate) || 1);
                            }
                            if (window.__wanzifySyncLyricsAtTime) {
                                window.__wanzifySyncLyricsAtTime(cur);
                            }
                        };
                        el.addEventListener('timeupdate', onUpdate);
                        el.addEventListener('loadedmetadata', onUpdate);
                        el.addEventListener('durationchange', onUpdate);
                        el.addEventListener('seeked', onUpdate);
                    }

                    var origPlay = HTMLMediaElement.prototype.play;
                    HTMLMediaElement.prototype.play = function() {
                        window.__wanzifyActiveAudio = this;
                        attachAudioTracker(this);
                        return origPlay.apply(this, arguments);
                    };

                    var origLoad = HTMLMediaElement.prototype.load;
                    HTMLMediaElement.prototype.load = function() {
                        attachAudioTracker(this);
                        return origLoad.apply(this, arguments);
                    };
                })();

                // 2. Mesin Lirik Real-Time (Clock Presisi + Multi-Stage Search + Tanpa Lock Baris 1)
                (function() {
                    if (window.__wanzifyLyricsEngineInstalled) return;
                    window.__wanzifyLyricsEngineInstalled = true;
                    window.__wanzifyParsedLyrics = [];
                    window.__wanzifyLastSentLyric = '';
                    window.__wanzifyLastTrackKey = '';
                    window.__wanzifyLastMetaTitle = '';
                    window.__wanzifyLastMetaArtist = '';
                    window.__wanzifyLastDurationSec = 0;

                    window.__wanzifyClock = {
                        baseSec: 0,
                        anchorMs: (typeof performance !== 'undefined' ? performance.now() : Date.now()),
                        rate: 1,
                        playing: false
                    };

                    function nowMs() {
                        return (typeof performance !== 'undefined' ? performance.now() : Date.now());
                    }

                    function getLivePlaybackSec() {
                        var aud = window.__wanzifyActiveAudio || document.querySelector('audio');
                        if (aud && typeof aud.currentTime === 'number' && isFinite(aud.currentTime) && aud.currentTime > 0) {
                            return aud.currentTime;
                        }
                        var c = window.__wanzifyClock;
                        if (!c.playing) return c.baseSec;
                        var elapsedSec = Math.max(0, (nowMs() - c.anchorMs) / 1000);
                        return c.baseSec + elapsedSec * (c.rate || 1);
                    }

                    window.__wanzifyOnPlaybackState = function(st) {
                        var c = window.__wanzifyClock;
                        var cur = getLivePlaybackSec();
                        c.baseSec = cur;
                        c.anchorMs = nowMs();
                        c.playing = (st === 'playing');
                        if (window.__wanzifyParsedLyrics.length > 0) {
                            window.__wanzifySyncLyricsAtTime(cur);
                        }
                    };

                    window.__wanzifyOnPositionState = function(curSec, durSec, rate) {
                        var c = window.__wanzifyClock;
                        c.baseSec = Math.max(0, Number(curSec) || 0);
                        c.anchorMs = nowMs();
                        c.rate = (Number(rate) > 0) ? Number(rate) : 1;
                        if (Number(durSec) > 0 && isFinite(Number(durSec))) {
                            window.__wanzifyLastDurationSec = Number(durSec);
                        }
                        if (window.__wanzifyLastState === 'playing') {
                            c.playing = true;
                        }
                        if (window.__wanzifyParsedLyrics.length > 0) {
                            window.__wanzifySyncLyricsAtTime(c.baseSec);
                        }
                    };

                    function setNativeLoading(flag) {
                        try {
                            if (window.WanzifyNative && window.WanzifyNative.setLyricsLoading) {
                                window.WanzifyNative.setLyricsLoading(!!flag);
                            }
                        } catch (e) {}
                    }

                    function cleanTrackTitle(raw) {
                        return String(raw || '')
                            .replace(/\((?:official|lyric|lyrics|audio|video|mv|hd|4k|live|remix|cover|sped up|slowed)[^)]*\)/gi, '')
                            .replace(/\[(?:official|lyric|lyrics|audio|video|mv|hd|4k|live|remix|cover)[^\]]*\]/gi, '')
                            .replace(/\s+(?:ft\.|feat\.|featuring)\s+.*$/i, '')
                            .replace(/\s+/g, ' ')
                            .trim();
                    }

                    function cleanArtistName(raw) {
                        var a = String(raw || '')
                            .replace(/\s*-\s*Topic$/i, '')
                            .replace(/VEVO$/i, '')
                            .replace(/\s+(?:ft\.|feat\.|featuring|&|x|,)\s+.*$/i, '')
                            .replace(/\s+/g, ' ')
                            .trim();
                        if (!a || a.toUpperCase() === 'WANZIFY' || a.toLowerCase() === 'unknown artist') return '';
                        return a;
                    }

                    function parseLrcText(lrc) {
                        if (!lrc || typeof lrc !== 'string') return [];
                        var out = [];
                        var rows = lrc.split(/\r?\n/);
                        for (var i = 0; i < rows.length; i++) {
                            var line = rows[i].trim();
                            var match = line.match(/^\[(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?\](.*)$/);
                            if (match) {
                                var min = parseInt(match[1], 10) || 0;
                                var sec = parseInt(match[2], 10) || 0;
                                var msRaw = match[3] || '0';
                                var ms = parseInt(msRaw, 10) || 0;
                                if (msRaw.length === 1) ms = ms * 100;
                                else if (msRaw.length === 2) ms = ms * 10;
                                var text = (match[4] || '').trim();
                                if (text) {
                                    out.push({ timeSec: min * 60 + sec + ms / 1000, text: text });
                                }
                            }
                        }
                        out.sort(function(a, b) { return a.timeSec - b.timeSec; });
                        return out;
                    }

                    function normalizeLinesArray(lines) {
                        if (!Array.isArray(lines) || lines.length === 0) return [];
                        var lastItem = lines[lines.length - 1];
                        var lastRaw = Number(
                            (lastItem && (lastItem.time !== undefined ? lastItem.time :
                             lastItem.startTime !== undefined ? lastItem.startTime :
                             lastItem.timeMs !== undefined ? lastItem.timeMs :
                             lastItem.startTimeMs !== undefined ? lastItem.startTimeMs :
                             lastItem.seconds !== undefined ? lastItem.seconds : 0)) || 0
                        );
                        var isMs = lastRaw > 600;
                        var out = [];
                        for (var i = 0; i < lines.length; i++) {
                            var item = lines[i];
                            if (!item) continue;
                            var raw = Number(
                                (item.time !== undefined ? item.time :
                                 item.startTime !== undefined ? item.startTime :
                                 item.timeMs !== undefined ? item.timeMs :
                                 item.startTimeMs !== undefined ? item.startTimeMs :
                                 item.seconds !== undefined ? item.seconds : 0) || 0
                            );
                            var txt = String(item.text || item.words || item.content || item.lyric || item.line || '').trim();
                            if (txt) {
                                out.push({ timeSec: isMs ? raw / 1000 : raw, text: txt });
                            }
                        }
                        out.sort(function(a, b) { return a.timeSec - b.timeSec; });
                        return out;
                    }

                    function ingestLyricsPayload(data) {
                        if (!data) return false;
                        var parsed = [];
                        if (Array.isArray(data)) {
                            parsed = normalizeLinesArray(data);
                        } else if (typeof data === 'string') {
                            parsed = parseLrcText(data);
                        } else if (typeof data === 'object') {
                            if (Array.isArray(data.lines) && data.lines.length > 0) {
                                parsed = normalizeLinesArray(data.lines);
                            } else if (Array.isArray(data.syncedLines) && data.syncedLines.length > 0) {
                                parsed = normalizeLinesArray(data.syncedLines);
                            } else if (Array.isArray(data.subtitles) && data.subtitles.length > 0) {
                                parsed = normalizeLinesArray(data.subtitles);
                            } else if (typeof data.syncedLyrics === 'string' && data.syncedLyrics.trim()) {
                                parsed = parseLrcText(data.syncedLyrics);
                            } else if (typeof data.lrc === 'string' && data.lrc.trim()) {
                                parsed = parseLrcText(data.lrc);
                            } else if (typeof data.lyrics === 'string' && data.lyrics.trim()) {
                                parsed = parseLrcText(data.lyrics);
                            } else if (data.lyrics && Array.isArray(data.lyrics.lines)) {
                                parsed = normalizeLinesArray(data.lyrics.lines);
                            } else if (typeof data.plainLyrics === 'string' && data.plainLyrics.trim()) {
                                var plainRows = data.plainLyrics.split(/\r?\n/).map(function(s) { return s.trim(); }).filter(Boolean);
                                var totalDur = window.__wanzifyLastDurationSec > 15 ? window.__wanzifyLastDurationSec : (plainRows.length * 3.5);
                                var step = totalDur / Math.max(1, plainRows.length);
                                for (var k = 0; k < plainRows.length; k++) {
                                    parsed.push({ timeSec: k * step, text: plainRows[k] });
                                }
                            }
                        }

                        if (parsed.length > 0) {
                            window.__wanzifyParsedLyrics = parsed;
                            setNativeLoading(false);
                            window.__wanzifySyncLyricsAtTime(getLivePlaybackSec());
                            return true;
                        }
                        return false;
                    }

                    window.__wanzifySetLyrics = ingestLyricsPayload;

                    var rawFetch = window.fetch ? window.fetch.bind(window) : null;
                    if (rawFetch) {
                        window.fetch = function(input, init) {
                            var urlStr = '';
                            try {
                                urlStr = typeof input === 'string' ? input : (input && input.url ? input.url : '');
                            } catch (e) {}
                            var p = rawFetch(input, init);
                            if (urlStr && urlStr.indexOf('/lyrics') !== -1 && urlStr.indexOf('__wanzify_bg=1') === -1) {
                                p.then(function(res) {
                                    try {
                                        if (res && res.ok) {
                                            res.clone().json().then(ingestLyricsPayload).catch(function() {});
                                        }
                                    } catch (e) {}
                                }).catch(function() {});
                            }
                            return p;
                        };
                    }

                    function pickBestLrclibItem(arr) {
                        if (!Array.isArray(arr) || arr.length === 0) return null;
                        var targetDur = window.__wanzifyLastDurationSec || 0;
                        var syncedItems = arr.filter(function(x) { return x && typeof x.syncedLyrics === 'string' && x.syncedLyrics.trim(); });
                        var pool = syncedItems.length > 0 ? syncedItems : arr;
                        if (targetDur > 0 && pool.length > 1) {
                            pool.sort(function(a, b) {
                                var da = Math.abs((Number(a.duration) || targetDur) - targetDur);
                                var db = Math.abs((Number(b.duration) || targetDur) - targetDur);
                                return da - db;
                            });
                        }
                        return pool[0] || null;
                    }

                    async function fetchLyricsMultiStage(rawTitle, rawArtist, key) {
                        if (!rawFetch) {
                            setNativeLoading(false);
                            return;
                        }
                        var title = cleanTrackTitle(rawTitle) || String(rawTitle || '').trim();
                        var artist = cleanArtistName(rawArtist);

                        // Tahap 1: Endpoint internal WANZIFY
                        try {
                            var q = '/api/music/lyrics?__wanzify_bg=1&title=' + encodeURIComponent(title) +
                                    '&track=' + encodeURIComponent(title) +
                                    '&artist=' + encodeURIComponent(artist) +
                                    '&q=' + encodeURIComponent(artist ? (title + ' ' + artist) : title);
                            var r1 = await rawFetch(q);
                            if (window.__wanzifyLastTrackKey !== key) return;
                            if (r1.ok) {
                                var d1 = await r1.json();
                                if (ingestLyricsPayload(d1)) return;
                            }
                        } catch (e) {}

                        // Tahap 2: LRCLIB exact match (jika artist tersedia)
                        if (artist) {
                            try {
                                var u2 = 'https://lrclib.net/api/get?track_name=' + encodeURIComponent(title) + '&artist_name=' + encodeURIComponent(artist);
                                var r2 = await rawFetch(u2);
                                if (window.__wanzifyLastTrackKey !== key) return;
                                if (r2.ok) {
                                    var d2 = await r2.json();
                                    if (ingestLyricsPayload(d2)) return;
                                }
                            } catch (e) {}

                            // Tahap 3: LRCLIB search dengan track_name + artist_name
                            try {
                                var u3 = 'https://lrclib.net/api/search?track_name=' + encodeURIComponent(title) + '&artist_name=' + encodeURIComponent(artist);
                                var r3 = await rawFetch(u3);
                                if (window.__wanzifyLastTrackKey !== key) return;
                                if (r3.ok) {
                                    var arr3 = await r3.json();
                                    var best3 = pickBestLrclibItem(arr3);
                                    if (best3 && ingestLyricsPayload(best3)) return;
                                }
                            } catch (e) {}
                        }

                        // Tahap 4: LRCLIB search berdasarkan judul saja (mengatasi artis YouTube "- Topic" / nama channel)
                        try {
                            var u4 = 'https://lrclib.net/api/search?track_name=' + encodeURIComponent(title);
                            var r4 = await rawFetch(u4);
                            if (window.__wanzifyLastTrackKey !== key) return;
                            if (r4.ok) {
                                var arr4 = await r4.json();
                                var best4 = pickBestLrclibItem(arr4);
                                if (best4 && ingestLyricsPayload(best4)) return;
                            }
                        } catch (e) {}

                        if (window.__wanzifyLastTrackKey === key) {
                            setNativeLoading(false);
                        }
                    }

                    window.__wanzifyEnsureLyricsForTrack = function(title, artist) {
                        var t = String(title || '').trim();
                        var a = String(artist || '').trim();
                        if (!t || t === 'WANZIFY') return;
                        window.__wanzifyLastMetaTitle = t;
                        window.__wanzifyLastMetaArtist = a;
                        var key = t + '||' + a;
                        if (key === window.__wanzifyLastTrackKey && window.__wanzifyParsedLyrics.length > 0) return;
                        window.__wanzifyLastTrackKey = key;
                        window.__wanzifyParsedLyrics = [];
                        window.__wanzifyLastSentLyric = '';
                        setNativeLoading(true);
                        if (window.WanzifyNative && window.WanzifyNative.updateLyricLine) {
                            window.WanzifyNative.updateLyricLine('');
                        }

                        setTimeout(function() {
                            if (window.__wanzifyLastTrackKey !== key || window.__wanzifyParsedLyrics.length > 0) return;
                            fetchLyricsMultiStage(t, a, key);
                        }, 300);
                    };

                    function sendLyricIfChanged(txt) {
                        var clean = String(txt || '').replace(/\s+/g, ' ').trim();
                        if (clean === window.__wanzifyLastSentLyric) return;
                        window.__wanzifyLastSentLyric = clean;
                        if (window.WanzifyNative && window.WanzifyNative.updateLyricLine) {
                            window.WanzifyNative.updateLyricLine(clean);
                        }
                    }

                    window.__wanzifySyncLyricsAtTime = function(curSec) {
                        var lines = window.__wanzifyParsedLyrics;
                        if (!lines || lines.length === 0) return;
                        var found = '';
                        for (var j = 0; j < lines.length; j++) {
                            if (curSec + 0.25 >= lines[j].timeSec) {
                                found = lines[j].text;
                            } else {
                                break;
                            }
                        }
                        if (!found && lines.length > 0 && curSec < lines[0].timeSec) {
                            found = lines[0].text;
                        }
                        sendLyricIfChanged(found);
                    };

                    window.__wanzifyForceSyncLyrics = function() {
                        window.__wanzifyLastSentLyric = '';
                        if (window.__wanzifyParsedLyrics.length > 0) {
                            setNativeLoading(false);
                            window.__wanzifySyncLyricsAtTime(getLivePlaybackSec());
                        } else if (window.__wanzifyLastMetaTitle) {
                            window.__wanzifyLastTrackKey = '';
                            window.__wanzifyEnsureLyricsForTrack(window.__wanzifyLastMetaTitle, window.__wanzifyLastMetaArtist);
                        }
                    };

                    // Sinkron setiap 200ms berdasarkan jam pemutaran presisi (tanpa tebakan DOM yang bisa nyangkut di baris 1)
                    setInterval(function() {
                        try {
                            if (window.__wanzifyParsedLyrics && window.__wanzifyParsedLyrics.length > 0) {
                                window.__wanzifySyncLyricsAtTime(getLivePlaybackSec());
                            }
                        } catch (e) {}
                    }, 200);
                })();

                var ms = navigator.mediaSession;
                if (!ms) {
                    var _meta = null;
                    var _state = 'none';
                    var polyfill = {
                        get metadata() { return _meta; },
                        set metadata(v) { _meta = v; sendMeta(v); },
                        get playbackState() { return _state; },
                        set playbackState(v) { _state = v; sendState(v); },
                        setActionHandler: function(action, handler) {
                            window.__wanzifyMediaHandlers[action] = handler;
                        },
                        setPositionState: function(pos) {
                            sendPos(pos);
                        }
                    };
                    try {
                        Object.defineProperty(navigator, 'mediaSession', {
                            get: function() { return polyfill; },
                            configurable: true
                        });
                    } catch (e) {}
                } else {
                    try {
                        var origSetAction = ms.setActionHandler ? ms.setActionHandler.bind(ms) : null;
                        ms.setActionHandler = function(action, handler) {
                            window.__wanzifyMediaHandlers[action] = handler;
                            if (origSetAction) {
                                try { origSetAction(action, handler); } catch (e) {}
                            }
                        };
                    } catch (e) {}

                    try {
                        var origSetPos = ms.setPositionState ? ms.setPositionState.bind(ms) : null;
                        ms.setPositionState = function(pos) {
                            sendPos(pos);
                            if (origSetPos) {
                                try { origSetPos(pos); } catch (e) {}
                            }
                        };
                    } catch (e) {}

                    try {
                        var proto = Object.getPrototypeOf(ms);
                        var metaDesc = Object.getOwnPropertyDescriptor(proto, 'metadata');
                        if (metaDesc && metaDesc.set && metaDesc.configurable !== false) {
                            Object.defineProperty(ms, 'metadata', {
                                configurable: true,
                                get: function() { return metaDesc.get ? metaDesc.get.call(ms) : null; },
                                set: function(v) {
                                    metaDesc.set.call(ms, v);
                                    sendMeta(v);
                                }
                            });
                        }
                    } catch (e) {}

                    try {
                        var proto2 = Object.getPrototypeOf(ms);
                        var stateDesc = Object.getOwnPropertyDescriptor(proto2, 'playbackState');
                        if (stateDesc && stateDesc.set && stateDesc.configurable !== false) {
                            Object.defineProperty(ms, 'playbackState', {
                                configurable: true,
                                get: function() { return stateDesc.get ? stateDesc.get.call(ms) : window.__wanzifyLastState; },
                                set: function(v) {
                                    stateDesc.set.call(ms, v);
                                    sendState(v);
                                }
                            });
                        }
                    } catch (e) {}

                    if (ms.metadata) sendMeta(ms.metadata);
                    if (ms.playbackState) sendState(ms.playbackState);
                }

                window.__wanzifyNativeAction = function(action, value) {
                    var h = window.__wanzifyMediaHandlers || {};
                    try {
                        if (action === 'play') {
                            if (typeof h.play === 'function') h.play();
                        } else if (action === 'pause') {
                            if (typeof h.pause === 'function') h.pause();
                        } else if (action === 'nexttrack') {
                            if (typeof h.nexttrack === 'function') h.nexttrack();
                        } else if (action === 'previoustrack') {
                            if (typeof h.previoustrack === 'function') h.previoustrack();
                        } else if (action === 'seekto') {
                            var sec = (Number(value) || 0) / 1000;
                            if (typeof h.seekto === 'function') h.seekto({ seekTime: sec, fastSeek: false });
                        } else if (action === 'togglelike') {
                            var likeBtn = document.querySelector(
                                'button[aria-label*="like" i], button[aria-label*="unlike" i], button[aria-label*="favorite" i], button[title*="like" i]'
                            );
                            if (likeBtn) likeBtn.click();
                            window.dispatchEvent(new CustomEvent('wanzify-toggle-like'));
                        } else if (action === 'opennowplaying') {
                            var npTrigger = document.querySelector(
                                '[aria-label*="now playing" i], [aria-label*="expand player" i], [aria-label*="open player" i]'
                            );
                            if (npTrigger && npTrigger.offsetParent !== null) {
                                npTrigger.click();
                            } else {
                                var candidates = document.querySelectorAll('button, [role="button"], div[class*="cursor-pointer"]');
                                for (var i = 0; i < candidates.length; i++) {
                                    var el = candidates[i];
                                    if (!el.offsetParent) continue;
                                    var r = el.getBoundingClientRect();
                                    if (r.top > window.innerHeight - 175 && r.bottom < window.innerHeight - 50 && r.width > 120 && r.height >= 42 && r.height <= 96) {
                                        el.click();
                                        break;
                                    }
                                }
                            }
                            window.dispatchEvent(new CustomEvent('wanzify-open-now-playing'));
                        } else if (action === 'synclyrics') {
                            if (window.__wanzifyForceSyncLyrics) { window.__wanzifyForceSyncLyrics(); }
                        }
                    } catch (e) {}
                };
            } catch (e) {}
        })();
    """.trimIndent()

    inner class WanzifyJsBridge {
        @JavascriptInterface
        fun updateMetadata(title: String?, artist: String?, album: String?, artworkUrl: String?) {
            val t = title ?: "WANZIFY"
            val a = artist ?: "WANZIFY"
            val al = album ?: "WANZIFY"
            val art = artworkUrl ?: ""
            MediaBridge.pendingTitle = t
            MediaBridge.pendingArtist = a
            MediaBridge.pendingAlbum = al
            MediaBridge.pendingArtworkUrl = art

            val svc = MediaBridge.service
            if (svc != null) {
                svc.updateMetadata(t, a, al, art)
            } else {
                runOnUiThread { startBackgroundService() }
            }
        }

        @JavascriptInterface
        fun updatePlaybackState(state: String?) {
            val st = state ?: "none"
            MediaBridge.pendingState = st
            val svc = MediaBridge.service
            if (svc != null) {
                svc.updatePlaybackState(st)
            } else {
                runOnUiThread { startBackgroundService() }
            }
        }

        @JavascriptInterface
        fun updatePosition(positionMs: Double, durationMs: Double, playbackRate: Double) {
            val pos = if (positionMs.isFinite()) positionMs.toLong() else 0L
            val dur = if (durationMs.isFinite()) durationMs.toLong() else 0L
            val rate = if (playbackRate.isFinite() && playbackRate > 0.0) playbackRate.toFloat() else 1.0f
            MediaBridge.service?.updatePosition(pos, dur, rate)
        }

        @JavascriptInterface
        fun updateLiked(liked: Boolean) {
            MediaBridge.service?.updateLiked(liked)
        }

        @JavascriptInterface
        fun setLyricsLoading(loading: Boolean) {
            MediaBridge.service?.getDynamicIsland()?.setFetchingLyrics(loading)
        }

        @JavascriptInterface
        fun updateLyricLine(line: String?) {
            MediaBridge.service?.getDynamicIsland()?.updateLyricLine(line ?: "")
        }

        @JavascriptInterface
        fun setBuffering(buffering: Boolean) {
            MediaBridge.service?.getDynamicIsland()?.setBuffering(buffering)
        }

        @JavascriptInterface
        fun setPlaybackRate(rate: Double) {
            MediaBridge.service?.getDynamicIsland()?.setPlaybackRate(rate.toFloat())
        }

        @JavascriptInterface
        fun setActiveTrackId(trackId: String?) {
            MediaBridge.service?.getDynamicIsland()?.setActiveTrackId(trackId ?: "")
        }

        @JavascriptInterface
        fun setSyncedLyrics(trackKey: String?, payloadJson: String?, status: String?) {
            MediaBridge.service?.getDynamicIsland()?.setSyncedLyrics(
                trackKey ?: "",
                payloadJson ?: "[]",
                status ?: "unavailable"
            )
        }

        @JavascriptInterface
        fun updateLyricOffset(offsetMs: Long) {
            MediaBridge.service?.getDynamicIsland()?.updateLyricOffset(offsetMs)
        }

        @JavascriptInterface
        fun hasCachedLyrics(trackKey: String?): Boolean {
            val key = trackKey ?: return false
            return MediaBridge.service?.getDynamicIsland()?.hasCachedLyrics(key) ?: false
        }

        @JavascriptInterface
        fun openIslandSettings() {
            runOnUiThread { showDynamicIslandSettingsDialog() }
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableImmersiveCutoutMode()
        requestNotificationPermissionIfNeeded()
        startBackgroundService()

        webView = BackgroundWebView(this).apply {
            setBackgroundColor(Color.parseColor("#09090B"))
            isFocusable = true
            isFocusableInTouchMode = true
            requestFocus(View.FOCUS_DOWN)

            setOnTouchListener { v, event ->
                if (event.action == MotionEvent.ACTION_DOWN || event.action == MotionEvent.ACTION_UP) {
                    if (!v.hasFocus()) {
                        v.requestFocus()
                    }
                }
                false
            }

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                useWideViewPort = true
                loadWithOverviewMode = true
                javaScriptCanOpenWindowsAutomatically = true
                setSupportMultipleWindows(false)
                allowContentAccess = true
                allowFileAccess = true
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                cacheMode = WebSettings.LOAD_DEFAULT
                userAgentString = userAgentString.replace("; wv", "")
            }

            clearCache(true)
            addJavascriptInterface(WanzifyJsBridge(), "WanzifyNative")

            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean = false

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    view?.evaluateJavascript(visibilityAndMediaBridgeJs, null)
                    injectLayoutAndIslandState(view)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    view?.evaluateJavascript(visibilityAndMediaBridgeJs, null)
                    injectLayoutAndIslandState(view)
                    MediaBridge.service?.getDynamicIsland()?.setAutoCutoutMetrics(lastAutoCutoutTopDp, 30)
                    MediaBridge.service?.syncDynamicIsland()
                }
            }
        }

        MediaBridge.onOpenCapsuleSettings = {
            runOnUiThread { showDynamicIslandSettingsDialog() }
        }

        MediaBridge.onCommand = { action, value ->
            runOnUiThread {
                val safeAction = action.replace("'", "")
                webView.evaluateJavascript(
                    "window.__wanzifyNativeAction && window.__wanzifyNativeAction('$safeAction', $value);",
                    null
                )
            }
        }

        MediaBridge.onWebIslandVisibilityChange = { hideWebIsland ->
            hideWebIslandNow = hideWebIsland
            runOnUiThread {
                applyWebIslandVisibility(webView)
            }
        }

        rootContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#09090B"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            addView(
                webView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }

        setContentView(rootContainer)
        setupCutoutInsetsObserver()
        webView.loadUrl(BuildConfig.APP_URL)
        promptOverlayPermissionOnce()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    moveTaskToBack(true)
                }
            }
        })
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        hideStatusBarOnly()
        ViewCompat.requestApplyInsets(rootContainer)
        MediaBridge.service?.getDynamicIsland()?.onConfigurationChanged()
        MediaBridge.service?.syncDynamicIsland()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (MediaBridge.pendingOpenCapsuleSettings) {
            MediaBridge.pendingOpenCapsuleSettings = false
            rootContainer.postDelayed({
                if (!isFinishing && !isDestroyed) {
                    showDynamicIslandSettingsDialog()
                }
            }, 120L)
        }
    }

    override fun onStart() {
        super.onStart()
        MediaBridge.isAppInForeground = true
        hideStatusBarOnly()
        MediaBridge.service?.getDynamicIsland()?.setAutoCutoutMetrics(lastAutoCutoutTopDp, 30)
        MediaBridge.service?.syncDynamicIsland()
    }

    override fun onResume() {
        super.onResume()
        hideStatusBarOnly()
        MediaBridge.service?.syncDynamicIsland()
        if (MediaBridge.pendingOpenCapsuleSettings) {
            MediaBridge.pendingOpenCapsuleSettings = false
            rootContainer.postDelayed({
                if (!isFinishing && !isDestroyed) {
                    showDynamicIslandSettingsDialog()
                }
            }, 140L)
        }
        if (MediaBridge.pendingOpenNowPlaying) {
            MediaBridge.pendingOpenNowPlaying = false
            webView.postDelayed({
                MediaBridge.dispatchCommand("opennowplaying")
            }, 120L)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            hideStatusBarOnly()
        }
    }

    override fun onStop() {
        super.onStop()
        MediaBridge.isAppInForeground = false
        MediaBridge.service?.syncDynamicIsland()
    }

    private fun injectLayoutAndIslandState(view: WebView?) {
        if (cutoutVarsJs.isNotEmpty()) {
            view?.evaluateJavascript(cutoutVarsJs, null)
        }
        applyWebIslandVisibility(view)
    }

    private fun applyWebIslandVisibility(view: WebView?) {
        val js = if (hideWebIslandNow) {
            "document.documentElement.classList.add('wanzify-hide-web-island');"
        } else {
            "document.documentElement.classList.remove('wanzify-hide-web-island');"
        }
        view?.evaluateJavascript(js, null)
    }

    private fun enableImmersiveCutoutMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.parseColor("#09090B")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

        hideStatusBarOnly()
    }

    private fun hideStatusBarOnly() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.statusBars())
    }

    private fun promptOverlayPermissionOnce() {
        if (Settings.canDrawOverlays(this)) return
        val prefs = getSharedPreferences("wanzify_app_prefs", MODE_PRIVATE)
        if (prefs.getBoolean("overlay_prompt_shown", false)) return
        prefs.edit().putBoolean("overlay_prompt_shown", true).apply()

        WanzifyUi.showOverlayPermissionDialog(
            activity = this,
            onAllow = { openOverlayPermissionSettings() }
        )
    }

    private fun openOverlayPermissionSettings() {
        try {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        } catch (_: Exception) {
            WanzifyUi.showToast(this, "Izin Overlay Diperlukan", "Buka Setelan HP > Aplikasi > WANZIFY > Tampil di atas aplikasi lain", hostActivity = this)
        }
    }

    private fun openAccessibilitySettings() {
        try {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            startActivity(intent)
            WanzifyUi.showToast(
                context = this,
                title = "Aktifkan WANZIFY di Aksesibilitas",
                subtitle = "Pilih Aplikasi yang diunduh > WANZIFY Dynamic Island > Aktifkan",
                durationMs = 4500L,
                hostActivity = this
            )
        } catch (_: Exception) {
            WanzifyUi.showToast(
                context = this,
                title = "Buka Setelan Aksesibilitas",
                subtitle = "Setelan HP > Aksesibilitas > Aplikasi yang diunduh > WANZIFY",
                hostActivity = this
            )
        }
    }

    private fun showDynamicIslandSettingsDialog() {
        val island = MediaBridge.service?.getDynamicIsland() ?: run {
            startBackgroundService()
            WanzifyUi.showToast(
                context = this,
                title = "Menyiapkan Dynamic Island",
                subtitle = "Tunggu sebentar lalu tahan ikon ⚙️ kembali",
                hostActivity = this
            )
            return
        }

        WanzifyUi.showDynamicIslandSettingsDialog(
            activity = this,
            island = island,
            onRequestOverlayPermission = { openOverlayPermissionSettings() },
            onRequestAccessibilityPermission = { openAccessibilitySettings() }
        )
    }

    private fun setupCutoutInsetsObserver() {
        ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { _, insets ->
            val density = resources.displayMetrics.density.coerceAtLeast(1f)
            val statusBarTopPx = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars()).top
            val navBottomPx = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            val imeBottomPx = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val bottomMarginPx = maxOf(navBottomPx, imeBottomPx)

            val lp = webView.layoutParams as FrameLayout.LayoutParams
            if (lp.bottomMargin != bottomMarginPx) {
                lp.bottomMargin = bottomMarginPx
                webView.layoutParams = lp
            }

            val cutout = insets.displayCutout
            val safeTopPx = maxOf(statusBarTopPx, cutout?.safeInsetTop ?: 0)
            val safeTopDp = safeTopPx / density

            val topCutout = cutout?.boundingRects?.firstOrNull {
                it.top <= safeTopPx + 120 && it.height() > 0
            }

            // Posisikan kapsul 36dp sedikit lebih rendah (~9-11dp dari tepi atas) agar tepat memeluk kamera depan seperti iPhone
            val cameraTopDp = if (topCutout != null) {
                val cutoutBottomDp = topCutout.bottom / density
                maxOf(9f, minOf(13f, cutoutBottomDp - 24f))
            } else {
                10f
            }
            lastAutoCutoutTopDp = cameraTopDp.toInt()
            val cutoutWidthDp = if (topCutout != null) (topCutout.width() / density).toInt() else 30
            MediaBridge.service?.getDynamicIsland()?.setAutoCutoutMetrics(lastAutoCutoutTopDp, cutoutWidthDp)

            // Area aman solid di atas header WANZIFY agar tidak ada konten yang bertabrakan dengan Dynamic Island
            val finalSafeTop = maxOf(safeTopDp, cameraTopDp + 42f)

            cutoutVarsJs = String.format(
                Locale.US,
                """
                (function() {
                    var root = document.documentElement;
                    root.classList.add('wanzify-edge-to-edge');
                    root.classList.remove('wanzify-cutout-active');
                    root.style.setProperty('--wanzify-safe-top', '%.1fpx');
                    root.style.setProperty('--wanzify-island-top', '%.1fpx');
                })();
                """.trimIndent(),
                finalSafeTop,
                cameraTopDp
            )

            injectLayoutAndIslandState(webView)
            insets
        }
        ViewCompat.requestApplyInsets(rootContainer)
    }

    private fun startBackgroundService() {
        val serviceIntent = Intent(this, BackgroundAudioService::class.java)
        ContextCompat.startForegroundService(this, serviceIntent)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    1001
                )
            }
        }
    }

    override fun onDestroy() {
        if (isFinishing) {
            MediaBridge.onCommand = null
            MediaBridge.onOpenCapsuleSettings = null
            MediaBridge.onWebIslandVisibilityChange = null
            stopService(Intent(this, BackgroundAudioService::class.java))
            webView.destroy()
        }
        super.onDestroy()
    }
}
