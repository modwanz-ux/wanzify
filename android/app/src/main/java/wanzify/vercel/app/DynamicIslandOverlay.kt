package wanzify.vercel.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import kotlin.math.abs

class DynamicIslandOverlay(private val context: Context) {

    companion object {
        private const val PREFS_NAME = "wanzify_dynamic_island_v2"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_MODE = "mode" // "always" | "background"
        private const val KEY_OFFSET_Y = "offset_y_dp"
        private const val KEY_OFFSET_X = "offset_x_dp"
        private const val KEY_PILL_WIDTH = "pill_width_dp"

        private val ACCENT_PINK = Color.parseColor("#F47290")
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var rootFrame: FrameLayout? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var isAttached = false
    private var isExpanded = false
    private var showInlineSettings = false
    private var dismissedTemporarily = false
    private var hasActiveTrack = false
    private var isSeeking = false
    private var autoCutoutTopDp = 4
    private var eqStep = 0

    private var currentTitle = "WANZIFY"
    private var currentArtist = "Siap memutar musik"
    private var currentArtwork: Bitmap? = null
    private var isPlaying = false
    private var isLiked = false
    private var currentPositionMs = 0L
    private var currentDurationMs = 0L

    // View kapsul (collapsed)
    private var pillCard: FrameLayout? = null
    private var pillArtView: ImageView? = null
    private var pillIdleDot: View? = null
    private var pillTitleView: TextView? = null
    private var pillEqContainer: LinearLayout? = null
    private var pillEqBars: List<View> = emptyList()
    private var pillProgressTrack: View? = null
    private var pillProgressFill: View? = null

    // View kartu besar (expanded)
    private var expandedContainer: LinearLayout? = null
    private var settingsPanel: LinearLayout? = null
    private var expArtView: ImageView? = null
    private var expTitleView: TextView? = null
    private var expArtistView: TextView? = null
    private var expLikeBtn: ImageView? = null
    private var expPlayPauseBtn: ImageView? = null
    private var expSeekBar: SeekBar? = null
    private var expPosText: TextView? = null
    private var expRemText: TextView? = null

    // View kontrol pengaturan cepat
    private var valYText: TextView? = null
    private var valXText: TextView? = null
    private var valWText: TextView? = null
    private var modeBgBtn: TextView? = null
    private var modeAlwaysBtn: TextView? = null

    private val progressTicker = object : Runnable {
        override fun run() {
            if (isAttached && isPlaying && !isSeeking) {
                if (currentDurationMs > 0L) {
                    currentPositionMs = (currentPositionMs + 1000L).coerceAtMost(currentDurationMs)
                } else {
                    currentPositionMs += 1000L
                }
                updateProgressViews()
            }
            if (isAttached && isPlaying) {
                mainHandler.postDelayed(this, 1000L)
            }
        }
    }

    private val eqTicker = object : Runnable {
        override fun run() {
            if (isAttached && !isExpanded && isPlaying && hasActiveTrack) {
                val pattern = floatArrayOf(0.32f, 0.95f, 0.55f, 0.88f, 0.42f, 1.0f)
                pillEqBars.forEachIndexed { idx, bar ->
                    val target = pattern[(eqStep + idx * 2) % pattern.size]
                    bar.animate().scaleY(target).setDuration(140L).start()
                }
                eqStep = (eqStep + 1) % pattern.size
                mainHandler.postDelayed(this, 160L)
            }
        }
    }

    fun isEnabled(): Boolean = prefs.getBoolean(KEY_ENABLED, true)
    fun setEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLED, enabled).apply()
        if (enabled) dismissedTemporarily = false
        syncVisibility()
    }

    fun getMode(): String = prefs.getString(KEY_MODE, "always") ?: "always"
    fun setMode(mode: String) {
        prefs.edit().putString(KEY_MODE, mode).apply()
        updateInlineSettingsLabels()
        syncVisibility()
    }

    fun setAutoCutoutTopDp(topDp: Int) {
        autoCutoutTopDp = topDp.coerceIn(0, 60)
        if (!prefs.contains(KEY_OFFSET_Y)) {
            mainHandler.post {
                updateInlineSettingsLabels()
                applyLayoutParams()
            }
        }
    }

    fun getOffsetYDp(): Int =
        if (prefs.contains(KEY_OFFSET_Y)) prefs.getInt(KEY_OFFSET_Y, autoCutoutTopDp) else autoCutoutTopDp

    fun setOffsetYDp(dpVal: Int) {
        prefs.edit().putInt(KEY_OFFSET_Y, dpVal.coerceIn(0, 120)).apply()
        updateInlineSettingsLabels()
        applyLayoutParams()
    }

    fun getOffsetXDp(): Int = prefs.getInt(KEY_OFFSET_X, 0)
    fun setOffsetXDp(dpVal: Int) {
        prefs.edit().putInt(KEY_OFFSET_X, dpVal.coerceIn(-120, 120)).apply()
        updateInlineSettingsLabels()
        applyLayoutParams()
    }

    fun getPillWidthDp(): Int = prefs.getInt(KEY_PILL_WIDTH, 184)
    fun setPillWidthDp(dpVal: Int) {
        prefs.edit().putInt(KEY_PILL_WIDTH, dpVal.coerceIn(136, 320)).apply()
        pillCard?.layoutParams = FrameLayout.LayoutParams(dp(getPillWidthDp()), dp(34))
        updateInlineSettingsLabels()
        applyLayoutParams()
    }

    fun resetPreferences() {
        prefs.edit().clear().apply()
        dismissedTemporarily = false
        pillCard?.layoutParams = FrameLayout.LayoutParams(dp(getPillWidthDp()), dp(34))
        updateInlineSettingsLabels()
        applyLayoutParams()
        syncVisibility()
    }

    fun restoreAndShow() {
        dismissedTemporarily = false
        prefs.edit().putBoolean(KEY_ENABLED, true).apply()
        syncVisibility()
    }

    fun dismissTemporarily() {
        dismissedTemporarily = true
        isExpanded = false
        showInlineSettings = false
        detach()
        MediaBridge.onWebIslandVisibilityChange?.invoke(true)
        Toast.makeText(
            context,
            "Dynamic Island disembunyikan (tahan ikon ⚙️ di WANZIFY untuk memunculkan lagi)",
            Toast.LENGTH_SHORT
        ).show()
    }

    fun updateTrack(title: String, artist: String) {
        currentTitle = title.ifBlank { "WANZIFY" }
        currentArtist = artist.ifBlank { "WANZIFY" }
        if (title.isNotBlank() && title != "WANZIFY") {
            hasActiveTrack = true
        }
        mainHandler.post {
            updatePillModeViews()
            pillTitleView?.text = currentTitle
            expTitleView?.text = currentTitle
            expArtistView?.text = currentArtist
            syncVisibility()
        }
    }

    fun updateArtwork(bitmap: Bitmap?) {
        currentArtwork = bitmap
        mainHandler.post {
            applyArtwork(pillArtView, bitmap)
            applyArtwork(expArtView, bitmap)
        }
    }

    fun updatePlaybackState(playing: Boolean) {
        isPlaying = playing
        if (playing) hasActiveTrack = true
        mainHandler.post {
            updatePillModeViews()
            updatePlayStateViews()
            syncVisibility()
            restartAnimators()
        }
    }

    fun updatePosition(positionMs: Long, durationMs: Long) {
        if (!isSeeking) {
            currentPositionMs = positionMs.coerceAtLeast(0L)
            if (durationMs > 0L) currentDurationMs = durationMs
            mainHandler.post { updateProgressViews() }
        }
    }

    fun updateLiked(liked: Boolean) {
        isLiked = liked
        mainHandler.post { updateLikeView() }
    }

    fun syncVisibility() {
        mainHandler.post {
            val canDraw = Settings.canDrawOverlays(context)
            val enabled = isEnabled()
            val mode = getMode()
            val inForeground = MediaBridge.isAppInForeground

            val shouldShow = enabled &&
                canDraw &&
                !dismissedTemporarily &&
                (
                    (mode == "always" && (inForeground || hasActiveTrack)) ||
                        (mode == "background" && !inForeground && hasActiveTrack)
                    )

            // Sembunyikan versi web jika overlay native tampil di dalam aplikasi atau jika user sengaja mematikan/menghilangkan Dynamic Island
            val hideWebIsland = (shouldShow && inForeground) || !enabled || dismissedTemporarily
            MediaBridge.onWebIslandVisibilityChange?.invoke(hideWebIsland)

            if (shouldShow) {
                attachIfNeeded()
                applyLayoutParams()
                restartAnimators()
            } else {
                isExpanded = false
                showInlineSettings = false
                detach()
            }
        }
    }

    private fun restartAnimators() {
        mainHandler.removeCallbacks(progressTicker)
        mainHandler.removeCallbacks(eqTicker)
        if (isAttached && isPlaying) {
            mainHandler.postDelayed(progressTicker, 1000L)
            if (!isExpanded && hasActiveTrack) {
                mainHandler.post(eqTicker)
            }
        } else {
            pillEqBars.forEachIndexed { idx, bar ->
                val restScale = when (idx) {
                    0 -> 0.35f
                    1 -> 0.55f
                    else -> 0.42f
                }
                bar.animate().scaleY(restScale).setDuration(150L).start()
            }
        }
    }

    private fun attachIfNeeded() {
        if (isAttached) return
        val view = buildRootView()
        val params = createLayoutParams()
        try {
            windowManager.addView(view, params)
            rootFrame = view
            layoutParams = params
            isAttached = true
            updateAllViews()
        } catch (_: Exception) {
            isAttached = false
        }
    }

    private fun detach() {
        mainHandler.removeCallbacks(progressTicker)
        mainHandler.removeCallbacks(eqTicker)
        if (!isAttached) return
        try {
            rootFrame?.let { windowManager.removeView(it) }
        } catch (_: Exception) {
            // ignore
        }
        rootFrame = null
        layoutParams = null
        isAttached = false
    }

    fun destroy() {
        mainHandler.post { detach() }
    }

    private fun createLayoutParams(): WindowManager.LayoutParams {
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        )
        params.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        params.x = if (isExpanded) 0 else dp(getOffsetXDp())
        params.y = dp(getOffsetYDp())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            params.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        return params
    }

    private fun applyLayoutParams() {
        if (!isAttached) return
        val params = layoutParams ?: return
        val view = rootFrame ?: return
        params.x = if (isExpanded) 0 else dp(getOffsetXDp())
        params.y = dp(getOffsetYDp())
        try {
            windowManager.updateViewLayout(view, params)
        } catch (_: Exception) {
            // ignore
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildRootView(): FrameLayout {
        val root = FrameLayout(context)

        // === 1. KAPSUL KECIL (IDENTIK DENGAN DYNAMIC ISLAND WEB) ===
        val pCard = FrameLayout(context).apply {
            background = roundedRect(Color.parseColor("#F50A0A0E"), 18, Color.parseColor("#33FFFFFF"), 1)
            elevation = dp(10).toFloat()
            layoutParams = FrameLayout.LayoutParams(dp(getPillWidthDp()), dp(34))
            clipToRoundRect(18)
        }

        val pillRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(7), dp(4), dp(11), dp(5))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        val pArt = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply {
                marginEnd = dp(8)
            }
            clipToRoundRect(11)
        }
        pillArtView = pArt

        val pIdleDot = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply {
                marginStart = dp(4)
                marginEnd = dp(8)
            }
            background = roundedRect(Color.parseColor("#71717A"), 4, Color.TRANSPARENT, 0)
            visibility = View.GONE
        }
        pillIdleDot = pIdleDot

        val pTitle = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        pillTitleView = pTitle

        // Equalizer 3 garis merah muda seperti versi web
        val eqBox = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(13)
            ).apply {
                marginStart = dp(8)
            }
        }

        val bars = List(3) { idx ->
            View(context).apply {
                background = roundedRect(ACCENT_PINK, 2, Color.TRANSPARENT, 0)
                layoutParams = LinearLayout.LayoutParams(dp(2.5f), dp(12)).apply {
                    if (idx < 2) marginEnd = dp(2)
                }
                pivotY = dp(12).toFloat()
                scaleY = when (idx) {
                    0 -> 0.45f
                    1 -> 0.85f
                    else -> 0.6f
                }
            }
        }
        bars.forEach { eqBox.addView(it) }
        pillEqBars = bars
        pillEqContainer = eqBox

        pillRow.addView(pArt)
        pillRow.addView(pIdleDot)
        pillRow.addView(pTitle)
        pillRow.addView(eqBox)

        // Garis progres tipis di tepi bawah kapsul (identik dengan versi web)
        val progTrack = View(context).apply {
            setBackgroundColor(Color.parseColor("#1FFFFFFF"))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                dp(2),
                Gravity.BOTTOM
            ).apply {
                marginStart = dp(16)
                marginEnd = dp(16)
            }
        }
        pillProgressTrack = progTrack

        val progFill = View(context).apply {
            setBackgroundColor(ACCENT_PINK)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                dp(2),
                Gravity.BOTTOM or Gravity.START
            ).apply {
                marginStart = dp(16)
                marginEnd = dp(16)
            }
            pivotX = 0f
            scaleX = 0f
        }
        pillProgressFill = progFill

        pCard.addView(pillRow)
        pCard.addView(progTrack)
        pCard.addView(progFill)

        // Ketuk -> Membesar (jika ada lagu), Geser ke atas -> Hilangkan
        var downX = 0f
        var downY = 0f
        pCard.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (dy < -dp(26)) {
                        dismissTemporarily()
                    } else if (abs(dx) < dp(18) && abs(dy) < dp(18)) {
                        if (hasActiveTrack) {
                            setExpanded(true)
                        } else {
                            // Jika belum ada lagu, buka langsung panel pengaturan/buka app
                            setExpanded(true)
                            showInlineSettings = true
                            settingsPanel?.visibility = View.VISIBLE
                            updateInlineSettingsLabels()
                        }
                    }
                    true
                }
                else -> false
            }
        }
        pillCard = pCard

        // === 2. KARTU MEMBESAR (EXPANDED ISLAND MIRIP VERSI WEB) ===
        val screenWidth = context.resources.displayMetrics.widthPixels
        val cardWidth = minOf(screenWidth - dp(24), dp(356))

        val expanded = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(12))
            background = roundedRect(Color.parseColor("#F50B0B0F"), 28, Color.parseColor("#30FFFFFF"), 1)
            elevation = dp(16).toFloat()
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(cardWidth, FrameLayout.LayoutParams.WRAP_CONTENT)
        }

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val eArt = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46)).apply {
                marginEnd = dp(10)
            }
            clipToRoundRect(12)
            setOnClickListener { openWanzifyApp() }
        }
        expArtView = eArt

        val metaCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { openWanzifyApp() }
        }

        val eTitle = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        expTitleView = eTitle

        val eArtist = TextView(context).apply {
            setTextColor(Color.parseColor("#A1A1AA"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        expArtistView = eArtist

        metaCol.addView(eTitle)
        metaCol.addView(eArtist)

        val btnSettings = smallIconButton(R.drawable.ic_settings, "Atur") {
            showInlineSettings = !showInlineSettings
            settingsPanel?.visibility = if (showInlineSettings) View.VISIBLE else View.GONE
            updateInlineSettingsLabels()
        }
        val btnLike = smallIconButton(R.drawable.ic_heart_outline, "Suka") {
            isLiked = !isLiked
            updateLikeView()
            MediaBridge.dispatchCommand("togglelike")
        }
        expLikeBtn = btnLike

        val btnCollapse = smallIconButton(R.drawable.ic_chevron_up, "Kecilkan") {
            setExpanded(false)
        }
        val btnClose = smallIconButton(R.drawable.ic_close, "Hilangkan") {
            dismissTemporarily()
        }

        topRow.addView(eArt)
        topRow.addView(metaCol)
        topRow.addView(btnSettings)
        topRow.addView(btnLike)
        topRow.addView(btnCollapse)
        topRow.addView(btnClose)

        val seekBar = SeekBar(context).apply {
            max = 1000
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(10)
            }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser && currentDurationMs > 0L) {
                        currentPositionMs = (currentDurationMs * progress) / 1000L
                        updateTimeLabelsOnly()
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {
                    isSeeking = true
                }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    isSeeking = false
                    if (currentDurationMs > 0L) {
                        val target = (currentDurationMs * (sb?.progress ?: 0)) / 1000L
                        currentPositionMs = target
                        updateProgressViews()
                        MediaBridge.dispatchCommand("seekto", target)
                    }
                }
            })
        }
        expSeekBar = seekBar

        val timeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(2)
                bottomMargin = dp(6)
            }
        }
        val posTv = TextView(context).apply {
            setTextColor(Color.parseColor("#A1A1AA"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            text = "0:00"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        expPosText = posTv
        val remTv = TextView(context).apply {
            setTextColor(Color.parseColor("#A1A1AA"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            gravity = Gravity.END
            text = "-0:00"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        expRemText = remTv
        timeRow.addView(posTv)
        timeRow.addView(remTv)

        val ctrlRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val spacerLeft = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(1))
        }

        val centerCtrls = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val btnPrev = ImageView(context).apply {
            setImageResource(R.drawable.ic_skip_previous)
            setColorFilter(Color.WHITE)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
            setOnClickListener { MediaBridge.dispatchCommand("previoustrack") }
        }

        val btnPlayPause = ImageView(context).apply {
            setImageResource(R.drawable.ic_pause)
            setColorFilter(Color.parseColor("#09090B"))
            background = roundedRect(Color.WHITE, 24, Color.TRANSPARENT, 0)
            setPadding(dp(11), dp(11), dp(11), dp(11))
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46)).apply {
                marginStart = dp(18)
                marginEnd = dp(18)
            }
            setOnClickListener {
                val next = !isPlaying
                isPlaying = next
                updatePlayStateViews()
                restartAnimators()
                MediaBridge.dispatchCommand(if (next) "play" else "pause")
            }
        }
        expPlayPauseBtn = btnPlayPause

        val btnNext = ImageView(context).apply {
            setImageResource(R.drawable.ic_skip_next)
            setColorFilter(Color.WHITE)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
            setOnClickListener { MediaBridge.dispatchCommand("nexttrack") }
        }

        centerCtrls.addView(btnPrev)
        centerCtrls.addView(btnPlayPause)
        centerCtrls.addView(btnNext)

        val btnOpen = smallIconButton(R.drawable.ic_open_in_new, "Buka WANZIFY") {
            openWanzifyApp()
        }

        ctrlRow.addView(spacerLeft)
        ctrlRow.addView(centerCtrls)
        ctrlRow.addView(btnOpen)

        // === 3. PANEL PENGATURAN CEPAT ===
        val settingsBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = roundedRect(Color.parseColor("#18181B"), 16, Color.parseColor("#26FFFFFF"), 1)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(10)
            }
        }

        val yPair = buildStepperRow("Posisi Atas/Bawah", { setOffsetYDp(getOffsetYDp() - 2) }, { setOffsetYDp(getOffsetYDp() + 2) })
        valYText = yPair.second
        val xPair = buildStepperRow("Posisi Kiri/Kanan", { setOffsetXDp(getOffsetXDp() - 4) }, { setOffsetXDp(getOffsetXDp() + 4) })
        valXText = xPair.second
        val wPair = buildStepperRow("Lebar Kapsul", { setPillWidthDp(getPillWidthDp() - 12) }, { setPillWidthDp(getPillWidthDp() + 12) })
        valWText = wPair.second

        val modeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8)
            }
        }

        val btnModeAlways = chipButton("Selalu") { setMode("always") }
        modeAlwaysBtn = btnModeAlways
        val btnModeBg = chipButton("Latar Belakang") { setMode("background") }
        modeBgBtn = btnModeBg
        val btnDisable = chipButton("Matikan") {
            setEnabled(false)
            Toast.makeText(context, "Dynamic Island dimatikan", Toast.LENGTH_SHORT).show()
        }
        btnDisable.setTextColor(Color.parseColor("#F87171"))

        modeRow.addView(btnModeAlways)
        modeRow.addView(btnModeBg)
        modeRow.addView(btnDisable)

        settingsBox.addView(yPair.first)
        settingsBox.addView(xPair.first)
        settingsBox.addView(wPair.first)
        settingsBox.addView(modeRow)
        settingsPanel = settingsBox

        expanded.addView(topRow)
        expanded.addView(seekBar)
        expanded.addView(timeRow)
        expanded.addView(ctrlRow)
        expanded.addView(settingsBox)
        expandedContainer = expanded

        root.addView(pCard)
        root.addView(expanded)
        return root
    }

    private fun setExpanded(expand: Boolean) {
        isExpanded = expand
        if (!expand) showInlineSettings = false
        pillCard?.visibility = if (expand) View.GONE else View.VISIBLE
        expandedContainer?.visibility = if (expand) View.VISIBLE else View.GONE
        settingsPanel?.visibility = if (expand && showInlineSettings) View.VISIBLE else View.GONE
        applyLayoutParams()
        updateAllViews()
        restartAnimators()
    }

    private fun updateAllViews() {
        updatePillModeViews()
        pillTitleView?.text = currentTitle
        expTitleView?.text = currentTitle
        expArtistView?.text = currentArtist
        applyArtwork(pillArtView, currentArtwork)
        applyArtwork(expArtView, currentArtwork)
        updatePlayStateViews()
        updateLikeView()
        updateProgressViews()
        updateInlineSettingsLabels()
    }

    private fun updatePillModeViews() {
        val active = hasActiveTrack
        pillArtView?.visibility = if (active) View.VISIBLE else View.GONE
        pillIdleDot?.visibility = if (active) View.GONE else View.VISIBLE
        pillEqContainer?.visibility = if (active) View.VISIBLE else View.GONE
        pillProgressTrack?.visibility = if (active) View.VISIBLE else View.GONE
        pillProgressFill?.visibility = if (active) View.VISIBLE else View.GONE
    }

    private fun updatePlayStateViews() {
        val barColor = if (isPlaying) ACCENT_PINK else Color.parseColor("#71717A")
        pillEqBars.forEach { bar ->
            bar.background = roundedRect(barColor, 2, Color.TRANSPARENT, 0)
        }
        expPlayPauseBtn?.setImageResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
    }

    private fun updateLikeView() {
        expLikeBtn?.setImageResource(if (isLiked) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline)
        expLikeBtn?.setColorFilter(if (isLiked) Color.parseColor("#F43F5E") else Color.WHITE)
    }

    private fun updateProgressViews() {
        val ratio = if (currentDurationMs > 0L) {
            (currentPositionMs.toFloat() / currentDurationMs.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
        pillProgressFill?.scaleX = ratio
        expSeekBar?.progress = (ratio * 1000f).toInt().coerceIn(0, 1000)
        updateTimeLabelsOnly()
    }

    private fun updateTimeLabelsOnly() {
        expPosText?.text = formatTime(currentPositionMs)
        val rem = (currentDurationMs - currentPositionMs).coerceAtLeast(0L)
        expRemText?.text = "-${formatTime(rem)}"
    }

    private fun updateInlineSettingsLabels() {
        valYText?.text = "${getOffsetYDp()}dp"
        valXText?.text = "${getOffsetXDp()}dp"
        valWText?.text = "${getPillWidthDp()}dp"

        val mode = getMode()
        styleModeChip(modeAlwaysBtn, mode == "always")
        styleModeChip(modeBgBtn, mode == "background")
    }

    private fun styleModeChip(tv: TextView?, active: Boolean) {
        tv ?: return
        tv.background = roundedRect(
            if (active) ACCENT_PINK else Color.parseColor("#27272A"),
            12,
            Color.TRANSPARENT,
            0
        )
        tv.setTextColor(if (active) Color.parseColor("#09090B") else Color.WHITE)
    }

    private fun buildStepperRow(
        label: String,
        onMinus: () -> Unit,
        onPlus: () -> Unit
    ): Pair<LinearLayout, TextView> {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(6)
            }
        }

        val lbl = TextView(context).apply {
            text = label
            setTextColor(Color.parseColor("#E4E4E7"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val minus = stepperBtn("-") { onMinus() }
        val valueTv = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(48), LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        val plus = stepperBtn("+") { onPlus() }

        row.addView(lbl)
        row.addView(minus)
        row.addView(valueTv)
        row.addView(plus)
        return Pair(row, valueTv)
    }

    private fun stepperBtn(symbol: String, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = symbol
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = roundedRect(Color.parseColor("#27272A"), 10, Color.TRANSPARENT, 0)
            layoutParams = LinearLayout.LayoutParams(dp(30), dp(28))
            setOnClickListener { onClick() }
        }
    }

    private fun chipButton(textStr: String, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = textStr
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(7), dp(8), dp(7))
            background = roundedRect(Color.parseColor("#27272A"), 12, Color.TRANSPARENT, 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(4)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun smallIconButton(iconRes: Int, desc: String, onClick: () -> Unit): ImageView {
        return ImageView(context).apply {
            setImageResource(iconRes)
            contentDescription = desc
            setColorFilter(Color.parseColor("#D4D4D8"))
            setPadding(dp(6), dp(6), dp(6), dp(6))
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32)).apply {
                marginStart = dp(2)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun applyArtwork(view: ImageView?, bmp: Bitmap?) {
        view ?: return
        if (bmp != null) {
            view.clearColorFilter()
            view.setImageBitmap(bmp)
        } else {
            view.setImageResource(R.drawable.ic_music_note)
            view.setColorFilter(Color.WHITE)
        }
    }

    private fun openWanzifyApp() {
        setExpanded(false)
        try {
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            }
            context.startActivity(intent)
        } catch (_: Exception) {
            // ignore
        }
    }

    private fun formatTime(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val min = totalSec / 60L
        val sec = totalSec % 60L
        return String.format(Locale.US, "%d:%02d", min, sec)
    }

    private fun View.clipToRoundRect(radiusDp: Int) {
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, dp(radiusDp).toFloat())
            }
        }
    }

    private fun roundedRect(fillColor: Int, radiusDp: Int, strokeColor: Int, strokeDp: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(fillColor)
            if (strokeDp > 0) {
                setStroke(dp(strokeDp), strokeColor)
            }
        }
    }

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()
    private fun dp(v: Float): Int = (v * context.resources.displayMetrics.density).toInt()
}
