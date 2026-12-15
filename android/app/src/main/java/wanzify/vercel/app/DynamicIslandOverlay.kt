package wanzify.vercel.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin

class DynamicIslandOverlay(private val context: Context) {

    companion object {
        // v4 agar lebar lama (224dp) & offset lama otomatis terkalibrasi ulang
        private const val PREFS_NAME = "wanzify_dynamic_island_v4"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_MODE = "mode" // "always" | "background"
        private const val KEY_OFFSET_Y = "offset_y_dp"
        private const val KEY_OFFSET_X = "offset_x_dp"
        private const val KEY_PILL_WIDTH = "pill_width_dp"

        private val DEFAULT_ACCENT = Color.parseColor("#FF5E8A")
        private val PURE_BLACK = Color.parseColor("#000000")
        private val RIM_STROKE = Color.parseColor("#18FFFFFF")

        private const val PILL_HEIGHT_DP = 36
        private const val IDLE_WIDTH_DP = 126
        private const val MIN_ACTIVE_WIDTH_DP = 154
        private const val DEFAULT_ACTIVE_WIDTH_DP = 172
        private const val MAX_ACTIVE_WIDTH_DP = 184
    }

    /** Kurva pegas halus khas iOS */
    private class IosSpringInterpolator(
        private val damping: Float = 9.4f,
        private val frequency: Float = 9.2f
    ) : TimeInterpolator {
        override fun getInterpolation(input: Float): Float {
            if (input <= 0f) return 0f
            if (input >= 1f) return 1f
            return (1.0 - exp((-damping * input).toDouble()) * cos((frequency * input).toDouble())).toFloat()
        }
    }

    /** 5-Bar Audio Waveform 60fps yang bergerak mengikuti status pemutaran */
    private inner class AudioWaveformView(ctx: Context) : View(ctx) {
        private val barCount = 5
        private val heights = FloatArray(barCount) { 0.22f }
        private val phases = floatArrayOf(0.0f, 1.3f, 2.6f, 0.8f, 2.0f)
        private val speeds = floatArrayOf(6.8f, 8.4f, 7.2f, 9.1f, 6.2f)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = DEFAULT_ACCENT
        }
        private val rect = RectF()
        private var playing = false
        private var running = false
        private var startTimeNs = 0L

        private val frameCallback = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (!running || !isAttachedToWindow) {
                    running = false
                    return
                }
                if (startTimeNs == 0L) startTimeNs = frameTimeNanos
                val t = (frameTimeNanos - startTimeNs) / 1_000_000_000f

                var settled = true
                for (i in 0 until barCount) {
                    val target = if (playing) {
                        val w1 = sin((t * speeds[i] + phases[i]).toDouble()).toFloat()
                        val w2 = sin((t * (speeds[i] * 0.53f) + phases[i] * 1.7f).toDouble()).toFloat()
                        val norm = ((w1 * 0.65f + w2 * 0.35f) + 1f) * 0.5f
                        (0.24f + norm * 0.76f).coerceIn(0.22f, 1.0f)
                    } else {
                        when (i) {
                            1, 3 -> 0.28f
                            2 -> 0.36f
                            else -> 0.20f
                        }
                    }
                    heights[i] += (target - heights[i]) * 0.22f
                    if (abs(target - heights[i]) > 0.015f) {
                        settled = false
                    }
                }

                invalidate()

