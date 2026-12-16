package wanzify.vercel.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import org.json.JSONArray
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin

class DynamicIslandOverlay(private val context: Context) {

    data class LyricEntry(val timeMs: Long, val text: String)

    companion object {
        private const val PREFS_NAME = "wanzify_dynamic_island_v5"
        private const val LYRICS_CACHE_PREFS = "wanzify_synced_lyrics_cache_v3"
        private const val MAX_CACHED_TRACKS = 50

        private const val KEY_ENABLED = "enabled"
        private const val KEY_MODE = "mode" // "always" | "background"
        private const val KEY_OFFSET_Y = "offset_y_dp"
        private const val KEY_OFFSET_X = "offset_x_dp"

        private const val KEY_SHOW_COVER = "show_cover"
        private const val KEY_TEXT_MODE = "text_mode" // "none" | "title" | "lyrics"
        private const val KEY_SHOW_EQ = "show_equalizer"
        private const val KEY_EQ_SHAPE = "eq_shape" // "bars" | "wave" | "dots"
        private const val KEY_PILL_WIDTH = "pill_width_dp"
        private const val KEY_PILL_HEIGHT = "pill_height_dp"
        private const val KEY_CORNER_RADIUS = "corner_radius_dp"
        private const val KEY_MERGE_TOP = "merge_top"
        private const val KEY_LYRIC_GAP_MODE = "lyric_gap_mode" // "off" | "auto" | "manual"
        private const val KEY_LYRIC_GAP_WIDTH = "lyric_gap_width_dp"

        private val DEFAULT_ACCENT = Color.parseColor("#FF5E8A")
        private val PURE_BLACK = Color.parseColor("#000000")
        private val RIM_STROKE = Color.parseColor("#18FFFFFF")
        private val MUTED_LYRIC_COLOR = Color.parseColor("#8E8E93")
        private val KARAOKE_DIM_COLOR = Color.parseColor("#6EFFFFFF")

        private const val DEFAULT_PILL_WIDTH_DP = 180
        private const val DEFAULT_PILL_HEIGHT_DP = 36
        private const val IDLE_WIDTH_DP = 126

        private const val DOUBLE_TAP_WINDOW_MS = 230L
        private const val WAVEFORM_FRAME_INTERVAL_NS = 41_000_000L // ~24fps
        private const val KARAOKE_FRAME_INTERVAL_NS = 33_000_000L  // ~30fps
        private const val COMPACT_PROGRESS_INTERVAL_MS = 250L
        private const val AUDIO_LOOKAHEAD_MS = 90L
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

    /**
     * Tampilan Lirik Karaoke Adaptif (Lagu Lambat & Cepat):
     * - Kecepatan transisi & scroll otomatis menyesuaikan durasi tiap baris
     * - Sapuan progresif kiri-ke-kanan bebas jitter dengan dukungan playbackRate
     */
    private inner class KaraokeLyricView(ctx: Context) : View(ctx) {
        private val featherPx = dpF(14f)
        private val fadeEdgeW = dpF(14f)
        private val slideTravelPx = dpF(7.5f)

        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP,
                11.5f,
                ctx.resources.displayMetrics
            )
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }

        private val outgoingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = textPaint.textSize
            typeface = textPaint.typeface
        }

        private val sweepGradient = LinearGradient(
            -featherPx, 0f, featherPx, 0f,
            Color.WHITE, KARAOKE_DIM_COLOR,
            Shader.TileMode.CLAMP
        )
        private val shaderMatrix = Matrix()

        private val leftFadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rightFadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var lastFadeW = -1

        private var currentText = ""
        private var currentTextWidth = 0f
        private var outgoingText = ""
        private var outgoingScroll = 0f
        private var isStatusText = false

        private var lineStartMs = 0L
        private var lineEndMs = 3500L
        private var anchorPosMs = 0L
        private var anchorElapsedMs = SystemClock.elapsedRealtime()
        private var playbackRate = 1.0f
        private var playing = false

        private var sliceStart = 0f
        private var sliceEnd = 1f

        private var currentScroll = 0f
        private var peakProgress = 0f
        private var transitionProgress = 1f
        private var transitionStartMs = 0L
        private var transitionDurationMs = 190L

        private var running = false
        private var lastFrameNs = 0L

        private val frameCallback = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (!running || !isAttachedToWindow || visibility != VISIBLE) {
                    running = false
                    return
                }
                if (lastFrameNs != 0L && (frameTimeNanos - lastFrameNs) < KARAOKE_FRAME_INTERVAL_NS) {
                    Choreographer.getInstance().postFrameCallback(this)
                    return
                }
                lastFrameNs = frameTimeNanos

                val nowMs = SystemClock.elapsedRealtime()
                if (transitionProgress < 1f) {
                    transitionProgress = ((nowMs - transitionStartMs).toFloat() / transitionDurationMs.toFloat())
                        .coerceIn(0f, 1f)
                    if (transitionProgress >= 1f) {
                        outgoingText = ""
                    }
                }

                invalidate()

                val needMoreFrames = (playing && !isStatusText && currentText.isNotEmpty()) || transitionProgress < 1f
                if (needMoreFrames) {
                    Choreographer.getInstance().postFrameCallback(this)
                } else {
                    running = false
                }
            }
        }

        fun setTextSizeSp(sp: Float) {
            val pxSize = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP,
                sp,
                resources.displayMetrics
            )
            if (abs(textPaint.textSize - pxSize) > 0.5f) {
                textPaint.textSize = pxSize
                outgoingPaint.textSize = pxSize
                currentTextWidth = if (currentText.isNotEmpty()) textPaint.measureText(currentText) else 0f
                invalidate()
            }
        }

        fun setProgressSlice(start: Float, end: Float) {
            sliceStart = start.coerceIn(0f, 0.99f)
            sliceEnd = end.coerceIn(sliceStart + 0.01f, 1f)
            invalidate()
        }

        fun resetProgressFloor() {
            peakProgress = 0f
            currentScroll = 0f
            invalidate()
        }

        fun setLine(
            text: String,
            startMs: Long,
            endMs: Long,
            status: Boolean,
            animate: Boolean
        ) {
            val changed = (text != currentText)
            lineStartMs = startMs
            lineEndMs = endMs.coerceAtLeast(startMs + 220L)
            isStatusText = status

            // Transisi adaptif: cepat & tajam untuk rap/upbeat, halus untuk lagu lambat
            val spanMs = (lineEndMs - lineStartMs).coerceAtLeast(220L)
            transitionDurationMs = (spanMs * 0.24f).toLong().coerceIn(85L, 210L)

            if (changed) {
                if (animate && currentText.isNotEmpty() && text.isNotEmpty()) {
                    outgoingText = currentText
                    outgoingScroll = currentScroll
                    transitionProgress = 0f
                    transitionStartMs = SystemClock.elapsedRealtime()
                } else {
                    outgoingText = ""
                    transitionProgress = 1f
                }
                currentText = text
                currentTextWidth = if (text.isNotEmpty()) textPaint.measureText(text) else 0f
                currentScroll = 0f
                peakProgress = 0f
            }

            if (isAttachedToWindow && visibility == VISIBLE && ((playing && !isStatusText) || transitionProgress < 1f)) {
                startLoop()
            } else {
                invalidate()
            }
        }

        fun syncPlayback(
            livePosMs: Long,
            isNowPlaying: Boolean,
            rate: Float = 1.0f,
            forceSeek: Boolean = false
        ) {
            val clamped = livePosMs.coerceAtLeast(0L)
            playbackRate = rate.coerceIn(0.25f, 3.0f)

            if (forceSeek) {
                peakProgress = 0f
                currentScroll = 0f
                anchorPosMs = clamped
                anchorElapsedMs = SystemClock.elapsedRealtime()
            } else {
                val curLive = if (playing) {
                    anchorPosMs + ((SystemClock.elapsedRealtime() - anchorElapsedMs).coerceAtLeast(0L) * playbackRate).toLong()
                } else {
                    anchorPosMs
                }
                if (isNowPlaying && playing && clamped < curLive && (curLive - clamped) < 1200L) {
                    anchorPosMs = curLive
                } else {
                    if (clamped + 1200L < curLive) {
                        peakProgress = 0f
                        currentScroll = 0f
                    }
                    anchorPosMs = clamped
                }
                anchorElapsedMs = SystemClock.elapsedRealtime()
            }

            playing = isNowPlaying
            if (isAttachedToWindow && visibility == VISIBLE && ((playing && !isStatusText && currentText.isNotEmpty()) || transitionProgress < 1f)) {
                startLoop()
            } else {
                invalidate()
            }
        }

        fun stop() {
            running = false
            lastFrameNs = 0L
            Choreographer.getInstance().removeFrameCallback(frameCallback)
        }

        private fun startLoop() {
            if (running) return
            running = true
            lastFrameNs = 0L
            Choreographer.getInstance().postFrameCallback(frameCallback)
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            if (visibility == VISIBLE && ((playing && !isStatusText && currentText.isNotEmpty()) || transitionProgress < 1f)) {
                startLoop()
            }
        }

        override fun onDetachedFromWindow() {
            stop()
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            if (lastFadeW != width) {
                lastFadeW = width
                leftFadePaint.shader = LinearGradient(
                    0f, 0f, fadeEdgeW, 0f,
                    PURE_BLACK, Color.TRANSPARENT,
                    Shader.TileMode.CLAMP
                )
                rightFadePaint.shader = LinearGradient(
                    w - fadeEdgeW, 0f, w, 0f,
                    Color.TRANSPARENT, PURE_BLACK,
                    Shader.TileMode.CLAMP
                )
            }

            val fm = textPaint.fontMetrics
            val baseY = h * 0.5f - (fm.ascent + fm.descent) * 0.5f

            val t = transitionProgress.coerceIn(0f, 1f)
            val inv = 1f - t
            val ease = 1f - inv * inv * inv

            // 1. Baris lama meluncur naik & memudar
            if (outgoingText.isNotEmpty() && t < 1f) {
                outgoingPaint.shader = null
                outgoingPaint.color = Color.WHITE
                outgoingPaint.alpha = ((1f - ease) * 200f).toInt().coerceIn(0, 255)
                canvas.save()
                canvas.translate(-outgoingScroll, -slideTravelPx * ease)
                canvas.drawText(outgoingText, 0f, baseY, outgoingPaint)
                canvas.restore()
            }

            if (currentText.isEmpty()) return

            // 2. Hitung progres karaoke & scroll adaptif sesuai tempo baris
            val liveMs = if (playing) {
                anchorPosMs + ((SystemClock.elapsedRealtime() - anchorElapsedMs).coerceAtLeast(0L) * playbackRate).toLong()
            } else {
                anchorPosMs
            }

            val span = (lineEndMs - lineStartMs).coerceAtLeast(220L).toFloat()
            val rawProgress = ((liveMs - lineStartMs).toFloat() / span).coerceIn(0f, 1f)
            if (playing) {
                if (rawProgress > peakProgress) peakProgress = rawProgress
            } else {
                peakProgress = rawProgress
            }
            val effectiveRaw = if (playing) peakProgress else rawProgress
            val sliceSpan = (sliceEnd - sliceStart).coerceAtLeast(0.01f)
            val progress = ((effectiveRaw - sliceStart) / sliceSpan).coerceIn(0f, 1f)

            val maxScroll = (currentTextWidth - w).coerceAtLeast(0f)
            val highlightX = -featherPx + (currentTextWidth + featherPx * 2f) * progress

            if (maxScroll > 1f && !isStatusText) {
                // Lagu cepat: fokus lebih ke kiri & respons scroll lebih sigap agar teks depan terlihat
                val focusRatio = if (span < 1800f) 0.34f else 0.44f
                val scrollLerp = when {
                    span < 1600f -> 0.42f
                    span < 3500f -> 0.26f
                    else -> 0.15f
                }
                val targetScroll = (highlightX - w * focusRatio).coerceIn(0f, maxScroll)
                if (!playing || targetScroll >= currentScroll) {
                    currentScroll += (targetScroll - currentScroll) * scrollLerp
                }
            } else {
                currentScroll = 0f
            }

            // 3. Gambar baris aktif dengan shader sapuan kiri-ke-kanan
            val incomingAlpha = (ease * 255f).toInt().coerceIn(0, 255)
            val incomingOffsetY = slideTravelPx * (1f - ease)

            if (isStatusText) {
                textPaint.shader = null
                textPaint.color = MUTED_LYRIC_COLOR
                textPaint.alpha = incomingAlpha
            } else {
                shaderMatrix.setTranslate(highlightX, 0f)
                sweepGradient.setLocalMatrix(shaderMatrix)
                textPaint.shader = sweepGradient
                textPaint.alpha = incomingAlpha
            }

            canvas.save()
            canvas.translate(-currentScroll, incomingOffsetY)
            canvas.drawText(currentText, 0f, baseY, textPaint)
            canvas.restore()

            // 4. Edge fade lembut saat teks panjang menggulir
            if (currentScroll > 1f) {
                canvas.drawRect(0f, 0f, fadeEdgeW, h, leftFadePaint)
            }
            if (maxScroll > 1f && currentScroll < maxScroll - 1f) {
                canvas.drawRect(w - fadeEdgeW, 0f, w, h, rightFadePaint)
            }
        }
    }

    /** Equalizer Multi-Bentuk (Batang | Gelombang | Titik) 24fps hemat CPU */
    class AudioWaveformView(ctx: Context) : View(ctx) {
        private val density = ctx.resources.displayMetrics.density
        private val barCount = 5
        private val heights = FloatArray(barCount) { 0.28f }
        private val phases = floatArrayOf(0.0f, 1.3f, 2.6f, 0.8f, 2.0f)
        private val speeds = floatArrayOf(6.6f, 8.2f, 7.0f, 8.8f, 6.0f)

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = DEFAULT_ACCENT
        }
        private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = 2f * density
            color = DEFAULT_ACCENT
        }
        private val rect = RectF()
        private val wavePath = Path()

        private var shapeMode: String = "bars"
        private var playing = false
        private var running = false
        private var startTimeNs = 0L
        private var lastDrawNs = 0L

        private val frameCallback = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (!running || !isAttachedToWindow || visibility != VISIBLE) {
                    running = false
                    return
                }
                if (lastDrawNs != 0L && (frameTimeNanos - lastDrawNs) < WAVEFORM_FRAME_INTERVAL_NS) {
                    Choreographer.getInstance().postFrameCallback(this)
                    return
                }
                lastDrawNs = frameTimeNanos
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
                            1, 3 -> 0.30f
                            2 -> 0.42f
                            else -> 0.22f
                        }
                    }
                    heights[i] += (target - heights[i]) * 0.32f
                    if (abs(target - heights[i]) > 0.02f) settled = false
                }

                invalidate()

                if (playing || !settled) {
                    Choreographer.getInstance().postFrameCallback(this)
                } else {
                    running = false
                }
            }
        }

        fun setShape(shape: String) {
            if (shapeMode != shape) {
                shapeMode = shape
                invalidate()
            }
        }

        fun setAccentColor(color: Int) {
            if (fillPaint.color != color) {
                fillPaint.color = color
                wavePaint.color = color
                invalidate()
            }
        }

        fun setPlaying(isNowPlaying: Boolean) {
            if (playing == isNowPlaying && running == isNowPlaying) return
            playing = isNowPlaying
            if (isAttachedToWindow && visibility == VISIBLE && !running) {
                startLoop()
            } else if (!isNowPlaying) {
                invalidate()
            }
        }

        fun stop() {
            running = false
            lastDrawNs = 0L
            Choreographer.getInstance().removeFrameCallback(frameCallback)
        }

        private fun startLoop() {
            if (running) return
            running = true
            lastDrawNs = 0L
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
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            when (shapeMode) {
                "wave" -> {
                    wavePath.reset()
                    val pad = 1.5f * density
                    val usableW = (w - pad * 2f).coerceAtLeast(4f)
                    val midY = h * 0.5f
                    val amp = (h * 0.34f) * (if (playing) heights[2].coerceAtLeast(0.45f) else 0.35f)
                    val phaseShift = if (playing) ((SystemClock.elapsedRealtime() % 1200L) / 1200f) * (2f * PI.toFloat()) else 0.6f
                    val steps = 20
                    for (s in 0..steps) {
                        val f = s.toFloat() / steps.toFloat()
                        val x = pad + usableW * f
                        val envelope = sin((f * PI).toDouble()).toFloat()
                        val y = midY - sin((f * 3.2f * PI + phaseShift).toDouble()).toFloat() * amp * envelope
                        if (s == 0) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
                    }
                    canvas.drawPath(wavePath, wavePaint)
                }
                "dots" -> {
                    val dotCount = 4
                    val gap = 2.4f * density
                    val dotR = (((w - gap * (dotCount - 1)) / dotCount) * 0.45f).coerceIn(1.6f * density, 2.6f * density)
                    val totalW = dotCount * dotR * 2f + (dotCount - 1) * gap
                    val startX = (w - totalW) * 0.5f + dotR
                    val maxTravel = (h * 0.26f)
                    for (i in 0 until dotCount) {
                        val norm = (heights[i] - 0.22f) / 0.78f
                        val offsetY = if (playing) (0.5f - norm) * maxTravel * 2f else 0f
                        val cx = startX + i * (dotR * 2f + gap)
                        canvas.drawCircle(cx, h * 0.5f + offsetY, dotR, fillPaint)
                    }
                }
                else -> {
                    val gap = 1.8f * density
                    val barWidth = ((w - gap * (barCount - 1)) / barCount).coerceAtLeast(2f)
                    val radius = barWidth * 0.5f
                    for (i in 0 until barCount) {
                        val bh = (h * heights[i]).coerceAtLeast(barWidth)
                        val left = i * (barWidth + gap)
                        val top = (h - bh) * 0.5f
                        rect.set(left, top, left + barWidth, top + bh)
                        canvas.drawRoundRect(rect, radius, radius, fillPaint)
                    }
                }
            }
        }
    }

    /** Progress Bar compact tipis hemat CPU */
    private inner class CompactProgressBarView(ctx: Context) : View(ctx) {
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#29FFFFFF")
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = DEFAULT_ACCENT
        }
        private val tipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#CCFFFFFF")
        }
        private val trackRect = RectF()
        private val fillRect = RectF()
        private var ratio = 0f

        fun setAccentColor(color: Int) {
            if (fillPaint.color != color) {
                fillPaint.color = color
                invalidate()
            }
        }

        fun setProgressRatio(newRatio: Float) {
            val clamped = newRatio.coerceIn(0f, 1f)
            if (abs(clamped - ratio) >= 0.0015f || (clamped == 0f && ratio != 0f)) {
                ratio = clamped
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val barH = dpF(2.2f).coerceAtMost(h)
            val top = (h - barH) * 0.5f
            val bottom = top + barH
            val radius = barH * 0.5f

            trackRect.set(0f, top, w, bottom)
            canvas.drawRoundRect(trackRect, radius, radius, trackPaint)

            if (ratio > 0.002f) {
                val fillW = max(barH, w * ratio)
                fillRect.set(0f, top, fillW, bottom)
                canvas.drawRoundRect(fillRect, radius, radius, fillPaint)

                val tipX = (fillW - radius).coerceAtLeast(radius)
                canvas.drawCircle(tipX, top + radius, radius * 0.85f, tipPaint)
            }
        }
    }

    /** Progress Bar interaktif gaya iOS untuk tampilan Expanded */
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
                val clamped = value.coerceIn(0f, 1f)
                if (abs(clamped - field) >= 0.001f || (clamped == 0f && field != 0f)) {
                    field = clamped
                    invalidate()
                }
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
    private val lyricsCachePrefs = context.getSharedPreferences(LYRICS_CACHE_PREFS, Context.MODE_PRIVATE)
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val touchSlopPx = max(ViewConfiguration.get(context).scaledTouchSlop, dp(10))

    private var rootFrame: FrameLayout? = null
    private var islandShell: FrameLayout? = null
    private var shellBg: GradientDrawable? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var attachedWindowManager: WindowManager? = null
    private var usingAccessibilityLayer = false
    private var morphAnimator: ValueAnimator? = null
    private var sizeAnimator: ValueAnimator? = null

    private var isAttached = false
    private var isExpanded = false
    private var dismissedTemporarily = false
    private var hasActiveTrack = false
    private var isSeeking = false
    private var isScreenInteractive = true
    private var receiverRegistered = false
    private var autoCutoutTopDp = 10
    private var autoCutoutWidthDp = 30

    private var isDragging = false
    private var lastTapTimeMs = 0L
    private var pendingSingleTapRunnable: Runnable? = null
    private var lastAppliedX = Int.MIN_VALUE
    private var lastAppliedY = Int.MIN_VALUE

    // State media & Dynamic Lyrics Adaptive Engine
    private var currentTitle = "WANZIFY"
    private var currentArtist = "Siap memutar musik"
    private var currentTrackKey = ""
    private var lyricEntries: List<LyricEntry> = emptyList()
    private var lyricsStatus: String = "idle" // "idle" | "loading" | "ready" | "unavailable"
    private var lyricSyncOffsetMs: Long = 0L
    private var lastActiveLyricIndex: Int = -2
    private var lastLyricsPayloadHash: Int = 0
    private var currentLyricLine = ""
    private var currentLineStartMs = 0L
    private var currentLineEndMs = 3500L

    private var currentArtwork: Bitmap? = null
    private var currentAccentColor = DEFAULT_ACCENT
    private var isPlaying = false
    private var isBuffering = false
    private var currentPlaybackRate = 1.0f
    private var isLiked = false
    private var currentPositionMs = 0L
    private var positionAnchorElapsedMs = SystemClock.elapsedRealtime()
    private var currentDurationMs = 0L
    private var lastFormattedPosSec = -1L
    private var lastFormattedDurSec = -1L

    // Layer Compact
    private var compactWrapper: FrameLayout? = null
    private var compactRowView: LinearLayout? = null
    private var pillArtView: ImageView? = null
    private var pillIdleDot: View? = null
    private var pillLeftTextCol: LinearLayout? = null
    private var pillTitleView: TextView? = null
    private var pillArtistView: TextView? = null
    private var pillKaraokeLyric: KaraokeLyricView? = null
    private var pillCameraGapSpacer: View? = null
    private var pillRightKaraokeLyric: KaraokeLyricView? = null
    private var pillWaveform: AudioWaveformView? = null
    private var compactProgressBar: CompactProgressBarView? = null

    // Layer Expanded
    private var expandedContent: LinearLayout? = null
    private var expArtView: ImageView? = null
    private var expTitleView: TextView? = null
    private var expArtistView: TextView? = null
    private var expKaraokeLyric: KaraokeLyricView? = null
    private var expWaveform: AudioWaveformView? = null
    private var expLikeBtn: ImageView? = null
    private var expPlayPauseBtn: ImageView? = null
    private var expProgressBar: IosProgressBarView? = null
    private var expPosText: TextView? = null
    private var expTotalText: TextView? = null

    var onSettingsChanged: (() -> Unit)? = null

    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    isScreenInteractive = false
                    stopAllRunningAnimations()
                }
                Intent.ACTION_SCREEN_ON -> {
                    isScreenInteractive = true
                    if (isAttached) {
                        syncProgressFromAnchor()
                        restartTimersAndAnimations()
                    }
                }
            }
        }
    }

    /** Penjadwal eksak milidetik untuk perpindahan baris lirik (presisi untuk lagu cepat & hemat CPU untuk lagu lambat) */
    private val exactLyricSwitchRunnable = Runnable {
        if (!isAttached || !isPlaying || isBuffering || !isScreenInteractive || !hasActiveTrack) return@Runnable
        if (!isSeeking && (isExpanded || getTextMode() == "lyrics")) {
            syncLyricForPosition(computeLivePositionMs(), animate = true)
        }
    }

    /** Ticker progres bar ringan */
    private val progressTicker = object : Runnable {
        override fun run() {
            if (!isAttached || !isPlaying || !isScreenInteractive || !hasActiveTrack) return

            if (!isSeeking) {
                val livePos = computeLivePositionMs()
                val ratio = if (currentDurationMs > 0L) {
                    (livePos.toFloat() / currentDurationMs.toFloat()).coerceIn(0f, 1f)
                } else {
                    0f
                }

                if (isExpanded) {
                    expProgressBar?.progressRatio = ratio
                    updateTimeLabelsIfChanged(livePos, currentDurationMs)
                } else {
                    compactProgressBar?.setProgressRatio(ratio)
                }
            }

            mainHandler.postDelayed(this, COMPACT_PROGRESS_INTERVAL_MS)
        }
    }

    private fun computeLivePositionMs(): Long {
        if (!isPlaying || isBuffering) return currentPositionMs
        val elapsed = (SystemClock.elapsedRealtime() - positionAnchorElapsedMs).coerceAtLeast(0L)
        val scaled = (elapsed * currentPlaybackRate).toLong()
        val live = currentPositionMs + scaled
        return if (currentDurationMs > 0L) live.coerceAtMost(currentDurationMs) else live
    }

    private fun syncProgressFromAnchor(forceSeek: Boolean = false) {
        val livePos = computeLivePositionMs()
        val ratio = if (currentDurationMs > 0L) {
            (livePos.toFloat() / currentDurationMs.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
        compactProgressBar?.setProgressRatio(ratio)
        expProgressBar?.progressRatio = ratio
        updateTimeLabelsIfChanged(livePos, currentDurationMs)
        syncLyricForPosition(livePos, animate = false, forceSeek = forceSeek)
    }

    // =========================================================================
    // CACHE & MESIN SINKRONISASI LIRIK ADAPTIF (LAMBAT & CEPAT)
    // =========================================================================

    private fun normalizeTrackKey(title: String, artist: String): String {
        val t = title.trim().lowercase(Locale.US).replace(Regex("\\s+"), " ")
        val a = artist.trim().lowercase(Locale.US).replace(Regex("\\s+"), " ")
        return "$t|$a"
    }

    fun hasCachedLyrics(trackKey: String): Boolean {
        if (trackKey.isBlank()) return false
        return lyricsCachePrefs.contains(trackKey)
    }

    private fun saveLyricsToCache(trackKey: String, rawJson: String) {
        if (trackKey.isBlank() || rawJson.isBlank()) return
        try {
            val all = lyricsCachePrefs.all
            val editor = lyricsCachePrefs.edit()
            if (all.size >= MAX_CACHED_TRACKS && !all.containsKey(trackKey)) {
                val oldestKey = all.keys.firstOrNull()
                if (oldestKey != null) editor.remove(oldestKey)
            }
            editor.putString(trackKey, rawJson).apply()
        } catch (_: Exception) {
            // ignore
        }
    }

    private fun loadLyricsFromCache(trackKey: String): List<LyricEntry>? {
        if (trackKey.isBlank()) return null
        val raw = lyricsCachePrefs.getString(trackKey, null) ?: return null
        return parseLyricEntriesJson(raw)
    }

    private fun parseLyricEntriesJson(rawJson: String): List<LyricEntry> {
        if (rawJson.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(rawJson)
            val list = ArrayList<LyricEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val timeMs = obj.optLong("t", obj.optLong("timeMs", -1L))
                val text = obj.optString("l", obj.optString("text", "")).trim()
                if (timeMs >= 0L && text.isNotEmpty()) {
                    list.add(LyricEntry(timeMs, text))
                }
            }
            list.sortBy { it.timeMs }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun setFetchingLyrics(fetching: Boolean = true) {
        mainHandler.post {
            if (fetching) {
                if (lyricEntries.isEmpty()) {
                    lyricsStatus = "loading"
                    currentLyricLine = "Memuat lirik..."
                    applyLyricToAllViews(animate = false)
                }
            } else if (lyricEntries.isEmpty() && lyricsStatus == "loading") {
                lyricsStatus = "unavailable"
                currentLyricLine = "Lyrics Not Available"
                applyLyricToAllViews(animate = true)
            }
        }
    }

    fun setFetchingLyrics(trackKey: String?, fetching: Boolean = true) {
        setSyncedLyrics(trackKey ?: "", "[]", if (fetching) "loading" else "unavailable")
    }

    fun setFetchingLyrics(title: String?, artist: String?) {
        val key = normalizeTrackKey(title ?: currentTitle, artist ?: currentArtist)
        setSyncedLyrics(key, "[]", "loading")
    }

    fun setSyncedLyrics(trackKey: String, payloadJson: String, status: String) {
        mainHandler.post {
            val normalizedKey = trackKey.trim().lowercase(Locale.US)
            if (normalizedKey.isNotEmpty() && currentTrackKey.isNotEmpty() && normalizedKey != currentTrackKey) {
                return@post
            }

            if (status == "ready") {
                val payloadHash = (normalizedKey + "|" + payloadJson).hashCode()
                if (lyricsStatus == "ready" && payloadHash == lastLyricsPayloadHash && lyricEntries.isNotEmpty()) {
                    return@post
                }
                val parsed = parseLyricEntriesJson(payloadJson)
                if (parsed.isNotEmpty()) {
                    lastLyricsPayloadHash = payloadHash
                    lyricEntries = parsed
                    lyricsStatus = "ready"
                    lastActiveLyricIndex = -2
                    if (normalizedKey.isNotEmpty()) {
                        saveLyricsToCache(normalizedKey, payloadJson)
                    }
                    syncLyricForPosition(computeLivePositionMs(), animate = false, forceSeek = true)
                } else if (lyricsStatus != "ready") {
                    lyricEntries = emptyList()
                    lyricsStatus = "unavailable"
                    currentLyricLine = "Lyrics Not Available"
                    applyLyricToAllViews(animate = true)
                }
            } else if (status == "unavailable") {
                if (lyricEntries.isEmpty() && lyricsStatus != "ready") {
                    lyricsStatus = "unavailable"
                    currentLyricLine = "Lyrics Not Available"
                    applyLyricToAllViews(animate = true)
                }
            } else if (status == "loading") {
                if (lyricEntries.isEmpty() && lyricsStatus != "ready") {
                    lyricsStatus = "loading"
                    currentLyricLine = "Memuat lirik..."
                    applyLyricToAllViews(animate = false)
                }
            }
        }
    }

    fun updateLyricOffset(offsetMs: Long) {
        mainHandler.post {
            val safeOffset = if (abs(offsetMs) > 15_000L) 0L else offsetMs
            if (lyricSyncOffsetMs == safeOffset) return@post
            lyricSyncOffsetMs = safeOffset
            lastActiveLyricIndex = -2
            pillKaraokeLyric?.resetProgressFloor()
            pillRightKaraokeLyric?.resetProgressFloor()
            expKaraokeLyric?.resetProgressFloor()
            syncLyricForPosition(computeLivePositionMs(), animate = false, forceSeek = true)
        }
    }

    fun updateLyricLine(line: String) {
        val cleaned = line.trim()
        if (cleaned.isEmpty() || cleaned == currentLyricLine) return
        mainHandler.post {
            if (lyricEntries.isEmpty()) {
                lyricsStatus = "ready"
                currentLyricLine = cleaned
                val nowPos = computeLivePositionMs()
                currentLineStartMs = nowPos
                currentLineEndMs = nowPos + (1400L + cleaned.length * 140L).coerceIn(2000L, 7000L)
                applyLyricToAllViews(animate = true)
            }
        }
    }

    private fun findActiveLyricIndex(entries: List<LyricEntry>, posMs: Long): Int {
        if (entries.isEmpty()) return -1
        if (posMs < entries[0].timeMs) return -1
        var low = 0
        var high = entries.size - 1
        var result = 0
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (entries[mid].timeMs <= posMs) {
                result = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return result
    }

    /** Menghitung durasi sapuan karaoke ideal untuk lagu cepat (rap) maupun lagu lambat (balada) */
    private fun computeAdaptiveLineEndMs(entry: LyricEntry, nextTimeMs: Long?): Long {
        val start = entry.timeMs
        val charCount = entry.text.trim().length.coerceAtLeast(1)
        val estimatedVocalMs = (1400L + charCount * 140L).coerceIn(2200L, 10_500L)

        if (nextTimeMs != null && nextTimeMs > start) {
            val actualGap = nextTimeMs - start
            val sweepDuration = when {
                // Lagu cepat / rap: sapuan tuntas tepat sebelum baris berikutnya masuk
                actualGap <= 2600L -> (actualGap * 0.94f).toLong().coerceAtLeast(220L)
                // Tempo sedang
                actualGap <= 5000L -> (actualGap * 0.92f).toLong()
                // Lagu lambat / jeda musik panjang: tidak menyeret sapuan selama jeda instrumental
                else -> minOf((actualGap * 0.90f).toLong(), estimatedVocalMs).coerceAtLeast(2200L)
            }
            return start + sweepDuration
        }

        val remaining = if (currentDurationMs > start) currentDurationMs - start else estimatedVocalMs
        return start + minOf(remaining, estimatedVocalMs).coerceAtLeast(1500L)
    }

    private fun scheduleNextLyricSwitch(effectivePosMs: Long, currentIdx: Int) {
        mainHandler.removeCallbacks(exactLyricSwitchRunnable)
        if (!isAttached || !isPlaying || isBuffering || !isScreenInteractive || lyricEntries.isEmpty()) return
        if (!isExpanded && getTextMode() != "lyrics") return

        val nextIdx = if (currentIdx < 0) 0 else currentIdx + 1
        if (nextIdx >= lyricEntries.size) return

        val nextTimeMs = lyricEntries[nextIdx].timeMs
        val diffSongMs = nextTimeMs - effectivePosMs
        val rate = currentPlaybackRate.coerceIn(0.25f, 3.0f)
        val delayRealMs = (diffSongMs / rate).toLong().coerceIn(16L, 60_000L)
        mainHandler.postDelayed(exactLyricSwitchRunnable, delayRealMs)
    }

    private fun syncLyricForPosition(rawPosMs: Long, animate: Boolean, forceSeek: Boolean = false) {
        if (!hasActiveTrack) return

        val effectivePos = (rawPosMs + lyricSyncOffsetMs + AUDIO_LOOKAHEAD_MS).coerceAtLeast(0L)

        if (lyricEntries.isEmpty()) {
            mainHandler.removeCallbacks(exactLyricSwitchRunnable)
            val fallbackText = when (lyricsStatus) {
                "unavailable" -> "Lyrics Not Available"
                "loading" -> "Memuat lirik..."
                else -> currentLyricLine.ifBlank { "Memuat lirik..." }
            }
            val changed = fallbackText != currentLyricLine
            currentLyricLine = fallbackText
            if (changed) {
                applyLyricToAllViews(animate = animate)
            } else {
                pushPlaybackPosToKaraokeViews(effectivePos, forceSeek)
            }
            return
        }

        val rawIdx = findActiveLyricIndex(lyricEntries, effectivePos)
        val idx = if (!forceSeek && isPlaying && !isBuffering && lastActiveLyricIndex >= 0 && rawIdx in 0 until lastActiveLyricIndex) {
            lastActiveLyricIndex
        } else {
            rawIdx
        }
        scheduleNextLyricSwitch(effectivePos, idx)

        if (idx == lastActiveLyricIndex && currentLyricLine.isNotEmpty()) {
            pushPlaybackPosToKaraokeViews(effectivePos, forceSeek)
            return
        }
        lastActiveLyricIndex = idx

        val nextText: String
        if (idx >= 0 && idx < lyricEntries.size) {
            val entry = lyricEntries[idx]
            val nextStart = if (idx + 1 < lyricEntries.size) lyricEntries[idx + 1].timeMs else null
            nextText = entry.text
            currentLineStartMs = entry.timeMs
            currentLineEndMs = computeAdaptiveLineEndMs(entry, nextStart)
        } else {
            nextText = if (lyricEntries[0].timeMs > 3000L) "♪ •••" else lyricEntries[0].text
            currentLineStartMs = 0L
            currentLineEndMs = lyricEntries[0].timeMs.coerceAtLeast(1000L)
        }

        currentLyricLine = nextText
        applyLyricToAllViews(animate = animate)
        pushPlaybackPosToKaraokeViews(effectivePos, forceSeek)
    }

    private fun pushPlaybackPosToKaraokeViews(effectivePosMs: Long, forceSeek: Boolean = false) {
        val activePlay = isPlaying && !isBuffering && isScreenInteractive
        if (isExpanded) {
            expKaraokeLyric?.syncPlayback(effectivePosMs, activePlay, currentPlaybackRate, forceSeek)
            pillKaraokeLyric?.stop()
            pillRightKaraokeLyric?.stop()
        } else {
            expKaraokeLyric?.stop()
            if (getTextMode() == "lyrics") {
                pillKaraokeLyric?.syncPlayback(effectivePosMs, activePlay, currentPlaybackRate, forceSeek)
                if (pillRightKaraokeLyric?.visibility == View.VISIBLE) {
                    pillRightKaraokeLyric?.syncPlayback(effectivePosMs, activePlay, currentPlaybackRate, forceSeek)
                }
            } else {
                pillKaraokeLyric?.stop()
                pillRightKaraokeLyric?.stop()
            }
        }
    }

    private fun applyLyricToAllViews(animate: Boolean) {
        if (!isAttached) return
        updateCompactContentAndLayout(animateText = animate)
        updateExpandedLyricView(animate = animate)
    }

    // =========================================================================
    // GETTER & SETTER PENGATURAN KAPSUL
    // =========================================================================

    fun isAboveStatusBarActive(): Boolean = MediaBridge.accessibilityService != null

    fun onOverlayLayerChanged() {
        mainHandler.post {
            if (isAttached) detach()
            syncVisibility()
        }
    }

    fun isEnabled(): Boolean = prefs.getBoolean(KEY_ENABLED, true) && !dismissedTemporarily
    fun setEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLED, enabled).apply()
        if (enabled) dismissedTemporarily = false
        syncVisibility()
        onSettingsChanged?.invoke()
    }

    fun getMode(): String = prefs.getString(KEY_MODE, "always") ?: "always"
    fun setMode(mode: String) {
        prefs.edit().putString(KEY_MODE, mode).apply()
        syncVisibility()
        onSettingsChanged?.invoke()
    }

    fun isShowCover(): Boolean = prefs.getBoolean(KEY_SHOW_COVER, true)
    fun setShowCover(show: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_COVER, show).apply()
        mainHandler.post {
            updateCompactContentAndLayout(animateText = false)
            onSettingsChanged?.invoke()
        }
    }

    fun getTextMode(): String = prefs.getString(KEY_TEXT_MODE, "title") ?: "title"
    fun setTextMode(mode: String) {
        prefs.edit().putString(KEY_TEXT_MODE, mode).apply()
        mainHandler.post {
            if (mode == "lyrics" && hasActiveTrack) {
                syncLyricForPosition(computeLivePositionMs(), animate = false)
            }
            updateCompactContentAndLayout(animateText = false)
            restartTimersAndAnimations()
            onSettingsChanged?.invoke()
        }
    }

    fun isShowEqualizer(): Boolean = prefs.getBoolean(KEY_SHOW_EQ, true)
    fun setShowEqualizer(show: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_EQ, show).apply()
        mainHandler.post {
            updateCompactContentAndLayout(animateText = false)
            restartTimersAndAnimations()
            onSettingsChanged?.invoke()
        }
    }

    fun getEqualizerShape(): String = prefs.getString(KEY_EQ_SHAPE, "bars") ?: "bars"
    fun setEqualizerShape(shape: String) {
        prefs.edit().putString(KEY_EQ_SHAPE, shape).apply()
        mainHandler.post {
            pillWaveform?.setShape(shape)
            expWaveform?.setShape(shape)
            onSettingsChanged?.invoke()
        }
    }

    fun getPillWidthDp(): Int {
        if (prefs.contains(KEY_PILL_WIDTH)) {
            return prefs.getInt(KEY_PILL_WIDTH, DEFAULT_PILL_WIDTH_DP).coerceIn(110, 320)
        }
        val screenWidthDp = pxToDp(screenWidthPx())
        val maxSafe = (screenWidthDp * 0.52f).toInt().coerceIn(160, 210)
        if (!hasActiveTrack) return IDLE_WIDTH_DP.coerceAtMost(maxSafe)
        if (getTextMode() == "none") return 118
        return DEFAULT_PILL_WIDTH_DP.coerceAtMost(maxSafe)
    }

    fun setPillWidthDp(dpVal: Int) {
        prefs.edit().putInt(KEY_PILL_WIDTH, dpVal.coerceIn(110, 320)).apply()
        mainHandler.post {
            if (!isExpanded) {
                applyCompactDimensionsImmediate()
                updateCompactContentAndLayout(animateText = false)
            }
            onSettingsChanged?.invoke()
        }
    }

    fun getPillHeightDp(): Int =
        prefs.getInt(KEY_PILL_HEIGHT, DEFAULT_PILL_HEIGHT_DP).coerceIn(28, 54)

    fun setPillHeightDp(dpVal: Int) {
        prefs.edit().putInt(KEY_PILL_HEIGHT, dpVal.coerceIn(28, 54)).apply()
        mainHandler.post {
            if (!isExpanded) {
                applyCompactDimensionsImmediate()
                updateCompactContentAndLayout(animateText = false)
            }
            onSettingsChanged?.invoke()
        }
    }

    fun getCornerRadiusSettingDp(): Int = prefs.getInt(KEY_CORNER_RADIUS, -1)

    fun getEffectiveCornerRadiusDp(): Int {
        val raw = getCornerRadiusSettingDp()
        val maxR = (getPillHeightDp() / 2).coerceAtLeast(1)
        return if (raw < 0 || raw >= maxR) maxR else raw.coerceIn(0, maxR)
    }

    fun setCornerRadiusSettingDp(dpVal: Int) {
        val maxR = (getPillHeightDp() / 2).coerceAtLeast(1)
        val stored = if (dpVal >= maxR) -1 else dpVal.coerceIn(0, maxR)
        prefs.edit().putInt(KEY_CORNER_RADIUS, stored).apply()
        mainHandler.post {
            if (!isExpanded) applyCompactShellRadii()
            onSettingsChanged?.invoke()
        }
    }

    fun isMergeWithTopEdge(): Boolean = prefs.getBoolean(KEY_MERGE_TOP, false)
    fun setMergeWithTopEdge(merge: Boolean) {
        prefs.edit().putBoolean(KEY_MERGE_TOP, merge).apply()
        mainHandler.post {
            if (merge) {
                prefs.edit().putInt(KEY_OFFSET_Y, 0).apply()
            } else if (getOffsetYDp() == 0) {
                prefs.edit().putInt(KEY_OFFSET_Y, autoCutoutTopDp).apply()
            }
            if (!isExpanded) {
                applyCompactShellRadii()
                applyLayoutParams(force = true)
            }
            onSettingsChanged?.invoke()
        }
    }

    fun getLyricGapMode(): String = prefs.getString(KEY_LYRIC_GAP_MODE, "off") ?: "off"
    fun setLyricGapMode(mode: String) {
        prefs.edit().putString(KEY_LYRIC_GAP_MODE, mode).apply()
        mainHandler.post {
            updateCompactContentAndLayout(animateText = false)
            onSettingsChanged?.invoke()
        }
    }

    fun getManualLyricGapWidthDp(): Int =
        prefs.getInt(KEY_LYRIC_GAP_WIDTH, autoCutoutWidthDp.coerceIn(18, 72)).coerceIn(14, 80)

    fun setManualLyricGapWidthDp(dpVal: Int) {
        prefs.edit().putInt(KEY_LYRIC_GAP_WIDTH, dpVal.coerceIn(14, 80)).apply()
        mainHandler.post {
            updateCompactContentAndLayout(animateText = false)
            onSettingsChanged?.invoke()
        }
    }

    fun getEffectiveLyricGapDp(): Int {
        return when (getLyricGapMode()) {
            "auto" -> autoCutoutWidthDp.coerceIn(18, 64)
            "manual" -> getManualLyricGapWidthDp()
            else -> 0
        }
    }

    fun setAutoCutoutTopDp(topDp: Int) {
        setAutoCutoutMetrics(topDp, autoCutoutWidthDp)
    }

    fun setAutoCutoutMetrics(topDp: Int, widthDp: Int) {
        autoCutoutTopDp = topDp.coerceIn(6, 48)
        if (widthDp > 0) {
            autoCutoutWidthDp = widthDp.coerceIn(18, 64)
        }
        mainHandler.post {
            if (!prefs.contains(KEY_OFFSET_Y) && !isMergeWithTopEdge()) {
                applyLayoutParams()
            }
            if (getLyricGapMode() == "auto") {
                updateCompactContentAndLayout(animateText = false)
            }
        }
    }

    fun getOffsetYDp(): Int {
        if (isMergeWithTopEdge()) return 0
        return if (prefs.contains(KEY_OFFSET_Y)) prefs.getInt(KEY_OFFSET_Y, autoCutoutTopDp) else autoCutoutTopDp
    }

    fun setOffsetYDp(dpVal: Int) {
        val clampedDp = pxToDp(clampCompactY(dp(dpVal)))
        prefs.edit()
            .putInt(KEY_OFFSET_Y, clampedDp)
            .putBoolean(KEY_MERGE_TOP, clampedDp == 0)
            .apply()
        if (!isExpanded) {
            applyCompactShellRadii()
            applyLayoutParams()
        }
        onSettingsChanged?.invoke()
    }

    fun getOffsetXDp(): Int = prefs.getInt(KEY_OFFSET_X, 0)

    fun setOffsetXDp(dpVal: Int) {
        val clampedDp = pxToDp(clampCompactX(dp(dpVal)))
        prefs.edit().putInt(KEY_OFFSET_X, clampedDp).apply()
        applyLayoutParams()
        onSettingsChanged?.invoke()
    }

    fun resetPreferences() {
        prefs.edit().clear().apply()
        dismissedTemporarily = false
        if (!isExpanded) {
            applyCompactDimensionsImmediate()
            applyCompactShellRadii()
        }
        applyLayoutParams(force = true)
        syncVisibility()
        onSettingsChanged?.invoke()
    }

    fun restoreAndShow() {
        dismissedTemporarily = false
        prefs.edit().putBoolean(KEY_ENABLED, true).apply()
        syncVisibility()
        onSettingsChanged?.invoke()
    }

    fun dismissTemporarily() {
        cancelPendingSingleTap()
        dismissedTemporarily = true
        prefs.edit().putBoolean(KEY_ENABLED, false).apply()
        onSettingsChanged?.invoke()
        isExpanded = false
        detach()
        MediaBridge.onWebIslandVisibilityChange?.invoke(true)
        WanzifyUi.showToast(
            context = context,
            title = "Dynamic Island Disembunyikan",
            subtitle = "Tahan ikon ⚙️ di WANZIFY untuk menampilkan kembali",
            actionLabel = "Batal",
            onAction = { restoreAndShow() }
        )
    }

    fun onConfigurationChanged() {
        mainHandler.post {
            if (!isAttached) return@post
            sizeAnimator?.cancel()
            morphAnimator?.cancel()
            val shell = islandShell ?: return@post

            if (isExpanded) {
                val targetW = expandedCardWidthPx()
                expandedContent?.layoutParams = FrameLayout.LayoutParams(
                    targetW,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                )
                expandedContent?.measure(
                    View.MeasureSpec.makeMeasureSpec(targetW, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
                )
                val targetH = (expandedContent?.measuredHeight ?: dp(176)).coerceAtLeast(dp(176))
                shell.layoutParams = FrameLayout.LayoutParams(targetW, targetH).apply {
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                }
            } else {
                applyCompactDimensionsImmediate()
            }
            shell.invalidateOutline()
            applyLayoutParams(force = true)
        }
    }

    // =========================================================================
    // PEMBARUAN DATA MEDIA
    // =========================================================================

    fun updateTrack(title: String, artist: String) {
        val nextTitle = title.ifBlank { "WANZIFY" }
        val nextArtist = artist.ifBlank { "WANZIFY" }
        val nextKey = normalizeTrackKey(nextTitle, nextArtist)
        val trackChanged = nextKey != currentTrackKey

        currentTitle = nextTitle
        currentArtist = nextArtist
        if (nextTitle.isNotBlank() && nextTitle != "WANZIFY") {
            hasActiveTrack = true
        }

        if (trackChanged) {
            currentTrackKey = nextKey
            lastActiveLyricIndex = -2
            lastLyricsPayloadHash = 0
            lyricSyncOffsetMs = 0L
            currentLineStartMs = 0L
            currentLineEndMs = 3500L
            currentPositionMs = 0L
            isBuffering = false
            positionAnchorElapsedMs = SystemClock.elapsedRealtime()
            mainHandler.removeCallbacks(exactLyricSwitchRunnable)

            val cached = if (hasActiveTrack) loadLyricsFromCache(nextKey) else null
            if (!cached.isNullOrEmpty()) {
                lyricEntries = cached
                lyricsStatus = "ready"
                currentLyricLine = ""
            } else {
                lyricEntries = emptyList()
                lyricsStatus = if (hasActiveTrack) "loading" else "idle"
                currentLyricLine = if (hasActiveTrack) "Memuat lirik..." else ""
            }
        }

        mainHandler.post {
            if (hasActiveTrack) {
                syncLyricForPosition(computeLivePositionMs(), animate = false, forceSeek = trackChanged)
            }
            updateCompactContentAndLayout(animateText = false)
            updateExpandedLyricView(animate = false)
            if (trackChanged) {
                pillKaraokeLyric?.resetProgressFloor()
                pillRightKaraokeLyric?.resetProgressFloor()
                expKaraokeLyric?.resetProgressFloor()
                crossfadeText(expTitleView, currentTitle)
                crossfadeText(expArtistView, currentArtist)
                if (isAttached && !isExpanded && !prefs.contains(KEY_PILL_WIDTH)) {
                    animateCompactWidth(dp(getPillWidthDp()))
                }
            } else {
                if (expTitleView?.text?.toString() != currentTitle) expTitleView?.text = currentTitle
                if (expArtistView?.text?.toString() != currentArtist) expArtistView?.text = currentArtist
            }
            syncVisibility()
        }
    }

    fun updateArtwork(bitmap: Bitmap?) {
        if (bitmap === currentArtwork && bitmap != null) return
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

    fun setBuffering(buffering: Boolean) {
        if (isBuffering == buffering) return
        if (buffering && isPlaying) {
            currentPositionMs = computeLivePositionMs()
        }
        isBuffering = buffering
        positionAnchorElapsedMs = SystemClock.elapsedRealtime()
        mainHandler.post {
            if (isAttached) {
                if (buffering) {
                    mainHandler.removeCallbacks(exactLyricSwitchRunnable)
                }
                val effectivePos = (computeLivePositionMs() + lyricSyncOffsetMs + AUDIO_LOOKAHEAD_MS).coerceAtLeast(0L)
                pushPlaybackPosToKaraokeViews(effectivePos)
                if (!buffering) {
                    scheduleNextLyricSwitch(effectivePos, lastActiveLyricIndex)
                }
            }
        }
    }

    fun setPlaybackRate(rate: Float) {
        val safeRate = rate.coerceIn(0.25f, 3.0f)
        if (abs(currentPlaybackRate - safeRate) < 0.01f) return
        if (isPlaying && !isBuffering) {
            currentPositionMs = computeLivePositionMs()
            positionAnchorElapsedMs = SystemClock.elapsedRealtime()
        }
        currentPlaybackRate = safeRate
        mainHandler.post {
            if (isAttached) {
                syncLyricForPosition(computeLivePositionMs(), animate = false)
            }
        }
    }

    fun updatePlaybackState(playing: Boolean) {
        val changed = (isPlaying != playing)
        if (!playing && isPlaying) {
            currentPositionMs = computeLivePositionMs()
        }
        isPlaying = playing
        if (!playing) isBuffering = false
        positionAnchorElapsedMs = SystemClock.elapsedRealtime()
        if (playing) hasActiveTrack = true

        mainHandler.post {
            updateCompactContentAndLayout(animateText = false)
            updateExpandedLyricView(animate = false)
            if (changed) {
                updatePlayStateViews()
                if (isAttached && !isExpanded && !prefs.contains(KEY_PILL_WIDTH)) {
                    animateCompactWidth(dp(getPillWidthDp()))
                }
            }
            syncVisibility()
            restartTimersAndAnimations()
        }
    }

    fun updatePosition(positionMs: Long, durationMs: Long) {
        if (!isSeeking) {
            val incoming = positionMs.coerceAtLeast(0L)
            val prevLive = computeLivePositionMs()
            val isMinorBackwardJitter = isPlaying && !isBuffering &&
                incoming < prevLive &&
                (prevLive - incoming) < 1200L &&
                !(incoming < 1200L && prevLive > 3500L)
            val isRealBackwardSeek = incoming + 1200L < prevLive || (incoming < 1200L && prevLive > 3500L)

            if (isBuffering && incoming > currentPositionMs + 80L) {
                isBuffering = false
            }
            if (!isMinorBackwardJitter) {
                currentPositionMs = incoming
                positionAnchorElapsedMs = SystemClock.elapsedRealtime()
            }
            if (durationMs > 0L) currentDurationMs = durationMs
            mainHandler.post {
                if (!isAttached || !isScreenInteractive) return@post
                if (isRealBackwardSeek) {
                    lastActiveLyricIndex = -2
                    pillKaraokeLyric?.resetProgressFloor()
                    pillRightKaraokeLyric?.resetProgressFloor()
                    expKaraokeLyric?.resetProgressFloor()
                }
                syncProgressFromAnchor(forceSeek = isRealBackwardSeek)
            }
        }
    }

    fun updateLiked(liked: Boolean) {
        if (isLiked == liked) return
        isLiked = liked
        mainHandler.post { updateLikeView() }
    }

    fun syncVisibility() {
        mainHandler.post {
            val canDraw = isAboveStatusBarActive() || Settings.canDrawOverlays(context)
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
                if (isAttached && usingAccessibilityLayer != isAboveStatusBarActive()) {
                    detach()
                }
                attachIfNeeded()
                applyLayoutParams()
                restartTimersAndAnimations()
            } else {
                isExpanded = false
                detach()
            }
        }
    }

    private fun stopAllRunningAnimations() {
        mainHandler.removeCallbacks(progressTicker)
        mainHandler.removeCallbacks(exactLyricSwitchRunnable)
        pillWaveform?.stop()
        expWaveform?.stop()
        pillKaraokeLyric?.stop()
        pillRightKaraokeLyric?.stop()
        expKaraokeLyric?.stop()
    }

    private fun restartTimersAndAnimations() {
        mainHandler.removeCallbacks(progressTicker)
        mainHandler.removeCallbacks(exactLyricSwitchRunnable)
        isScreenInteractive = powerManager.isInteractive

        if (!isAttached || !isScreenInteractive) {
            stopAllRunningAnimations()
            return
        }

        val animateWave = isPlaying && hasActiveTrack
        pillWaveform?.setPlaying(animateWave && !isExpanded && isShowEqualizer())
        expWaveform?.setPlaying(animateWave && isExpanded)

        val livePos = computeLivePositionMs()
        val effectivePos = (livePos + lyricSyncOffsetMs + AUDIO_LOOKAHEAD_MS).coerceAtLeast(0L)
        pushPlaybackPosToKaraokeViews(effectivePos)

        if (isPlaying && hasActiveTrack) {
            scheduleNextLyricSwitch(effectivePos, lastActiveLyricIndex)
            mainHandler.postDelayed(progressTicker, COMPACT_PROGRESS_INTERVAL_MS)
        } else {
            syncProgressFromAnchor()
        }
    }

    private fun attachIfNeeded() {
        if (isAttached) return
        val view = buildRootView()
        val accSvc = MediaBridge.accessibilityService
        val useAcc = (accSvc != null)
        val targetWm = if (useAcc) {
            accSvc!!.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        } else {
            windowManager
        }
        val params = createLayoutParams(useAcc)
        try {
            targetWm.addView(view, params)
            attachedWindowManager = targetWm
            usingAccessibilityLayer = useAcc
            rootFrame = view
            layoutParams = params
            lastAppliedX = params.x
            lastAppliedY = params.y
            isAttached = true
            isScreenInteractive = powerManager.isInteractive
            registerScreenReceiver()
            updateAllViews()
            if (!hasActiveTrack) playIdleBrandEntranceAnimation()
            islandShell?.apply {
                setLayerType(View.LAYER_TYPE_HARDWARE, null)
                alpha = 0f
                scaleX = 0.88f
                scaleY = 0.88f
                animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(240L)
                    .setInterpolator(IosSpringInterpolator())
                    .withEndAction { setLayerType(View.LAYER_TYPE_NONE, null) }
                    .start()
            }
        } catch (_: Exception) {
            isAttached = false
        }
    }

    private fun detach() {
        cancelPendingSingleTap()
        stopAllRunningAnimations()
        morphAnimator?.cancel()
        morphAnimator = null
        sizeAnimator?.cancel()
        sizeAnimator = null
        unregisterScreenReceiver()
        isDragging = false
        if (!isAttached) return
        try {
            rootFrame?.let { (attachedWindowManager ?: windowManager).removeView(it) }
        } catch (_: Exception) {
            // ignore
        }
        rootFrame = null
        islandShell = null
        shellBg = null
        layoutParams = null
        attachedWindowManager = null
        usingAccessibilityLayer = false
        compactWrapper = null
        compactRowView = null
        expandedContent = null
        pillArtView = null
        pillIdleDot = null
        pillLeftTextCol = null
        pillTitleView = null
        pillArtistView = null
        pillKaraokeLyric = null
        pillCameraGapSpacer = null
        pillRightKaraokeLyric = null
        pillWaveform = null
        compactProgressBar = null
        expArtView = null
        expTitleView = null
        expArtistView = null
        expKaraokeLyric = null
        expWaveform = null
        expLikeBtn = null
        expPlayPauseBtn = null
        expProgressBar = null
        expPosText = null
        expTotalText = null
        lastAppliedX = Int.MIN_VALUE
        lastAppliedY = Int.MIN_VALUE
        isAttached = false
    }

    fun destroy() {
        mainHandler.post { detach() }
    }

    private fun registerScreenReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        try {
            ContextCompat.registerReceiver(
                context,
                screenStateReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            receiverRegistered = true
        } catch (_: Exception) {
            receiverRegistered = false
        }
    }

    private fun unregisterScreenReceiver() {
        if (!receiverRegistered) return
        try {
            context.unregisterReceiver(screenStateReceiver)
        } catch (_: Exception) {
            // ignore
        }
        receiverRegistered = false
    }

    private fun cancelPendingSingleTap() {
        pendingSingleTapRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingSingleTapRunnable = null
        lastTapTimeMs = 0L
    }

    private fun handleSingleTap() {
        if (MediaBridge.isAppInForeground) {
            if (hasActiveTrack) {
                MediaBridge.dispatchCommand("opennowplaying")
            }
        } else {
            if (hasActiveTrack) {
                MediaBridge.pendingOpenNowPlaying = true
            }
            openWanzifyAppFast()
        }
    }

    private fun screenWidthPx(): Int = context.resources.displayMetrics.widthPixels
    private fun screenHeightPx(): Int = context.resources.displayMetrics.heightPixels

    private fun clampCompactX(px: Int, widthPx: Int = dp(getPillWidthDp())): Int {
        val edgeSafeMargin = dp(8)
        val maxAbsX = ((screenWidthPx() - widthPx) / 2 - edgeSafeMargin).coerceAtLeast(0)
        return px.coerceIn(-maxAbsX, maxAbsX)
    }

    private fun clampCompactY(px: Int): Int {
        val minY = 0
        val maxY = (screenHeightPx() - dp(getPillHeightDp()) - dp(52)).coerceAtLeast(minY)
        return px.coerceIn(minY, maxY)
    }

    private fun clampExpandedY(px: Int, expandedHeightPx: Int): Int {
        val minY = dp(8)
        val maxY = (screenHeightPx() - expandedHeightPx - dp(52)).coerceAtLeast(minY)
        return px.coerceIn(minY, maxY)
    }

    private fun createLayoutParams(useAccessibility: Boolean = isAboveStatusBarActive()): WindowManager.LayoutParams {
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

        val overlayType = if (useAccessibility) {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            flags,
            PixelFormat.TRANSLUCENT
        )
        params.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        params.x = if (isExpanded) 0 else clampCompactX(dp(getOffsetXDp()))
        params.y = if (isExpanded) {
            clampExpandedY(dp(getOffsetYDp()), dp(180))
        } else {
            clampCompactY(dp(getOffsetYDp()))
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            params.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            params.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        return params
    }

    private fun applyLayoutParams(force: Boolean = false) {
        if (!isAttached || isDragging) return
        val params = layoutParams ?: return
        val view = rootFrame ?: return
        val nextX = if (isExpanded) 0 else clampCompactX(dp(getOffsetXDp()))
        val nextY = if (isExpanded) {
            val h = islandShell?.height?.takeIf { it > 0 } ?: dp(180)
            clampExpandedY(dp(getOffsetYDp()), h)
        } else {
            clampCompactY(dp(getOffsetYDp()))
        }

        if (!force && nextX == lastAppliedX && nextY == lastAppliedY) return
        params.x = nextX
        params.y = nextY
        lastAppliedX = nextX
        lastAppliedY = nextY
        try {
            (attachedWindowManager ?: windowManager).updateViewLayout(view, params)
        } catch (_: Exception) {
            // ignore
        }
    }

    private fun expandedCardWidthPx(): Int = minOf(screenWidthPx() - dp(28), dp(354))

    private fun applyCompactShellRadii() {
        val bg = shellBg ?: return
        val r = dpF(getEffectiveCornerRadiusDp().toFloat())
        if (isMergeWithTopEdge()) {
            bg.cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, r, r, r, r)
        } else {
            bg.cornerRadius = r
        }
        islandShell?.invalidateOutline()
    }

    /** Sesuaikan ukuran font secara otomatis berdasarkan ukuran kapsul DAN panjang baris lirik */
    private fun computeAdaptiveTextSizeForLine(line: String, isSplit: Boolean): Float {
        val baseSp = computeResponsiveLyricTextSp(isSplit)
        val len = line.trim().length
        val lengthFactor = when {
            len <= 18 -> 1.04f
            len <= 30 -> 0.96f
            len <= 44 -> 0.90f
            else -> 0.85f
        }
        return (baseSp * lengthFactor).coerceIn(8.8f, 18.5f)
    }

    private fun computeResponsiveLyricTextSp(isSplit: Boolean): Float {
        val hDp = getPillHeightDp().toFloat()
        val wDp = getPillWidthDp().toFloat()
        val hNorm = ((hDp - 28f) / (54f - 28f)).coerceIn(0f, 1f)
        val wNorm = ((wDp - 110f) / (250f - 110f)).coerceIn(0f, 1f)
        val baseFromHeight = 9.5f + hNorm * 7.5f
        val widthFactor = 0.85f + wNorm * 0.23f
        val splitFactor = if (isSplit) 0.90f else 1.0f
        return (baseFromHeight * widthFactor * splitFactor).coerceIn(9.0f, 18.5f)
    }

    private fun computeCompactLyricRowHeightPx(): Int {
        return (dp(getPillHeightDp()) - dp(9)).coerceAtLeast(dp(18))
    }

    private fun applyCompactDimensionsImmediate() {
        val shell = islandShell ?: return
        val w = dp(getPillWidthDp())
        val h = dp(getPillHeightDp())
        val lp = shell.layoutParams
        lp.width = w
        lp.height = h
        shell.layoutParams = lp

        val artDim = (h - dp(14)).coerceIn(dp(18), dp(32))
        pillArtView?.layoutParams = LinearLayout.LayoutParams(artDim, artDim).apply {
            marginEnd = dp(7)
        }
        val lyricBoxH = computeCompactLyricRowHeightPx()
        pillKaraokeLyric?.layoutParams = LinearLayout.LayoutParams(0, lyricBoxH, 1f)
        pillRightKaraokeLyric?.layoutParams = LinearLayout.LayoutParams(0, lyricBoxH, 1f)

        applyCompactShellRadii()
        applyLayoutParams(force = true)
    }

    private fun animateCompactWidth(targetW: Int) {
        if (isExpanded || morphAnimator != null || isDragging) return
        val shell = islandShell ?: return
        val startW = shell.layoutParams.width.takeIf { it > 0 } ?: shell.width
        if (startW <= 0 || abs(startW - targetW) < 2) {
            val lp = shell.layoutParams
            lp.width = targetW
            shell.layoutParams = lp
            applyLayoutParams()
            return
        }
        sizeAnimator?.cancel()
        sizeAnimator = ValueAnimator.ofInt(startW, targetW).apply {
            duration = 260L
            interpolator = IosSpringInterpolator()
            addUpdateListener { va ->
                val lp = shell.layoutParams
                lp.width = va.animatedValue as Int
                shell.layoutParams = lp
                shell.invalidateOutline()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    sizeAnimator = null
                    applyLayoutParams()
                }
            })
            start()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildRootView(): FrameLayout {
        val root = FrameLayout(context).apply {
            setBackgroundColor(Color.TRANSPARENT)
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

        val initR = dpF(getEffectiveCornerRadiusDp().toFloat())
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(PURE_BLACK)
            if (isMergeWithTopEdge()) {
                cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, initR, initR, initR, initR)
            } else {
                cornerRadius = initR
            }
            setStroke(dp(1), RIM_STROKE)
        }
        shellBg = bg

        val initH = dp(getPillHeightDp())
        val shell = FrameLayout(context).apply {
            background = bg
            elevation = 0f
            translationZ = 0f
            stateListAnimator = null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                outlineAmbientShadowColor = Color.TRANSPARENT
                outlineSpotShadowColor = Color.TRANSPARENT
            }
            clipChildren = true
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    val r = dpF(getEffectiveCornerRadiusDp().toFloat())
                    if (!isExpanded && isMergeWithTopEdge()) {
                        outline.setRoundRect(0, -r.toInt(), view.width, view.height, r)
                    } else {
                        val activeR = if (isExpanded) dpF(32f) else r
                        outline.setRoundRect(0, 0, view.width, view.height, activeR)
                    }
                }
            }
            layoutParams = FrameLayout.LayoutParams(
                dp(getPillWidthDp()),
                initH
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            }
        }
        islandShell = shell

        // ==================================================================
        // LAYER 1: COMPACT PILL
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
            setPadding(dp(7), dp(3), dp(10), dp(6))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        compactRowView = compactRow

        val artDim = (initH - dp(14)).coerceIn(dp(18), dp(32))
        val pArt = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LinearLayout.LayoutParams(artDim, artDim).apply {
                marginEnd = dp(7)
            }
            clipToRoundRect(6)
        }
        pillArtView = pArt

        val pIdleDot = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(11), dp(11)).apply {
                marginStart = 0
                marginEnd = dp(9)
            }
            background = roundedRect(Color.parseColor("#52525B"), 6, Color.TRANSPARENT, 0)
            visibility = View.GONE
        }
        pillIdleDot = pIdleDot

        val pTextCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        pillLeftTextCol = pTextCol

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

        val initLyricH = computeCompactLyricRowHeightPx()
        val pKaraoke = KaraokeLyricView(context).apply {
            setTextSizeSp(computeResponsiveLyricTextSp(false))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(0, initLyricH, 1f)
        }
        pillKaraokeLyric = pKaraoke

        val gapSpacer = View(context).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(dp(30), dp(1))
        }
        pillCameraGapSpacer = gapSpacer

        val pRightKaraoke = KaraokeLyricView(context).apply {
            setTextSizeSp(computeResponsiveLyricTextSp(true))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(0, initLyricH, 1f)
        }
        pillRightKaraokeLyric = pRightKaraoke

        val pWave = AudioWaveformView(context).apply {
            setShape(getEqualizerShape())
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(13)).apply {
                marginStart = dp(7)
            }
        }
        pillWaveform = pWave

        compactRow.addView(pArt)
        compactRow.addView(pIdleDot)
        compactRow.addView(pTextCol)
        compactRow.addView(pKaraoke)
        compactRow.addView(gapSpacer)
        compactRow.addView(pRightKaraoke)
        compactRow.addView(pWave)

        val cProgress = CompactProgressBarView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                dp(3),
                Gravity.BOTTOM
            ).apply {
                marginStart = dp(16)
                marginEnd = dp(16)
                bottomMargin = dp(2)
            }
        }
        compactProgressBar = cProgress

        compactWrap.addView(compactRow)
        compactWrap.addView(cProgress)

        var downRawX = 0f
        var downRawY = 0f
        var startParamX = 0
        var startParamY = 0
        val slopSq = (touchSlopPx * touchSlopPx).toFloat()

        compactWrap.setOnTouchListener { _, ev ->
            val params = layoutParams ?: return@setOnTouchListener false
            val rootView = rootFrame ?: return@setOnTouchListener false

            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startParamX = params.x
                    startParamY = params.y
                    isDragging = false
                    shell.animate().scaleX(0.97f).scaleY(0.97f).setDuration(80L).start()
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (!isDragging && (dx * dx + dy * dy) > slopSq) {
                        isDragging = true
                        cancelPendingSingleTap()
                        sizeAnimator?.cancel()
                        shell.animate().scaleX(1.03f).scaleY(1.03f).setDuration(90L).start()
                    }
                    if (isDragging) {
                        val curW = shell.width.takeIf { it > 0 } ?: dp(getPillWidthDp())
                        val newX = clampCompactX(startParamX + dx.toInt(), curW)
                        val newY = clampCompactY(startParamY + dy.toInt())
                        if (newX != params.x || newY != params.y) {
                            params.x = newX
                            params.y = newY
                            lastAppliedX = newX
                            lastAppliedY = newY
                            try {
                                (attachedWindowManager ?: windowManager).updateViewLayout(rootView, params)
                            } catch (_: Exception) {
                                // ignore
                            }
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    shell.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
                    if (isDragging) {
                        isDragging = false
                        val newYDp = pxToDp(params.y)
                        prefs.edit()
                            .putInt(KEY_OFFSET_X, pxToDp(params.x))
                            .putInt(KEY_OFFSET_Y, newYDp)
                            .putBoolean(KEY_MERGE_TOP, newYDp == 0)
                            .apply()
                        applyCompactShellRadii()
                        onSettingsChanged?.invoke()
                    } else {
                        val now = SystemClock.uptimeMillis()
                        if (pendingSingleTapRunnable != null && (now - lastTapTimeMs) <= DOUBLE_TAP_WINDOW_MS) {
                            cancelPendingSingleTap()
                            setExpanded(true)
                        } else {
                            cancelPendingSingleTap()
                            lastTapTimeMs = now
                            val singleTapTask = Runnable {
                                pendingSingleTapRunnable = null
                                lastTapTimeMs = 0L
                                if (!isDragging && !isExpanded) {
                                    handleSingleTap()
                                }
                            }
                            pendingSingleTapRunnable = singleTapTask
                            mainHandler.postDelayed(singleTapTask, DOUBLE_TAP_WINDOW_MS)
                        }
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    shell.animate().scaleX(1f).scaleY(1f).setDuration(100L).start()
                    if (isDragging) {
                        isDragging = false
                        prefs.edit()
                            .putInt(KEY_OFFSET_X, pxToDp(params.x))
                            .putInt(KEY_OFFSET_Y, pxToDp(params.y))
                            .apply()
                    }
                    true
                }

                else -> false
            }
        }
        compactWrapper = compactWrap

        // ==================================================================
        // LAYER 2: EXPANDED CARD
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
            layoutParams = LinearLayout.LayoutParams(dp(58), dp(58)).apply {
                marginEnd = dp(12)
            }
            clipToRoundRect(13)
            setOnClickListener {
                setExpanded(false)
                handleSingleTap()
            }
        }
        expArtView = eArt

        val metaCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { setExpanded(false) }
        }

        val titleWaveRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val eTitle = TextView(context).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        expTitleView = eTitle

        val eWave = AudioWaveformView(context).apply {
            setShape(getEqualizerShape())
            layoutParams = LinearLayout.LayoutParams(dp(20), dp(14)).apply {
                marginStart = dp(8)
            }
            setOnClickListener { setExpanded(false) }
        }
        expWaveform = eWave

        titleWaveRow.addView(eTitle)
        titleWaveRow.addView(eWave)

        val eArtist = TextView(context).apply {
            setTextColor(Color.parseColor("#A1A1AA"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            setPadding(0, dp(2), 0, 0)
        }
        expArtistView = eArtist

        val eKaraoke = KaraokeLyricView(context).apply {
            setTextSizeSp(12.2f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(20)
            ).apply {
                topMargin = dp(4)
            }
            setOnClickListener { setExpanded(false) }
        }
        expKaraokeLyric = eKaraoke

        metaCol.addView(titleWaveRow)
        metaCol.addView(eArtist)
        metaCol.addView(eKaraoke)

        topRow.addView(eArt)
        topRow.addView(metaCol)

        val progressBar = IosProgressBarView(context).apply {
            setPadding(0, dp(6), 0, dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(22)
            ).apply {
                topMargin = dp(10)
            }
            onScrubStart = { isSeeking = true }
            onScrubChange = { ratio ->
                if (currentDurationMs > 0L) {
                    val previewMs = (currentDurationMs * ratio).toLong()
                    updateTimeLabelsIfChanged(previewMs, currentDurationMs)
                }
            }
            onScrubEnd = { ratio ->
                isSeeking = false
                if (currentDurationMs > 0L) {
                    val target = (currentDurationMs * ratio).toLong()
                    currentPositionMs = target
                    positionAnchorElapsedMs = SystemClock.elapsedRealtime()
                    lastActiveLyricIndex = -2
                    expKaraokeLyric?.resetProgressFloor()
                    pillKaraokeLyric?.resetProgressFloor()
                    pillRightKaraokeLyric?.resetProgressFloor()
                    syncProgressFromAnchor(forceSeek = true)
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
                if (!next && isPlaying) currentPositionMs = computeLivePositionMs()
                positionAnchorElapsedMs = SystemClock.elapsedRealtime()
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
        val btnSettings = smallIconButton(R.drawable.ic_settings, "Atur Kapsul") {
            setExpanded(false)
            if (MediaBridge.isAppInForeground && MediaBridge.onOpenCapsuleSettings != null) {
                MediaBridge.onOpenCapsuleSettings?.invoke()
            } else {
                MediaBridge.pendingOpenCapsuleSettings = true
                openWanzifyAppFast()
            }
        }
        val btnClose = smallIconButton(R.drawable.ic_close, "Hilangkan") {
            dismissTemporarily()
        }
        rightTools.addView(btnSettings)
        rightTools.addView(btnClose)

        ctrlRow.addView(btnLike)
        ctrlRow.addView(centerCtrls)
        ctrlRow.addView(rightTools)

        expanded.addView(topRow)
        expanded.addView(progressBar)
        expanded.addView(timeRow)
        expanded.addView(ctrlRow)
        expandedContent = expanded

        shell.addView(compactWrap)
        shell.addView(expanded)
        root.addView(shell)
        return root
    }

    /** Animasi Morphing Halus Compact <-> Expanded */
    private fun setExpanded(expand: Boolean) {
        if (isExpanded == expand && morphAnimator == null) return
        val shell = islandShell ?: return
        val compact = compactWrapper ?: return
        val expanded = expandedContent ?: return
        val bg = shellBg ?: return
        val params = layoutParams ?: return
        val root = rootFrame ?: return

        cancelPendingSingleTap()
        isExpanded = expand

        sizeAnimator?.cancel()
        morphAnimator?.cancel()

        val startW = shell.width.takeIf { it > 0 } ?: dp(getPillWidthDp())
        val startH = shell.height.takeIf { it > 0 } ?: dp(getPillHeightDp())
        val startR = dpF(getEffectiveCornerRadiusDp().toFloat())
        val startX = params.x
        val startY = params.y

        val targetW: Int
        val targetH: Int
        val targetR: Float
        val targetX: Int
        val targetY: Int

        if (expand) {
            updateExpandedLyricView(animate = false)
            targetW = expandedCardWidthPx()
            expanded.layoutParams = FrameLayout.LayoutParams(targetW, FrameLayout.LayoutParams.WRAP_CONTENT)
            expanded.measure(
                View.MeasureSpec.makeMeasureSpec(targetW, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            targetH = expanded.measuredHeight.coerceAtLeast(dp(176))
            targetR = dpF(32f)
            targetX = 0
            targetY = clampExpandedY(startY, targetH)

            compact.animate().alpha(0f).scaleX(0.92f).scaleY(0.92f).setDuration(100L).withEndAction {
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
                .setStartDelay(55L)
                .setDuration(210L)
                .start()
        } else {
            targetW = dp(getPillWidthDp())
            targetH = dp(getPillHeightDp())
            targetR = dpF(getEffectiveCornerRadiusDp().toFloat())
            targetX = clampCompactX(dp(getOffsetXDp()), targetW)
            targetY = clampCompactY(dp(getOffsetYDp()))

            expanded.animate().alpha(0f).scaleX(0.94f).scaleY(0.94f).setDuration(95L).withEndAction {
                if (!isExpanded) expanded.visibility = View.GONE
            }.start()

            compact.visibility = View.VISIBLE
            compact.alpha = 0f
            compact.scaleX = 0.92f
            compact.scaleY = 0.92f
            compact.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setStartDelay(75L)
                .setDuration(180L)
                .start()
        }

        shell.setLayerType(View.LAYER_TYPE_HARDWARE, null)

        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (expand) 360L else 310L
            interpolator = IosSpringInterpolator()
            addUpdateListener { va ->
                val f = va.animatedValue as Float
                val curW = (startW + (targetW - startW) * f).toInt().coerceAtLeast(dp(80))
                val curH = (startH + (targetH - startH) * f).toInt().coerceAtLeast(dp(28))
                val curR = (startR + (targetR - startR) * f).coerceAtLeast(0f)
                val curX = (startX + (targetX - startX) * f).toInt()
                val curY = (startY + (targetY - startY) * f).toInt()

                val lp = shell.layoutParams
                lp.width = curW
                lp.height = curH
                shell.layoutParams = lp

                bg.cornerRadius = curR
                shell.invalidateOutline()

                if (params.x != curX || params.y != curY) {
                    params.x = curX
                    params.y = curY
                    lastAppliedX = curX
                    lastAppliedY = curY
                    try {
                        (attachedWindowManager ?: windowManager).updateViewLayout(root, params)
                    } catch (_: Exception) {
                        // ignore
                    }
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    shell.setLayerType(View.LAYER_TYPE_NONE, null)
                    morphAnimator = null
                    if (!isExpanded) applyCompactShellRadii()
                    updateAllViews()
                    if (!isExpanded && !hasActiveTrack) playIdleBrandEntranceAnimation()
                    restartTimersAndAnimations()
                }
                override fun onAnimationCancel(animation: Animator) {
                    shell.setLayerType(View.LAYER_TYPE_NONE, null)
                    morphAnimator = null
                }
            })
        }
        morphAnimator = animator
        animator.start()
    }

    /** Animasi masuk halus (spring fade + slide up + scale) untuk titik & teks WANZIFY */
    private fun playIdleBrandEntranceAnimation() {
        if (!isAttached || hasActiveTrack || isExpanded) return
        val dot = pillIdleDot
        val titleTv = pillTitleView

        if (dot != null && dot.visibility == View.VISIBLE) {
            dot.animate().cancel()
            dot.alpha = 0f
            dot.scaleX = 0.35f
            dot.scaleY = 0.35f
            dot.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setStartDelay(60L)
                .setDuration(280L)
                .setInterpolator(IosSpringInterpolator())
                .start()
        }

        if (titleTv != null && pillLeftTextCol?.visibility == View.VISIBLE) {
            titleTv.animate().cancel()
            titleTv.alpha = 0f
            titleTv.translationY = dpF(9f)
            titleTv.scaleX = 0.90f
            titleTv.scaleY = 0.90f
            titleTv.animate()
                .alpha(1f)
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setStartDelay(110L)
                .setDuration(360L)
                .setInterpolator(IosSpringInterpolator())
                .start()
        }
    }

    private fun updateAllViews() {
        updateCompactContentAndLayout(animateText = false)
        updateExpandedLyricView(animate = false)
        expTitleView?.text = currentTitle
        expArtistView?.text = currentArtist
        applyArtworkDirect(pillArtView, currentArtwork)
        applyArtworkDirect(expArtView, currentArtwork)
        updatePlayStateViews()
        updateLikeView()
        syncProgressFromAnchor()
    }

    private fun updateExpandedLyricView(animate: Boolean) {
        val view = expKaraokeLyric ?: return
        if (!hasActiveTrack) {
            view.visibility = View.GONE
            view.stop()
            return
        }
        view.visibility = View.VISIBLE
        val displayLine = currentLyricLine.ifBlank {
            if (lyricsStatus == "unavailable") "Lyrics Not Available" else "Memuat lirik..."
        }
        val isStatus = displayLine == "Lyrics Not Available" || displayLine == "Memuat lirik..." || displayLine == "♪ •••"
        view.setProgressSlice(0f, 1f)
        view.setLine(displayLine, currentLineStartMs, currentLineEndMs, isStatus, animate)
        if (isExpanded) {
            val effectivePos = (computeLivePositionMs() + lyricSyncOffsetMs + AUDIO_LOOKAHEAD_MS).coerceAtLeast(0L)
            view.syncPlayback(effectivePos, isPlaying && !isBuffering && isScreenInteractive, currentPlaybackRate)
        }
    }

    private fun updateCompactContentAndLayout(animateText: Boolean = false) {
        val active = hasActiveTrack
        val showCover = isShowCover()
        val textMode = getTextMode()
        val showEq = isShowEqualizer()
        val gapDp = getEffectiveLyricGapDp()

        compactRowView?.let { row ->
            if (active) {
                row.gravity = Gravity.CENTER_VERTICAL
                row.setPadding(dp(7), dp(3), dp(10), dp(6))
            } else {
                row.gravity = Gravity.CENTER
                row.setPadding(dp(14), 0, dp(14), 0)
            }
        }

        pillArtView?.visibility = if (active && showCover) View.VISIBLE else View.GONE
        pillIdleDot?.visibility = if (!active && showCover) View.VISIBLE else View.GONE
        if (!active && showCover) {
            val dotDim = (dp(getPillHeightDp()) * 0.31f).toInt().coerceIn(dp(9), dp(14))
            pillIdleDot?.layoutParams = LinearLayout.LayoutParams(dotDim, dotDim).apply {
                marginStart = 0
                marginEnd = dp(9)
            }
            pillIdleDot?.background = roundedRect(Color.parseColor("#52525B"), (dotDim / 2) + 1, Color.TRANSPARENT, 0)
        }

        pillWaveform?.setShape(getEqualizerShape())
        pillWaveform?.visibility = if (active && showEq) View.VISIBLE else View.GONE
        compactProgressBar?.visibility = if (active) View.VISIBLE else View.GONE

        if (textMode == "none") {
            pillLeftTextCol?.visibility = View.GONE
            pillKaraokeLyric?.visibility = View.GONE
            pillKaraokeLyric?.stop()
            pillCameraGapSpacer?.visibility = View.GONE
            pillRightKaraokeLyric?.visibility = View.GONE
            pillRightKaraokeLyric?.stop()
            return
        }

        val isLyricsMode = active && textMode == "lyrics"

        if (!isLyricsMode) {
            pillKaraokeLyric?.visibility = View.GONE
            pillKaraokeLyric?.stop()
            pillCameraGapSpacer?.visibility = View.GONE
            pillRightKaraokeLyric?.visibility = View.GONE
            pillRightKaraokeLyric?.stop()

            pillLeftTextCol?.visibility = View.VISIBLE
            if (active) {
                pillLeftTextCol?.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                pillTitleView?.apply {
                    animate().cancel()
                    alpha = 1f
                    translationY = 0f
                    scaleX = 1f
                    scaleY = 1f
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                    letterSpacing = 0f
                    setTextColor(Color.WHITE)
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    text = currentTitle
                }
            } else {
                val idleSp = (13.2f + (getPillHeightDp() - 36f) * 0.14f).coerceIn(11.5f, 15.5f)
                pillLeftTextCol?.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                pillTitleView?.apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, idleSp)
                    letterSpacing = 0.05f
                    setTextColor(Color.parseColor("#E4E4E7"))
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    text = "WANZIFY"
                }
            }

            val showSubArtist = active &&
                currentArtist.isNotBlank() &&
                currentArtist != "WANZIFY" &&
                getPillHeightDp() >= 34

            if (showSubArtist) {
                pillArtistView?.visibility = View.VISIBLE
                pillArtistView?.text = currentArtist
            } else {
                pillArtistView?.visibility = View.GONE
            }
            return
        }

        pillLeftTextCol?.visibility = View.GONE

        val displayLine = currentLyricLine.ifBlank {
            if (lyricsStatus == "unavailable") "Lyrics Not Available" else "Memuat lirik..."
        }
        val isStatus = displayLine == "Lyrics Not Available" || displayLine == "Memuat lirik..." || displayLine == "♪ •••"
        val canSplitAroundCamera = !isStatus && gapDp > 0

        val textSizeSp = computeAdaptiveTextSizeForLine(displayLine, canSplitAroundCamera)
        val lyricBoxH = computeCompactLyricRowHeightPx()
        pillKaraokeLyric?.layoutParams = LinearLayout.LayoutParams(0, lyricBoxH, 1f)
        pillRightKaraokeLyric?.layoutParams = LinearLayout.LayoutParams(0, lyricBoxH, 1f)

        val effectivePos = (computeLivePositionMs() + lyricSyncOffsetMs + AUDIO_LOOKAHEAD_MS).coerceAtLeast(0L)
        val activePlay = isPlaying && !isBuffering && isScreenInteractive && !isExpanded

        if (canSplitAroundCamera) {
            val (leftPart, rightPart) = splitTextAroundCamera(displayLine)
            pillKaraokeLyric?.visibility = View.VISIBLE
            pillKaraokeLyric?.setTextSizeSp(textSizeSp)
            pillKaraokeLyric?.setProgressSlice(0f, if (rightPart.isNotEmpty()) 0.5f else 1f)
            pillKaraokeLyric?.setLine(leftPart, currentLineStartMs, currentLineEndMs, false, animateText)
            pillKaraokeLyric?.syncPlayback(effectivePos, activePlay, currentPlaybackRate)

            pillCameraGapSpacer?.visibility = View.VISIBLE
            pillCameraGapSpacer?.layoutParams = LinearLayout.LayoutParams(dp(gapDp), dp(1))

            if (rightPart.isNotEmpty()) {
                pillRightKaraokeLyric?.visibility = View.VISIBLE
                pillRightKaraokeLyric?.setTextSizeSp(textSizeSp)
                pillRightKaraokeLyric?.setProgressSlice(0.5f, 1f)
                pillRightKaraokeLyric?.setLine(rightPart, currentLineStartMs, currentLineEndMs, false, animateText)
                pillRightKaraokeLyric?.syncPlayback(effectivePos, activePlay, currentPlaybackRate)
            } else {
                pillRightKaraokeLyric?.visibility = View.GONE
                pillRightKaraokeLyric?.stop()
            }
        } else {
            pillCameraGapSpacer?.visibility = View.GONE
            pillRightKaraokeLyric?.visibility = View.GONE
            pillRightKaraokeLyric?.stop()

            pillKaraokeLyric?.visibility = View.VISIBLE
            pillKaraokeLyric?.setTextSizeSp(textSizeSp)
            pillKaraokeLyric?.setProgressSlice(0f, 1f)
            pillKaraokeLyric?.setLine(displayLine, currentLineStartMs, currentLineEndMs, isStatus, animateText)
            pillKaraokeLyric?.syncPlayback(effectivePos, activePlay, currentPlaybackRate)
        }
    }

    private fun splitTextAroundCamera(text: String): Pair<String, String> {
        val clean = text.trim()
        if (clean.length <= 6) return Pair(clean, "")
        val mid = clean.length / 2
        var splitIdx = -1
        for (offset in 0..6) {
            if (mid + offset < clean.length && clean[mid + offset] == ' ') {
                splitIdx = mid + offset
                break
            }
            if (mid - offset > 0 && clean[mid - offset] == ' ') {
                splitIdx = mid - offset
                break
            }
        }
        return if (splitIdx > 0) {
            Pair(clean.substring(0, splitIdx).trim(), clean.substring(splitIdx + 1).trim())
        } else {
            Pair(clean.substring(0, mid), clean.substring(mid))
        }
    }

    private fun updatePlayStateViews() {
        expPlayPauseBtn?.setImageResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        val artScale = if (isPlaying) 1.0f else 0.91f
        expArtView?.animate()?.scaleX(artScale)?.scaleY(artScale)?.setDuration(220L)?.start()
        val accent = if (isPlaying) currentAccentColor else Color.parseColor("#8E8E93")
        pillWaveform?.setAccentColor(accent)
        expWaveform?.setAccentColor(accent)
        compactProgressBar?.setAccentColor(accent)
    }

    private fun updateLikeView() {
        expLikeBtn?.setImageResource(if (isLiked) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline)
        expLikeBtn?.setColorFilter(if (isLiked) Color.parseColor("#FF4D6D") else Color.parseColor("#D4D4D8"))
    }

    private fun updateTimeLabelsIfChanged(posMs: Long, durMs: Long) {
        val posSec = (posMs / 1000L).coerceAtLeast(0L)
        val durSec = (durMs / 1000L).coerceAtLeast(0L)
        if (posSec != lastFormattedPosSec) {
            lastFormattedPosSec = posSec
            expPosText?.text = formatSeconds(posSec)
        }
        if (durSec != lastFormattedDurSec) {
            lastFormattedDurSec = durSec
            expTotalText?.text = formatSeconds(durSec)
        }
    }

    private fun crossfadeText(tv: TextView?, newText: String) {
        tv ?: return
        if (tv.text?.toString() == newText) return
        tv.animate().alpha(0.35f).setDuration(80L).withEndAction {
            tv.text = newText
            tv.animate().alpha(1f).setDuration(140L).start()
        }.start()
    }

    private fun applyArtworkAnimated(view: ImageView?, bmp: Bitmap?) {
        view ?: return
        view.animate().alpha(0.4f).setDuration(80L).withEndAction {
            applyArtworkDirect(view, bmp)
            view.animate().alpha(1f).setDuration(160L).start()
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
        v.animate().scaleX(0.84f).scaleY(0.84f).setDuration(75L).withEndAction {
            v.animate().scaleX(1f).scaleY(1f).setDuration(150L).setInterpolator(IosSpringInterpolator()).start()
        }.start()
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

    private fun openWanzifyAppFast() {
        try {
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION
            }
            context.startActivity(intent)
        } catch (_: Exception) {
            // ignore
        }
    }

    private fun formatSeconds(totalSec: Long): String {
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
    private fun pxToDp(px: Int): Int = (px / context.resources.displayMetrics.density).toInt()
}
