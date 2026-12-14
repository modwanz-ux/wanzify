package wanzify.vercel.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Bundle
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
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var rootContainer: FrameLayout
    private lateinit var webView: BackgroundWebView
    private var cutoutVarsJs: String = ""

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

                function sendMeta(meta) {
                    if (!meta || !window.WanzifyNative) return;
                    try {
                        var art = '';
                        if (meta.artwork && meta.artwork.length > 0) {
                            art = meta.artwork[meta.artwork.length - 1].src || meta.artwork[0].src || '';
                        }
                        window.WanzifyNative.updateMetadata(
                            String(meta.title || 'WANZIFY'),
                            String(meta.artist || 'WANZIFY'),
                            String(meta.album || 'WANZIFY'),
                            String(art)
                        );
                    } catch (e) {}
                }

                function sendState(state) {
                    window.__wanzifyLastState = state || 'none';
                    if (!window.WanzifyNative) return;
                    try {
                        window.WanzifyNative.updatePlaybackState(String(state || 'none'));
                    } catch (e) {}
                }

                function sendPos(pos) {
                    if (!pos || !window.WanzifyNative) return;
                    try {
                        var dur = Number(pos.duration) || 0;
                        var cur = Number(pos.position) || 0;
                        var rate = Number(pos.playbackRate) || 1;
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
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdgeCutout()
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

            // Bersihkan cache skrip lama agar selalu sinkron dengan versi web terbaru (LocalStorage tetap aman)
            clearCache(true)

            addJavascriptInterface(WanzifyJsBridge(), "WanzifyNative")

            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    return false
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    view?.evaluateJavascript(visibilityAndMediaBridgeJs, null)
                    if (cutoutVarsJs.isNotEmpty()) {
                        view?.evaluateJavascript(cutoutVarsJs, null)
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    view?.evaluateJavascript(visibilityAndMediaBridgeJs, null)
                    if (cutoutVarsJs.isNotEmpty()) {
                        view?.evaluateJavascript(cutoutVarsJs, null)
                    }
                }
            }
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

    private fun enableEdgeToEdgeCutout() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.parseColor("#09090B")

        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private fun setupCutoutInsetsObserver() {
        ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { _, insets ->
            val density = resources.displayMetrics.density.coerceAtLeast(1f)
            val statusBarTopPx = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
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

            val islandTopDp: Float
            val islandMinHeightDp: Float
            val cutoutWidthDp: Float

            if (topCutout != null) {
                val cutoutTopDp = topCutout.top / density
                val cutoutHeightDp = topCutout.height() / density
                cutoutWidthDp = topCutout.width() / density
                islandMinHeightDp = maxOf(30f, cutoutHeightDp + 6f)
                islandTopDp = maxOf(2f, cutoutTopDp - 3f)
            } else {
                cutoutWidthDp = 0f
                islandMinHeightDp = 30f
                islandTopDp = if (safeTopDp > islandMinHeightDp) {
                    maxOf(4f, (safeTopDp - islandMinHeightDp) / 2f)
                } else {
                    4f
                }
            }

            val finalSafeTop = maxOf(safeTopDp, islandTopDp + islandMinHeightDp + 10f)

            cutoutVarsJs = String.format(
                Locale.US,
                """
                (function() {
                    var root = document.documentElement;
                    root.classList.add('wanzify-edge-to-edge', 'wanzify-cutout-active');
                    root.style.setProperty('--wanzify-safe-top', '%.1fpx');
                    root.style.setProperty('--wanzify-island-top', '%.1fpx');
                    root.style.setProperty('--wanzify-island-min-h', '%.1fpx');
                    root.style.setProperty('--wanzify-cutout-width', '%.1fpx');
                })();
                """.trimIndent(),
                finalSafeTop,
                islandTopDp,
                islandMinHeightDp,
                cutoutWidthDp
            )

            webView.evaluateJavascript(cutoutVarsJs, null)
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
            stopService(Intent(this, BackgroundAudioService::class.java))
            webView.destroy()
        }
        super.onDestroy()
    }
}