                if (playing || !settled) {
                    Choreographer.getInstance().postFrameCallback(this)
                } else {
                    running = false
                }
            }
        }

        fun setAccentColor(color: Int) {
            paint.color = color
            invalidate()
        }

        fun setPlaying(isNowPlaying: Boolean) {
            playing = isNowPlaying
            if (isAttachedToWindow && !running) {
                startLoop()
            } else if (!isNowPlaying) {
                invalidate()
            }
        }

        fun stop() {
            running = false
            Choreographer.getInstance().removeFrameCallback(frameCallback)
        }

        private fun startLoop() {
            if (running) return
            running = true
            Choreographer.getInstance().postFrameCallback(frameCallback)
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            if (playing) startLoop()
        }

        override fun onDetachedFromWindow() {
            stop()
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val gap = dpF(1.8f)
            val barWidth = ((w - gap * (barCount - 1)) / barCount).coerceAtLeast(2f)
            val radius = barWidth * 0.5f

            for (i in 0 until barCount) {
                val bh = (h * heights[i]).coerceAtLeast(barWidth)
                val left = i * (barWidth + gap)
                val top = (h - bh) * 0.5f
                rect.set(left, top, left + barWidth, top + bh)
                canvas.drawRoundRect(rect, radius, radius, paint)
            }
        }
    }

    /** Progress Bar horizontal tipis 60fps di bagian bawah dalam Dynamic Island compact */
    private inner class CompactProgressBarView(ctx: Context) : View(ctx) {
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#29FFFFFF")
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = DEFAULT_ACCENT
        }
        private val shimmerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        private val trackRect = RectF()
        private val fillRect = RectF()

        private var basePositionMs = 0L
        private var baseTimestampMs = SystemClock.elapsedRealtime()
        private var durationMs = 0L
        private var playing = false
        private var displayedRatio = 0f
        private var running = false

        private val frameCallback = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (!running || !isAttachedToWindow) {
                    running = false
                    return
                }

                val nowMs = SystemClock.elapsedRealtime()
                val livePos = if (playing) {
                    basePositionMs + (nowMs - baseTimestampMs).coerceAtLeast(0L)
                } else {
                    basePositionMs
                }

                val targetRatio = if (durationMs > 0L) {
                    (livePos.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                } else {
                    0f
                }

                val diff = targetRatio - displayedRatio
                if (abs(diff) < 0.0005f) {
                    displayedRatio = targetRatio
                } else {
                    displayedRatio += diff * 0.22f
                }

                invalidate()

                if (playing || abs(targetRatio - displayedRatio) >= 0.0005f) {
                    Choreographer.getInstance().postFrameCallback(this)
                } else {
                    running = false
                }
            }
        }

        fun setAccentColor(color: Int) {
            fillPaint.color = color
            invalidate()
        }

        fun syncState(posMs: Long, durMs: Long, isNowPlaying: Boolean) {
            basePositionMs = posMs.coerceAtLeast(0L)
            baseTimestampMs = SystemClock.elapsedRealtime()
            if (durMs > 0L) durationMs = durMs
            playing = isNowPlaying

            if (durationMs > 0L && displayedRatio == 0f && basePositionMs > 0L) {
                displayedRatio = (basePositionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
            }

            if (isAttachedToWindow && visibility == VISIBLE) {
                startLoop()
            } else {
                invalidate()
            }
        }

        fun stop() {
            running = false
            Choreographer.getInstance().removeFrameCallback(frameCallback)
        }

        private fun startLoop() {
            if (running) return
            running = true
            Choreographer.getInstance().postFrameCallback(frameCallback)
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            if (playing && visibility == VISIBLE) startLoop()
        }

        override fun onDetachedFromWindow() {
            stop()
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val barH = dpF(2.2f).coerceAtMost(h)
            val top = (h - barH) * 0.5f
            val bottom = top + barH
            val radius = barH * 0.5f

            trackRect.set(0f, top, w, bottom)
            canvas.drawRoundRect(trackRect, radius, radius, trackPaint)

            if (displayedRatio > 0.002f) {
                val fillW = max(barH, w * displayedRatio)
                fillRect.set(0f, top, fillW, bottom)
                canvas.drawRoundRect(fillRect, radius, radius, fillPaint)

                // Kilau lembut bergaya iOS saat musik aktif berjalan
                if (playing && fillW > dpF(10f)) {
                    val phase = (SystemClock.elapsedRealtime() % 2400L) / 2400f
                    val sweepSpan = max(dpF(24f), fillW * 0.36f)
                    val cx = -sweepSpan + (fillW + sweepSpan * 2f) * phase
                    shimmerPaint.shader = LinearGradient(
                        cx - sweepSpan * 0.5f,
                        top,
                        cx + sweepSpan * 0.5f,
                        top,
                        intArrayOf(
                            Color.TRANSPARENT,
                            Color.parseColor("#88FFFFFF"),
                            Color.TRANSPARENT
                        ),
                        floatArrayOf(0f, 0.5f, 1f),
                        Shader.TileMode.CLAMP
                    )
                    canvas.drawRoundRect(fillRect, radius, radius, shimmerPaint)
                }
            }
        }
    }

    /** Progress Bar tipis elegan gaya iOS untuk tampilan Expanded */
    private inner class IosProgressBarView(ctx: Context) : View(ctx) {
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#33FFFFFF")
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
        }
        private val trackRect = RectF()
        private val fillRect = RectF()

        var progressRatio: Float = 0f
            set(value) {
                field = value.coerceIn(0f, 1f)
                invalidate()
            }

        private var dragging = false
        var onScrubStart: (() -> Unit)? = null
        var onScrubChange: ((Float) -> Unit)? = null
        var onScrubEnd: ((Float) -> Unit)? = null

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            val usableW = (width - paddingLeft - paddingRight).coerceAtLeast(1)
            val ratio = ((event.x - paddingLeft) / usableW).coerceIn(0f, 1f)

            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    dragging = true
                    progressRatio = ratio
                    onScrubStart?.invoke()
                    onScrubChange?.invoke(ratio)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    progressRatio = ratio
                    onScrubChange?.invoke(ratio)
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragging = false
                    progressRatio = ratio
                    onScrubEnd?.invoke(ratio)
                    invalidate()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val left = paddingLeft.toFloat()
            val right = (width - paddingRight).toFloat()
            if (right <= left) return

            val barH = if (dragging) dpF(7f) else dpF(4.5f)
            val cy = height * 0.5f
            val top = cy - barH * 0.5f
            val bottom = cy + barH * 0.5f
            val radius = barH * 0.5f

            trackRect.set(left, top, right, bottom)
            canvas.drawRoundRect(trackRect, radius, radius, trackPaint)

            val fillRight = left + (right - left) * progressRatio
            if (fillRight > left + 1f) {
                fillRect.set(left, top, max(fillRight, left + barH), bottom)
                canvas.drawRoundRect(fillRect, radius, radius, fillPaint)
            }
        }
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var rootFrame: FrameLayout? = null
    private var islandShell: FrameLayout? = null
    private var shellBg: GradientDrawable? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var morphAnimator: ValueAnimator? = null
    private var widthAnimator: ValueAnimator? = null

    private var isAttached = false
    private var isExpanded = false
    private var showInlineSettings = false
    private var dismissedTemporarily = false
    private var hasActiveTrack = false
    private var isSeeking = false
    private var autoCutoutTopDp = 10

    private var currentTitle = "WANZIFY"
    private var currentArtist = "Siap memutar musik"
    private var currentArtwork: Bitmap? = null
    private var currentAccentColor = DEFAULT_ACCENT
    private var isPlaying = false
    private var isLiked = false
    private var currentPositionMs = 0L
    private var currentDurationMs = 0L

    // Layer Compact
    private var compactWrapper: FrameLayout? = null
    private var pillArtView: ImageView? = null
    private var pillIdleDot: View? = null
    private var pillTitleView: TextView? = null
    private var pillArtistView: TextView? = null
    private var pillWaveform: AudioWaveformView? = null
    private var compactProgressBar: CompactProgressBarView? = null

    // Layer Expanded
    private var expandedContent: LinearLayout? = null
    private var settingsPanel: LinearLayout? = null
    private var expArtView: ImageView? = null
    private var expTitleView: TextView? = null
    private var expArtistView: TextView? = null
    private var expWaveform: AudioWaveformView? = null
    private var expLikeBtn: ImageView? = null
    private var expPlayPauseBtn: ImageView? = null
    private var expProgressBar: IosProgressBarView? = null
    private var expPosText: TextView? = null
    private var expTotalText: TextView? = null

    // Pengaturan Cepat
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
                updateExpandedProgressOnly()
            }
            if (isAttached && isPlaying) {
                mainHandler.postDelayed(this, 1000L)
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
        autoCutoutTopDp = topDp.coerceIn(6, 48)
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

    /** Menghitung lebar kapsul medium yang proporsional dengan konten & ukuran layar */
    private fun computeAdaptivePillWidthDp(): Int {
        if (prefs.contains(KEY_PILL_WIDTH)) {
            return prefs.getInt(KEY_PILL_WIDTH, DEFAULT_ACTIVE_WIDTH_DP).coerceIn(136, 260)
        }
        val screenWidthDp = (context.resources.displayMetrics.widthPixels /
            context.resources.displayMetrics.density).toInt()
        val maxSafeForScreen = (screenWidthDp * 0.47f).toInt().coerceIn(158, MAX_ACTIVE_WIDTH_DP)

        if (!hasActiveTrack) {
            return IDLE_WIDTH_DP.coerceAtMost(maxSafeForScreen)
        }

        val effectiveChars = max(currentTitle.length, (currentArtist.length * 0.78f).toInt())
        val contentTarget = when {
            effectiveChars <= 9 -> MIN_ACTIVE_WIDTH_DP
            effectiveChars <= 14 -> 166
            effectiveChars <= 19 -> 176
            else -> MAX_ACTIVE_WIDTH_DP
        }
        return contentTarget.coerceIn(MIN_ACTIVE_WIDTH_DP, maxSafeForScreen)
    }

    fun getPillWidthDp(): Int = computeAdaptivePillWidthDp()

    fun setPillWidthDp(dpVal: Int) {
        prefs.edit().putInt(KEY_PILL_WIDTH, dpVal.coerceIn(136, 260)).apply()
        updateInlineSettingsLabels()
        if (!isExpanded) {
            animateCompactWidth(dp(getPillWidthDp()))
        }
        applyLayoutParams()
    }

    fun resetPreferences() {
        prefs.edit().clear().apply()
        dismissedTemporarily = false
        updateInlineSettingsLabels()
        if (!isExpanded) {
            animateCompactWidth(dp(getPillWidthDp()))
        }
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
        val nextTitle = title.ifBlank { "WANZIFY" }
        val nextArtist = artist.ifBlank { "WANZIFY" }
        val changed = nextTitle != currentTitle || nextArtist != currentArtist
        currentTitle = nextTitle
        currentArtist = nextArtist
        if (nextTitle.isNotBlank() && nextTitle != "WANZIFY") {
            hasActiveTrack = true
        }
        mainHandler.post {
            updateCompactVisibility()
            if (changed) {
                crossfadeText(pillTitleView, currentTitle)
                crossfadeText(pillArtistView, currentArtist)
                crossfadeText(expTitleView, currentTitle)
                crossfadeText(expArtistView, currentArtist)
                if (isAttached && !isExpanded) {
                    animateCompactWidth(dp(getPillWidthDp()))
                }
            } else {
                pillTitleView?.text = currentTitle
                pillArtistView?.text = currentArtist
                expTitleView?.text = currentTitle
                expArtistView?.text = currentArtist
            }
            syncVisibility()
        }
    }

    fun updateArtwork(bitmap: Bitmap?) {
        currentArtwork = bitmap
        currentAccentColor = extractAccentColor(bitmap)
        mainHandler.post {
            applyArtworkAnimated(pillArtView, bitmap)
            applyArtworkAnimated(expArtView, bitmap)
            val activeAccent = if (isPlaying) currentAccentColor else Color.parseColor("#8E8E93")
            pillWaveform?.setAccentColor(activeAccent)
            expWaveform?.setAccentColor(activeAccent)
            compactProgressBar?.setAccentColor(activeAccent)
        }
    }

    fun updatePlaybackState(playing: Boolean) {
        isPlaying = playing
        if (playing) hasActiveTrack = true
        mainHandler.post {
            updateCompactVisibility()
            updatePlayStateViews()
            if (isAttached && !isExpanded) {
                animateCompactWidth(dp(getPillWidthDp()))
            }
            syncVisibility()
            restartTimersAndAnimations()
        }
    }

    fun updatePosition(positionMs: Long, durationMs: Long) {
        if (!isSeeking) {
            currentPositionMs = positionMs.coerceAtLeast(0L)
            if (durationMs > 0L) currentDurationMs = durationMs
            mainHandler.post {
                updateExpandedProgressOnly()
                compactProgressBar?.syncState(currentPositionMs, currentDurationMs, isPlaying && !isExpanded)
            }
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

            val hideWebIsland = (shouldShow && inForeground) || !enabled || dismissedTemporarily
            MediaBridge.onWebIslandVisibilityChange?.invoke(hideWebIsland)

            if (shouldShow) {
                attachIfNeeded()
                applyLayoutParams()
                restartTimersAndAnimations()
            } else {
                isExpanded = false
                showInlineSettings = false
                detach()
            }
        }
    }

    private fun restartTimersAndAnimations() {
        mainHandler.removeCallbacks(progressTicker)
        val animateWave = isAttached && isPlaying && hasActiveTrack
        pillWaveform?.setPlaying(animateWave && !isExpanded)
        expWaveform?.setPlaying(animateWave && isExpanded)

        if (isAttached && !isExpanded && hasActiveTrack) {
            compactProgressBar?.syncState(currentPositionMs, currentDurationMs, isPlaying)
        } else {
            compactProgressBar?.stop()
        }

        if (isAttached && isPlaying) {
            mainHandler.postDelayed(progressTicker, 1000L)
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
            islandShell?.apply {
                alpha = 0f
                scaleX = 0.88f
                scaleY = 0.88f
                animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(260L)
                    .setInterpolator(IosSpringInterpolator())
                    .start()
            }
        } catch (_: Exception) {
            isAttached = false
        }
    }

    private fun detach() {
        mainHandler.removeCallbacks(progressTicker)
        morphAnimator?.cancel()
        morphAnimator = null
        widthAnimator?.cancel()
        widthAnimator = null
        pillWaveform?.stop()
        expWaveform?.stop()
        compactProgressBar?.stop()
        if (!isAttached) return
        try {
            rootFrame?.let { windowManager.removeView(it) }
        } catch (_: Exception) {
            // ignore
        }
        rootFrame = null
        islandShell = null
        shellBg = null
        layoutParams = null
        isAttached = false
    }

    fun destroy() {
        mainHandler.post { detach() }
    }

    private fun createLayoutParams(): WindowManager.LayoutParams {
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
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

    private fun expandedCardWidthPx(): Int {
        val screenWidth = context.resources.displayMetrics.widthPixels
        return minOf(screenWidth - dp(28), dp(354))
    }

    private fun animateCompactWidth(targetW: Int) {
        if (isExpanded || morphAnimator != null) return
        val shell = islandShell ?: return
        val startW = shell.layoutParams.width.takeIf { it > 0 } ?: shell.width
        if (startW <= 0 || abs(startW - targetW) < 2) {
            val lp = shell.layoutParams
            lp.width = targetW
            shell.layoutParams = lp
            return
        }
        widthAnimator?.cancel()
        widthAnimator = ValueAnimator.ofInt(startW, targetW).apply {
            duration = 280L
            interpolator = IosSpringInterpolator()
            addUpdateListener { va ->
                val lp = shell.layoutParams
                lp.width = va.animatedValue as Int
                shell.layoutParams = lp
                shell.invalidateOutline()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    widthAnimator = null
                }
            })
            start()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildRootView(): FrameLayout {
        val root = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            setOnTouchListener { _, ev ->
                if (ev.action == MotionEvent.ACTION_OUTSIDE && isExpanded) {
                    setExpanded(false)
                    true
                } else {
                    false
                }
            }
        }

        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(PURE_BLACK)
            cornerRadius = dpF(PILL_HEIGHT_DP * 0.5f)
            setStroke(dp(1), RIM_STROKE)
        }
        shellBg = bg

        val shell = FrameLayout(context).apply {
            background = bg
            elevation = dpF(12f)
            clipChildren = true
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    val r = shellBg?.cornerRadius ?: dpF(PILL_HEIGHT_DP * 0.5f)
                    outline.setRoundRect(0, 0, view.width, view.height, r)
                }
            }
            layoutParams = FrameLayout.LayoutParams(
                dp(getPillWidthDp()),
                dp(PILL_HEIGHT_DP)
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            }
        }
        islandShell = shell

        // ==================================================================
        // LAYER 1: COMPACT PILL (Cover | Judul + Artis | Waveform + Progress Bar)
        // ==================================================================
        val compactWrap = FrameLayout(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        val compactRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(7), dp(4), dp(10), dp(7))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        val pArt = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply {
                marginEnd = dp(7)
            }
            clipToRoundRect(6)
        }
        pillArtView = pArt

        val pIdleDot = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(7), dp(7)).apply {
                marginStart = dp(4)
                marginEnd = dp(7)
            }
            background = roundedRect(Color.parseColor("#52525B"), 4, Color.TRANSPARENT, 0)
            visibility = View.GONE
        }
        pillIdleDot = pIdleDot

        val pTextCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val pTitle = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }
        pillTitleView = pTitle

        val pArtist = TextView(context).apply {
            setTextColor(Color.parseColor("#9CA3AF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }
        pillArtistView = pArtist

        pTextCol.addView(pTitle)
        pTextCol.addView(pArtist)

        val pWave = AudioWaveformView(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(13)).apply {
                marginStart = dp(7)
            }
        }
        pillWaveform = pWave

        compactRow.addView(pArt)
        compactRow.addView(pIdleDot)
        compactRow.addView(pTextCol)
        compactRow.addView(pWave)

        // Bar progres horizontal tipis & dinamis di dalam bagian bawah kapsul (inset 18dp agar tidak terpotong)
        val cProgress = CompactProgressBarView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                dp(3),
                Gravity.BOTTOM
            ).apply {
                marginStart = dp(18)
                marginEnd = dp(18)
                bottomMargin = dp(3)
            }
        }
        compactProgressBar = cProgress

        compactWrap.addView(compactRow)
        compactWrap.addView(cProgress)

        var downX = 0f
        var downY = 0f
        compactWrap.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    shell.animate().scaleX(0.96f).scaleY(0.96f).setDuration(90L).start()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    shell.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
                    true
                }
                MotionEvent.ACTION_UP -> {
                    shell.animate().scaleX(1f).scaleY(1f).setDuration(140L).start()
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (dy < -dp(26)) {
                        dismissTemporarily()
                    } else if (abs(dx) < dp(18) && abs(dy) < dp(18)) {
                        if (!hasActiveTrack) {
                            showInlineSettings = true
                        }
                        setExpanded(true)
                    }
                    true
                }
                else -> false
            }
        }
        compactWrapper = compactWrap

        // ==================================================================
        // LAYER 2: EXPANDED VIEW (iOS Now Playing Dynamic Island)
        // ==================================================================
        val expanded = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(14))
            visibility = View.GONE
            alpha = 0f
            layoutParams = FrameLayout.LayoutParams(
                expandedCardWidthPx(),
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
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
            layoutParams = LinearLayout.LayoutParams(dp(52), dp(52)).apply {
                marginEnd = dp(12)
            }
            clipToRoundRect(13)
            setOnClickListener { openWanzifyApp() }
        }
        expArtView = eArt

        val metaCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { setExpanded(false) }
        }

        val eTitle = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        expTitleView = eTitle

        val eArtist = TextView(context).apply {
            setTextColor(Color.parseColor("#A1A1AA"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, 0)
        }
        expArtistView = eArtist

        metaCol.addView(eTitle)
        metaCol.addView(eArtist)

        val eWave = AudioWaveformView(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(16)).apply {
                marginStart = dp(10)
            }
            setOnClickListener { setExpanded(false) }
        }
        expWaveform = eWave

        topRow.addView(eArt)
        topRow.addView(metaCol)
        topRow.addView(eWave)

        val progressBar = IosProgressBarView(context).apply {
            setPadding(0, dp(6), 0, dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(22)
            ).apply {
                topMargin = dp(12)
            }
            onScrubStart = { isSeeking = true }
            onScrubChange = { ratio ->
                if (currentDurationMs > 0L) {
                    currentPositionMs = (currentDurationMs * ratio).toLong()
                    updateTimeLabelsOnly()
                }
            }
            onScrubEnd = { ratio ->
                isSeeking = false
                if (currentDurationMs > 0L) {
                    val target = (currentDurationMs * ratio).toLong()
                    currentPositionMs = target
                    updateExpandedProgressOnly()
                    compactProgressBar?.syncState(currentPositionMs, currentDurationMs, false)
                    MediaBridge.dispatchCommand("seekto", target)
                }
            }
        }
        expProgressBar = progressBar

        val timeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(8)
            }
        }

        val posTv = TextView(context).apply {
            setTextColor(Color.parseColor("#9CA3AF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            text = "0:00"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        expPosText = posTv

        val totalTv = TextView(context).apply {
            setTextColor(Color.parseColor("#9CA3AF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            gravity = Gravity.END
            text = "0:00"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        expTotalText = totalTv

        timeRow.addView(posTv)
        timeRow.addView(totalTv)

        val ctrlRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val btnLike = smallIconButton(R.drawable.ic_heart_outline, "Suka") {
            isLiked = !isLiked
            updateLikeView()
            MediaBridge.dispatchCommand("togglelike")
        }
        expLikeBtn = btnLike

        val centerCtrls = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val btnPrev = ImageView(context).apply {
            setImageResource(R.drawable.ic_skip_previous)
            setColorFilter(Color.WHITE)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            setOnClickListener {
                bounceView(this)
                MediaBridge.dispatchCommand("previoustrack")
            }
        }

        val btnPlayPause = ImageView(context).apply {
            setImageResource(R.drawable.ic_pause)
            setColorFilter(Color.WHITE)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = roundedRect(Color.parseColor("#24FFFFFF"), 25, Color.TRANSPARENT, 0)
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply {
                marginStart = dp(18)
                marginEnd = dp(18)
            }
            setOnClickListener {
                bounceView(this)
                val next = !isPlaying
                isPlaying = next
                updatePlayStateViews()
                restartTimersAndAnimations()
                MediaBridge.dispatchCommand(if (next) "play" else "pause")
            }
        }
        expPlayPauseBtn = btnPlayPause

        val btnNext = ImageView(context).apply {
            setImageResource(R.drawable.ic_skip_next)
            setColorFilter(Color.WHITE)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            setOnClickListener {
                bounceView(this)
                MediaBridge.dispatchCommand("nexttrack")
            }
        }

        centerCtrls.addView(btnPrev)
        centerCtrls.addView(btnPlayPause)
        centerCtrls.addView(btnNext)

        val rightTools = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val btnSettings = smallIconButton(R.drawable.ic_settings, "Atur") {
            showInlineSettings = !showInlineSettings
            settingsPanel?.visibility = if (showInlineSettings) View.VISIBLE else View.GONE
            updateInlineSettingsLabels()
            animateExpandedHeightChange()
        }
        val btnClose = smallIconButton(R.drawable.ic_close, "Hilangkan") {
            dismissTemporarily()
        }
        rightTools.addView(btnSettings)
        rightTools.addView(btnClose)

        ctrlRow.addView(btnLike)
        ctrlRow.addView(centerCtrls)
        ctrlRow.addView(rightTools)

        // Panel Pengaturan Cepat
        val settingsBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = roundedRect(Color.parseColor("#141418"), 18, Color.parseColor("#22FFFFFF"), 1)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(12)
            }
        }

        val yPair = buildStepperRow("Posisi Atas/Bawah", { setOffsetYDp(getOffsetYDp() - 2) }, { setOffsetYDp(getOffsetYDp() + 2) })
        valYText = yPair.second
        val xPair = buildStepperRow("Posisi Kiri/Kanan", { setOffsetXDp(getOffsetXDp() - 4) }, { setOffsetXDp(getOffsetXDp() + 4) })
        valXText = xPair.second
        val wPair = buildStepperRow("Lebar Kapsul", { setPillWidthDp(getPillWidthDp() - 8) }, { setPillWidthDp(getPillWidthDp() + 8) })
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
        expanded.addView(progressBar)
        expanded.addView(timeRow)
        expanded.addView(ctrlRow)
        expanded.addView(settingsBox)
        expandedContent = expanded

        shell.addView(compactWrap)
        shell.addView(expanded)
        root.addView(shell)
        return root
    }

    /** Animasi Morphing Halus Compact <-> Expanded dengan kurva Spring iOS */
    private fun setExpanded(expand: Boolean) {
        if (isExpanded == expand && morphAnimator == null) return
        val shell = islandShell ?: return
        val compact = compactWrapper ?: return
        val expanded = expandedContent ?: return
        val bg = shellBg ?: return
        val params = layoutParams ?: return
        val root = rootFrame ?: return

        isExpanded = expand
        if (!expand) showInlineSettings = false

        widthAnimator?.cancel()
        morphAnimator?.cancel()

        val startW = shell.width.takeIf { it > 0 } ?: dp(getPillWidthDp())
        val startH = shell.height.takeIf { it > 0 } ?: dp(PILL_HEIGHT_DP)
        val startR = bg.cornerRadius
        val startX = params.x

        val targetW: Int
        val targetH: Int
        val targetR: Float
        val targetX: Int

        if (expand) {
            settingsPanel?.visibility = if (showInlineSettings) View.VISIBLE else View.GONE
            targetW = expandedCardWidthPx()
            expanded.layoutParams = FrameLayout.LayoutParams(targetW, FrameLayout.LayoutParams.WRAP_CONTENT)
            expanded.measure(
                View.MeasureSpec.makeMeasureSpec(targetW, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            targetH = expanded.measuredHeight.coerceAtLeast(dp(166))
            targetR = dpF(32f)
            targetX = 0

            compact.animate().alpha(0f).scaleX(0.92f).scaleY(0.92f).setDuration(110L).withEndAction {
                if (isExpanded) compact.visibility = View.GONE
            }.start()

            expanded.visibility = View.VISIBLE
            expanded.alpha = 0f
            expanded.scaleX = 0.94f
            expanded.scaleY = 0.94f
            expanded.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setStartDelay(65L)
                .setDuration(230L)
                .start()
        } else {
            targetW = dp(getPillWidthDp())
            targetH = dp(PILL_HEIGHT_DP)
            targetR = dpF(PILL_HEIGHT_DP * 0.5f)
            targetX = dp(getOffsetXDp())

            expanded.animate().alpha(0f).scaleX(0.94f).scaleY(0.94f).setDuration(105L).withEndAction {
                if (!isExpanded) {
                    expanded.visibility = View.GONE
                    settingsPanel?.visibility = View.GONE
                }
            }.start()

            compact.visibility = View.VISIBLE
            compact.alpha = 0f
            compact.scaleX = 0.92f
            compact.scaleY = 0.92f
            compact.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setStartDelay(85L)
                .setDuration(200L)
                .start()
        }

        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (expand) 400L else 350L
            interpolator = IosSpringInterpolator()
            addUpdateListener { va ->
                val f = va.animatedValue as Float
                val curW = (startW + (targetW - startW) * f).toInt().coerceAtLeast(dp(80))
                val curH = (startH + (targetH - startH) * f).toInt().coerceAtLeast(dp(30))
                val curR = (startR + (targetR - startR) * f).coerceAtLeast(dpF(14f))
                val curX = (startX + (targetX - startX) * f).toInt()

                val lp = shell.layoutParams
                lp.width = curW
                lp.height = curH
                shell.layoutParams = lp

                bg.cornerRadius = curR
                shell.invalidateOutline()

                if (params.x != curX) {
                    params.x = curX
                    try {
                        windowManager.updateViewLayout(root, params)
                    } catch (_: Exception) {
                        // ignore
                    }
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    morphAnimator = null
                    updateAllViews()
                    restartTimersAndAnimations()
                }
            })
        }
        morphAnimator = animator
        animator.start()
    }

    private fun animateExpandedHeightChange() {
        if (!isExpanded) return
        val shell = islandShell ?: return
        val expanded = expandedContent ?: return
        val targetW = expandedCardWidthPx()
        expanded.measure(
            View.MeasureSpec.makeMeasureSpec(targetW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val startH = shell.height
        val targetH = expanded.measuredHeight.coerceAtLeast(dp(166))
        if (startH == targetH) return

        morphAnimator?.cancel()
        val animator = ValueAnimator.ofInt(startH, targetH).apply {
            duration = 260L
            interpolator = IosSpringInterpolator()
            addUpdateListener { va ->
                val lp = shell.layoutParams
                lp.height = va.animatedValue as Int
                shell.layoutParams = lp
                shell.invalidateOutline()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    morphAnimator = null
                }
            })
        }
        morphAnimator = animator
        animator.start()
    }

    private fun updateAllViews() {
        updateCompactVisibility()
        pillTitleView?.text = currentTitle
        pillArtistView?.text = currentArtist
        expTitleView?.text = currentTitle
        expArtistView?.text = currentArtist
        applyArtworkDirect(pillArtView, currentArtwork)
        applyArtworkDirect(expArtView, currentArtwork)
        updatePlayStateViews()
        updateLikeView()
        updateExpandedProgressOnly()
        compactProgressBar?.syncState(currentPositionMs, currentDurationMs, isPlaying && !isExpanded)
        updateInlineSettingsLabels()
    }

    private fun updateCompactVisibility() {
        val active = hasActiveTrack
        pillArtView?.visibility = if (active) View.VISIBLE else View.GONE
        pillIdleDot?.visibility = if (active) View.GONE else View.VISIBLE
        pillArtistView?.visibility = if (active && currentArtist.isNotBlank() && currentArtist != "WANZIFY") {
            View.VISIBLE
        } else {
            View.GONE
        }
        pillWaveform?.visibility = if (active) View.VISIBLE else View.GONE
        compactProgressBar?.visibility = if (active) View.VISIBLE else View.GONE
    }

    private fun updatePlayStateViews() {
        expPlayPauseBtn?.setImageResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        val artScale = if (isPlaying) 1.0f else 0.91f
        expArtView?.animate()?.scaleX(artScale)?.scaleY(artScale)?.setDuration(240L)?.start()
        val accent = if (isPlaying) currentAccentColor else Color.parseColor("#8E8E93")
        pillWaveform?.setAccentColor(accent)
        expWaveform?.setAccentColor(accent)
        compactProgressBar?.setAccentColor(accent)
    }

    private fun updateLikeView() {
        expLikeBtn?.setImageResource(if (isLiked) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline)
        expLikeBtn?.setColorFilter(if (isLiked) Color.parseColor("#FF4D6D") else Color.parseColor("#D4D4D8"))
    }

    private fun updateExpandedProgressOnly() {
        val ratio = if (currentDurationMs > 0L) {
            (currentPositionMs.toFloat() / currentDurationMs.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
        expProgressBar?.progressRatio = ratio
        updateTimeLabelsOnly()
    }

    private fun updateTimeLabelsOnly() {
        expPosText?.text = formatTime(currentPositionMs)
        expTotalText?.text = formatTime(currentDurationMs)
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
            if (active) Color.WHITE else Color.parseColor("#27272A"),
            12,
            Color.TRANSPARENT,
            0
        )
        tv.setTextColor(if (active) Color.BLACK else Color.WHITE)
    }

    private fun crossfadeText(tv: TextView?, newText: String) {
        tv ?: return
        tv.animate().alpha(0.35f).setDuration(90L).withEndAction {
            tv.text = newText
            tv.animate().alpha(1f).setDuration(150L).start()
        }.start()
    }

    private fun applyArtworkAnimated(view: ImageView?, bmp: Bitmap?) {
        view ?: return
        view.animate().alpha(0.4f).setDuration(90L).withEndAction {
            applyArtworkDirect(view, bmp)
            view.animate().alpha(1f).setDuration(180L).start()
        }.start()
    }

    private fun applyArtworkDirect(view: ImageView?, bmp: Bitmap?) {
        view ?: return
        if (bmp != null) {
            view.clearColorFilter()
            view.setImageBitmap(bmp)
        } else {
            view.setImageResource(R.drawable.ic_music_note)
            view.setColorFilter(Color.WHITE)
        }
    }

    private fun extractAccentColor(bitmap: Bitmap?): Int {
        if (bitmap == null) return DEFAULT_ACCENT
        return try {
            val tiny = Bitmap.createScaledBitmap(bitmap, 8, 8, true)
            var bestColor = DEFAULT_ACCENT
            var bestScore = -1f
            val hsv = FloatArray(3)
            for (y in 0 until tiny.height) {
                for (x in 0 until tiny.width) {
                    val px = tiny.getPixel(x, y)
                    Color.colorToHSV(px, hsv)
                    val score = hsv[1] * 0.7f + hsv[2] * 0.3f
                    if (hsv[1] > 0.25f && hsv[2] > 0.25f && score > bestScore) {
                        bestScore = score
                        bestColor = px
                    }
                }
            }
            if (tiny != bitmap) tiny.recycle()
            if (bestScore < 0f) return DEFAULT_ACCENT
            Color.colorToHSV(bestColor, hsv)
            hsv[1] = max(hsv[1], 0.55f).coerceAtMost(0.92f)
            hsv[2] = max(hsv[2], 0.90f).coerceAtMost(1.0f)
            Color.HSVToColor(hsv)
        } catch (_: Exception) {
            DEFAULT_ACCENT
        }
    }

    private fun bounceView(v: View) {
        v.animate().scaleX(0.84f).scaleY(0.84f).setDuration(80L).withEndAction {
            v.animate().scaleX(1f).scaleY(1f).setDuration(160L).setInterpolator(IosSpringInterpolator()).start()
        }.start()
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
            ).apply { bottomMargin = dp(6) }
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
            setPadding(dp(7), dp(7), dp(7), dp(7))
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply {
                marginStart = dp(2)
            }
            setOnClickListener {
                bounceView(this)
                onClick()
            }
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
                outline.setRoundRect(0, 0, view.width, view.height, dpF(radiusDp.toFloat()))
            }
        }
    }

    private fun roundedRect(fillColor: Int, radiusDp: Int, strokeColor: Int, strokeDp: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpF(radiusDp.toFloat())
            setColor(fillColor)
            if (strokeDp > 0) {
                setStroke(dp(strokeDp), strokeColor)
            }
        }
    }

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()
    private fun dpF(v: Float): Float = v * context.resources.displayMetrics.density
}
