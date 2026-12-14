package com.wanzify.msc

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var webView: BackgroundWebView
    private var cutoutVarsJs: String = ""

    private val visibilityOverrideJs = """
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
        })();
    """.trimIndent()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdgeCutout()
        requestNotificationPermissionIfNeeded()
        startBackgroundService()

        webView = BackgroundWebView(this).apply {
            setBackgroundColor(Color.parseColor("#09090B"))
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                cacheMode = WebSettings.LOAD_DEFAULT
                userAgentString = userAgentString.replace("; wv", "")
            }

            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    view?.evaluateJavascript(visibilityOverrideJs, null)
                    if (cutoutVarsJs.isNotEmpty()) {
                        view?.evaluateJavascript(cutoutVarsJs, null)
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    view?.evaluateJavascript(visibilityOverrideJs, null)
                    if (cutoutVarsJs.isNotEmpty()) {
                        view?.evaluateJavascript(cutoutVarsJs, null)
                    }
                }
            }
        }

        setContentView(webView)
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
        ViewCompat.setOnApplyWindowInsetsListener(webView) { _, insets ->
            val density = resources.displayMetrics.density.coerceAtLeast(1f)
            val statusBarTopPx = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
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

            val finalSafeTop = maxOf(safeTopDp, islandTopDp + islandMinHeightDp + 4f)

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
        ViewCompat.requestApplyInsets(webView)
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
            stopService(Intent(this, BackgroundAudioService::class.java))
            webView.destroy()
        }
        super.onDestroy()
    }
}
