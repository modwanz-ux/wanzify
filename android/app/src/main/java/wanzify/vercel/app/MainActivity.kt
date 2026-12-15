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
                    MediaBridge.service?.getDynamicIsland()?.setAutoCutoutTopDp(lastAutoCutoutTopDp)
                    MediaBridge.service?.syncDynamicIsland()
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

    override fun onStart() {
        super.onStart()
        MediaBridge.isAppInForeground = true
        hideStatusBarOnly()
        MediaBridge.service?.getDynamicIsland()?.setAutoCutoutTopDp(lastAutoCutoutTopDp)
        MediaBridge.service?.syncDynamicIsland()
    }

    override fun onResume() {
        super.onResume()
        hideStatusBarOnly()
        MediaBridge.service?.syncDynamicIsland()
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

        AlertDialog.Builder(this)
            .setTitle("Aktifkan Dynamic Island")
            .setMessage("Izinkan WANZIFY tampil di atas aplikasi lain agar Dynamic Island bergaya iPhone tampil tepat di area kamera baik saat membuka aplikasi maupun di latar belakang.")
            .setPositiveButton("Izinkan") { _, _ -> openOverlayPermissionSettings() }
            .setNegativeButton("Nanti", null)
            .show()
    }

    private fun openOverlayPermissionSettings() {
        try {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "Buka Setelan HP > Aplikasi > WANZIFY > Tampil di atas aplikasi lain", Toast.LENGTH_LONG).show()
        }
    }

    private fun showDynamicIslandSettingsDialog() {
        val island = MediaBridge.service?.getDynamicIsland() ?: run {
            startBackgroundService()
            Toast.makeText(this, "Menyiapkan Dynamic Island, coba tahan ⚙️ lagi...", Toast.LENGTH_SHORT).show()
            return
        }

        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20), px(12), px(20), px(8))
        }

        val enableSwitch = Switch(this).apply {
            text = "Aktifkan Dynamic Island"
            isChecked = island.isEnabled()
            setOnCheckedChangeListener { _, checked -> island.setEnabled(checked) }
        }
        container.addView(enableSwitch)

        val modeLabel = TextView(this).apply {
            text = "Mode Tampil:"
            setPadding(0, px(12), 0, px(4))
        }
        container.addView(modeLabel)

        val radioGroup = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
        }
        val rbAlways = RadioButton(this).apply {
            id = View.generateViewId()
            text = "Selalu Tampil"
        }
        val rbBg = RadioButton(this).apply {
            id = View.generateViewId()
            text = "Latar Belakang"
        }
        radioGroup.addView(rbAlways)
        radioGroup.addView(rbBg)
        radioGroup.check(if (island.getMode() == "background") rbBg.id else rbAlways.id)
        radioGroup.setOnCheckedChangeListener { _, checkedId ->
            island.setMode(if (checkedId == rbBg.id) "background" else "always")
        }
        container.addView(radioGroup)

        fun addSlider(title: String, minVal: Int, maxVal: Int, currentVal: Int, onChange: (Int) -> Unit) {
            val lbl = TextView(this).apply {
                text = "$title: ${currentVal}dp"
                setPadding(0, px(10), 0, px(2))
            }
            val sb = SeekBar(this).apply {
                max = maxVal - minVal
                progress = (currentVal - minVal).coerceIn(0, maxVal - minVal)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        val actual = minVal + progress
                        lbl.text = "$title: ${actual}dp"
                        if (fromUser) onChange(actual)
                    }
                    override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                    override fun onStopTrackingTouch(seekBar: SeekBar?) {}
                })
            }
            container.addView(lbl)
            container.addView(sb)
        }

        val maxYDp = ((resources.displayMetrics.heightPixels / dp).toInt() - 88).coerceAtLeast(120)
        val maxXDp = ((resources.displayMetrics.widthPixels / dp).toInt() / 2 - 70).coerceAtLeast(60)
        addSlider("Posisi Atas/Bawah (Y)", 4, maxYDp, island.getOffsetYDp()) { island.setOffsetYDp(it) }
        addSlider("Posisi Kiri/Kanan (X)", -maxXDp, maxXDp, island.getOffsetXDp()) { island.setOffsetXDp(it) }
        addSlider("Lebar Kapsul", 136, 260, island.getPillWidthDp()) { island.setPillWidthDp(it) }

        if (!Settings.canDrawOverlays(this)) {
            val permBtn = Button(this).apply {
                text = "Beri Izin Tampil di Atas Aplikasi Lain"
                setOnClickListener { openOverlayPermissionSettings() }
            }
            container.addView(permBtn)
        }

        val scroll = ScrollView(this).apply { addView(container) }

        AlertDialog.Builder(this)
            .setTitle("Pengaturan Dynamic Island")
            .setView(scroll)
            .setPositiveButton("Tampilkan Sekarang") { _, _ ->
                if (!Settings.canDrawOverlays(this)) {
                    openOverlayPermissionSettings()
                } else {
                    island.restoreAndShow()
                }
            }
            .setNeutralButton("Reset") { _, _ ->
                island.resetPreferences()
                Toast.makeText(this, "Posisi Dynamic Island direset", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Tutup", null)
            .show()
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
            MediaBridge.service?.getDynamicIsland()?.setAutoCutoutTopDp(lastAutoCutoutTopDp)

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
            MediaBridge.onWebIslandVisibilityChange = null
            stopService(Intent(this, BackgroundAudioService::class.java))
            webView.destroy()
        }
        super.onDestroy()
    }
}
