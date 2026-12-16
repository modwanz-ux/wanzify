package wanzify.vercel.app

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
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
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.Window
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.lang.ref.WeakReference
import kotlin.math.roundToInt

object WanzifyUi {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeOverlayToast: View? = null
    private var activeOverlayWm: WindowManager? = null
    private var activeDecorToast: WeakReference<View>? = null
    private var dismissRunnable: Runnable? = null

    private val BG_PAGE = Color.parseColor("#0D1015")
    private val BG_SURFACE = Color.parseColor("#13171E")
    private val BG_CARD_INNER = Color.parseColor("#181D25")
    private val BG_ICON_BADGE = Color.parseColor("#252B36")
    private val BG_SEGMENT_TRACK = Color.parseColor("#222731")
    private val BG_SEGMENT_ACTIVE = Color.parseColor("#424854")
    private val BG_TOAST = Color.parseColor("#F5121218")
    private val BG_STAGE = Color.parseColor("#09090D")
    private val BG_BTN_SECONDARY = Color.parseColor("#1E232D")
    private val BORDER_SUBTLE = Color.parseColor("#1FFFFFFF")
    private val BORDER_TOAST = Color.parseColor("#2BFFFFFF")
    private val TEXT_SECONDARY = Color.parseColor("#9CA3AF")
    private val SWITCH_ON_GREEN = Color.parseColor("#34C759")
    private val GRADIENT_START = Color.parseColor("#7C3AED")
    private val GRADIENT_END = Color.parseColor("#EC4899")
    private val STATUS_ACTIVE_BG = Color.parseColor("#2422C55E")
    private val STATUS_ACTIVE_TEXT = Color.parseColor("#4ADE80")
    private val STATUS_WARN_BG = Color.parseColor("#26F59E0B")
    private val STATUS_WARN_TEXT = Color.parseColor("#FBBF24")

    /** Switch bergaya iOS (hijau cerah saat aktif) */
    private class IosToggleSwitch(
        ctx: Context,
        initialChecked: Boolean,
        private val onCheckedChange: (Boolean) -> Unit
    ) : View(ctx) {
        private val dp = ctx.resources.displayMetrics.density
        private var checked = initialChecked
        private var fraction = if (initialChecked) 1f else 0f
        private var animator: ValueAnimator? = null

        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
        }
        private val trackRect = RectF()

        init {
            isClickable = true
            setOnClickListener { setChecked(!checked, notify = true) }
        }

        fun setChecked(next: Boolean, notify: Boolean = false) {
            if (checked == next) return
            checked = next
            animator?.cancel()
            animator = ValueAnimator.ofFloat(fraction, if (checked) 1f else 0f).apply {
                duration = 170L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    fraction = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
            if (notify) onCheckedChange(checked)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension((50 * dp).toInt(), (30 * dp).toInt())
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val r = h * 0.5f
            trackRect.set(0f, 0f, w, h)

            trackPaint.color = Color.parseColor("#323844")
            trackPaint.alpha = 255
            canvas.drawRoundRect(trackRect, r, r, trackPaint)

            if (fraction > 0.01f) {
                trackPaint.color = SWITCH_ON_GREEN
                trackPaint.alpha = (fraction * 255).toInt().coerceIn(0, 255)
                canvas.drawRoundRect(trackRect, r, r, trackPaint)
            }

            val pad = 2.5f * dp
            val thumbR = (h - pad * 2f) * 0.5f
            val cx = pad + thumbR + (w - (pad + thumbR) * 2f) * fraction
            canvas.drawCircle(cx, h * 0.5f, thumbR, thumbPaint)
        }
    }

    /** Slider putih bersih dengan thumb pil besar ala pengaturan iOS */
    private class IosPillSlider(
        ctx: Context,
        private val minVal: Int,
        private val maxVal: Int,
        initialVal: Int,
        private val onValueChange: (Int) -> Unit
    ) : View(ctx) {
        private val dp = ctx.resources.displayMetrics.density
        private var currentVal = initialVal.coerceIn(minVal, maxVal)
        private var dragging = false

        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#2C323D")
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
        }
        private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
        }
        private val rect = RectF()

        fun setValue(value: Int) {
            val clamped = value.coerceIn(minVal, maxVal)
            if (clamped != currentVal) {
                currentVal = clamped
                invalidate()
            }
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            setMeasuredDimension(w, (36 * dp).toInt())
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            val pad = 16f * dp
            val usableW = (width - pad * 2f).coerceAtLeast(1f)
            val ratio = ((event.x - pad) / usableW).coerceIn(0f, 1f)
            val nextVal = (minVal + (maxVal - minVal) * ratio).roundToInt().coerceIn(minVal, maxVal)

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    dragging = true
                    if (nextVal != currentVal) {
                        currentVal = nextVal
                        onValueChange(currentVal)
                    }
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (nextVal != currentVal) {
                        currentVal = nextVal
                        onValueChange(currentVal)
                        invalidate()
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragging = false
                    invalidate()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val pad = 16f * dp
            val trackH = 5f * dp
            val cy = h * 0.5f
            val top = cy - trackH * 0.5f
            val bottom = cy + trackH * 0.5f
            val r = trackH * 0.5f

            rect.set(pad, top, w - pad, bottom)
            canvas.drawRoundRect(rect, r, r, trackPaint)

            val span = (maxVal - minVal).coerceAtLeast(1).toFloat()
            val ratio = ((currentVal - minVal) / span).coerceIn(0f, 1f)
            val thumbX = pad + (w - pad * 2f) * ratio

            if (thumbX > pad) {
                rect.set(pad, top, thumbX, bottom)
                canvas.drawRoundRect(rect, r, r, fillPaint)
            }

            // Thumb pil oval horizontal seperti di gambar referensi
            val thumbHalfW = if (dragging) 15.5f * dp else 14f * dp
            val thumbHalfH = if (dragging) 10.5f * dp else 9.5f * dp
            rect.set(thumbX - thumbHalfW, cy - thumbHalfH, thumbX + thumbHalfW, cy + thumbHalfH)
            canvas.drawRoundRect(rect, thumbHalfH, thumbHalfH, thumbPaint)
        }
    }

    /**
     * Halaman Pengaturan "Kapsul" lengkap sesuai desain referensi dengan Live Interactive Preview.
     */
    fun showDynamicIslandSettingsDialog(
        activity: Activity,
        island: DynamicIslandOverlay,
        onRequestOverlayPermission: () -> Unit,
        onRequestAccessibilityPermission: () -> Unit
    ) {
        if (activity.isFinishing || activity.isDestroyed) return

        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCancelable(true)

        val dp = activity.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        fun px(v: Float) = (v * dp).toInt()
        fun pxF(v: Float) = v * dp

        val rootPage = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG_PAGE)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // === TOP HEADER (< Kapsul) ===
        val topBar = FrameLayout(activity).apply {
            setPadding(px(16), px(14), px(16), px(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val backBtn = ImageView(activity).apply {
            setImageResource(R.drawable.ic_chevron_up)
            rotation = -90f
            setColorFilter(Color.WHITE)
            setPadding(px(8), px(8), px(8), px(8))
            background = roundedRect(BG_ICON_BADGE, pxF(19f), BORDER_SUBTLE, px(1))
            layoutParams = FrameLayout.LayoutParams(px(38), px(38), Gravity.START or Gravity.CENTER_VERTICAL)
            setOnClickListener { dialog.dismiss() }
        }

        val pageTitle = TextView(activity).apply {
            text = "Kapsul"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }

        topBar.addView(backBtn)
        topBar.addView(pageTitle)
        rootPage.addView(topBar)

        // === LIVE PREVIEW CARD (Menampilkan perubahan kapsul secara real-time) ===
        val previewBox = FrameLayout(activity).apply {
            background = roundedRect(BG_CARD_INNER, pxF(22f), Color.parseColor("#18FFFFFF"), px(1))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                px(108)
            ).apply {
                marginStart = px(16)
                marginEnd = px(16)
                bottomMargin = px(10)
            }
        }

        // Ikon indikator kiri (•••) & kanan (baterai mini) seperti bezel atas HP
        val dotsRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START
            ).apply {
                marginStart = px(18)
                topMargin = px(16)
            }
        }
        repeat(3) { idx ->
            val d = View(activity).apply {
                background = roundedRect(Color.parseColor("#9CA3AF"), pxF(2f), Color.TRANSPARENT, 0)
                layoutParams = LinearLayout.LayoutParams(px(5), px(3.5f)).apply {
                    if (idx < 2) marginEnd = px(3)
                }
            }
            dotsRow.addView(d)
        }

        val miniBattery = View(activity).apply {
            background = roundedRect(Color.TRANSPARENT, pxF(4f), Color.parseColor("#9CA3AF"), px(1))
            layoutParams = FrameLayout.LayoutParams(px(18), px(10), Gravity.TOP or Gravity.END).apply {
                marginEnd = px(18)
                topMargin = px(14)
            }
        }

        // Kapsul Pratinjau Hidup
        val previewBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(Color.BLACK)
            setStroke(px(1), Color.parseColor("#24FFFFFF"))
        }

        val previewPill = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = previewBg
            setPadding(px(8), px(4), px(10), px(4))
        }

        val prevCover = ImageView(activity).apply {
            setImageResource(R.mipmap.ic_launcher)
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LinearLayout.LayoutParams(px(22), px(22)).apply {
                marginEnd = px(7)
            }
            clipToRoundRect(pxF(6f))
        }

        val prevLeftText = TextView(activity).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val prevCameraHole = View(activity).apply {
            background = roundedRect(Color.parseColor("#1A1F28"), pxF(8f), Color.parseColor("#2E3644"), px(1))
            layoutParams = LinearLayout.LayoutParams(px(28), px(16)).apply {
                marginStart = px(4)
                marginEnd = px(4)
            }
        }

        val prevRightText = TextView(activity).apply {
            setTextColor(Color.parseColor("#D4D4D8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val prevWave = DynamicIslandOverlay.AudioWaveformView(activity).apply {
            setAccentColor(Color.parseColor("#F59E0B"))
            setPlaying(true)
            layoutParams = LinearLayout.LayoutParams(px(18), px(14)).apply {
                marginStart = px(6)
            }
        }

        previewPill.addView(prevCover)
        previewPill.addView(prevLeftText)
        previewPill.addView(prevCameraHole)
        previewPill.addView(prevRightText)
        previewPill.addView(prevWave)

        previewBox.addView(dotsRow)
        previewBox.addView(miniBattery)
        previewBox.addView(previewPill)
        rootPage.addView(previewBox)

        fun refreshPreview() {
            val wDp = island.getPillWidthDp().coerceIn(110, 265)
            val hDp = island.getPillHeightDp()
            val rDp = island.getEffectiveCornerRadiusDp()
            val mergeTop = island.isMergeWithTopEdge()
            val showCover = island.isShowCover()
            val textMode = island.getTextMode()
            val showEq = island.isShowEqualizer()
            val gapMode = island.getLyricGapMode()
            val gapDp = island.getEffectiveLyricGapDp()

            val rPx = pxF(rDp.toFloat())
            if (mergeTop) {
                previewBg.cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, rPx, rPx, rPx, rPx)
            } else {
                previewBg.cornerRadius = rPx
            }

            previewPill.layoutParams = FrameLayout.LayoutParams(
                px(wDp),
                px(hDp),
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply {
                topMargin = if (mergeTop) 0 else px(8)
            }

            val artSize = px((hDp - 14).coerceIn(18, 28))
            prevCover.layoutParams = LinearLayout.LayoutParams(artSize, artSize).apply {
                marginEnd = px(7)
            }
            prevCover.visibility = if (showCover) View.VISIBLE else View.GONE

            prevWave.setShape(island.getEqualizerShape())
            prevWave.visibility = if (showEq) View.VISIBLE else View.GONE

            if (textMode == "none") {
                prevLeftText.visibility = View.GONE
                prevCameraHole.visibility = View.GONE
                prevRightText.visibility = View.GONE
            } else {
                val hasGap = textMode == "lyrics" && gapMode != "off" && gapDp > 0
                val hNorm = ((hDp - 28f) / (54f - 28f)).coerceIn(0f, 1f)
                val wNorm = ((wDp - 110f) / (250f - 110f)).coerceIn(0f, 1f)
                val prevTextSp = ((9.5f + hNorm * 7.5f) * (0.85f + wNorm * 0.23f) * (if (hasGap) 0.90f else 1.0f)).coerceIn(9.0f, 18.0f)
                prevLeftText.setTextSize(TypedValue.COMPLEX_UNIT_SP, prevTextSp)
                prevRightText.setTextSize(TypedValue.COMPLEX_UNIT_SP, prevTextSp)
                prevLeftText.visibility = View.VISIBLE
                if (hasGap) {
                    prevLeftText.text = if (textMode == "lyrics") "Baris lirik" else "WANZIFY"
                    prevCameraHole.visibility = View.VISIBLE
                    prevCameraHole.layoutParams = LinearLayout.LayoutParams(px(gapDp.coerceAtMost(56)), px(16)).apply {
                        marginStart = px(4)
                        marginEnd = px(4)
                    }
                    prevRightText.visibility = View.VISIBLE
                    prevRightText.text = if (textMode == "lyrics") "berjalan di si" else "Now Playing"
                } else {
                    prevLeftText.text = if (textMode == "lyrics") "Baris lirik berjalan di sini" else "WANZIFY"
                    prevCameraHole.visibility = View.GONE
                    prevRightText.visibility = View.GONE
                }
            }
        }
        refreshPreview()

        // === SCROLLABLE SETTINGS BODY ===
        val scroll = ScrollView(activity).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16), px(4), px(16), px(28))
        }

        fun sectionHeader(title: String): TextView = TextView(activity).apply {
            text = title
            setTextColor(TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(px(4), px(12), px(4), px(8))
        }

        fun groupCard(): LinearLayout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(14), px(14), px(14), px(14))
            background = roundedRect(BG_CARD_INNER, pxF(20f), Color.parseColor("#14FFFFFF"), px(1))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        fun iconBadge(iconRes: Int, rotateDeg: Float = 0f): FrameLayout {
            val box = FrameLayout(activity).apply {
                background = roundedRect(BG_ICON_BADGE, pxF(10f), Color.TRANSPARENT, 0)
                layoutParams = LinearLayout.LayoutParams(px(32), px(32)).apply {
                    marginEnd = px(12)
                }
            }
            val iv = ImageView(activity).apply {
                setImageResource(iconRes)
                rotation = rotateDeg
                setColorFilter(Color.parseColor("#E5E7EB"))
                setPadding(px(7), px(7), px(7), px(7))
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            }
            box.addView(iv)
            return box
        }

        fun buildSegmentedControl(
            options: List<Pair<String, String>>,
            selectedKey: String,
            onSelect: (String) -> Unit
        ): Pair<LinearLayout, (String) -> Unit> {
            val track = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(px(3), px(3), px(3), px(3))
                background = roundedRect(BG_SEGMENT_TRACK, pxF(18f), Color.TRANSPARENT, 0)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = px(44)
                    topMargin = px(10)
                }
            }

            val tabs = mutableMapOf<String, TextView>()
            fun updateSelection(activeKey: String) {
                tabs.forEach { (key, tv) ->
                    val active = key == activeKey
                    tv.background = if (active) {
                        roundedRect(BG_SEGMENT_ACTIVE, pxF(15f), Color.TRANSPARENT, 0)
                    } else {
                        ColorDrawable(Color.TRANSPARENT)
                    }
                    tv.setTextColor(if (active) Color.WHITE else Color.parseColor("#D1D5DB"))
                }
            }

            options.forEach { (key, label) ->
                val tab = TextView(activity).apply {
                    text = label
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    gravity = Gravity.CENTER
                    setPadding(px(6), px(9), px(6), px(9))
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    setOnClickListener {
                        updateSelection(key)
                        onSelect(key)
                        refreshPreview()
                    }
                }
                tabs[key] = tab
                track.addView(tab)
            }
            updateSelection(selectedKey)
            return Pair(track, ::updateSelection)
        }

        val resetCallbacks = mutableListOf<() -> Unit>()

        // =====================================================================
        // SECTION 1: ISI (Sampul, Teks, Equalizer, Bentuk equalizer)
        // =====================================================================
        body.addView(sectionHeader("Isi"))
        val isiCard = groupCard()

        // 1. Sampul
        val coverRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = px(16) }
        }
        val coverLbl = TextView(activity).apply {
            text = "Sampul"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val coverSwitch = IosToggleSwitch(activity, island.isShowCover()) { checked ->
            island.setShowCover(checked)
            refreshPreview()
        }
        resetCallbacks.add { coverSwitch.setChecked(island.isShowCover(), notify = false) }
        coverRow.addView(iconBadge(R.drawable.ic_music_note))
        coverRow.addView(coverLbl)
        coverRow.addView(coverSwitch)
        isiCard.addView(coverRow)

        // 2. Teks (Tanpa | Judul | Lirik)
        val textHeaderRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val textLbl = TextView(activity).apply {
            text = "Teks"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        textHeaderRow.addView(iconBadge(R.drawable.ic_open_in_new))
        textHeaderRow.addView(textLbl)
        isiCard.addView(textHeaderRow)

        val (textSeg, updateTextSeg) = buildSegmentedControl(
            listOf("none" to "Tanpa", "title" to "Judul", "lyrics" to "Lirik"),
            island.getTextMode()
        ) { mode ->
            island.setTextMode(mode)
        }
        textSeg.layoutParams = (textSeg.layoutParams as LinearLayout.LayoutParams).apply {
            bottomMargin = px(16)
        }
        resetCallbacks.add { updateTextSeg(island.getTextMode()) }
        isiCard.addView(textSeg)

        // 3. Equalizer
        val eqRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = px(16) }
        }
        val eqLbl = TextView(activity).apply {
            text = "Equalizer"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val eqSwitch = IosToggleSwitch(activity, island.isShowEqualizer()) { checked ->
            island.setShowEqualizer(checked)
            refreshPreview()
        }
        resetCallbacks.add { eqSwitch.setChecked(island.isShowEqualizer(), notify = false) }
        eqRow.addView(iconBadge(R.drawable.ic_settings))
        eqRow.addView(eqLbl)
        eqRow.addView(eqSwitch)
        isiCard.addView(eqRow)

        // 4. Bentuk equalizer (Batang | Gelombang | Titik)
        val eqShapeHeader = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val eqShapeLbl = TextView(activity).apply {
            text = "Bentuk equalizer"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        eqShapeHeader.addView(iconBadge(R.drawable.ic_music_note))
        eqShapeHeader.addView(eqShapeLbl)
        isiCard.addView(eqShapeHeader)

        val (eqShapeSeg, updateEqShapeSeg) = buildSegmentedControl(
            listOf("bars" to "Batang", "wave" to "Gelombang", "dots" to "Titik"),
            island.getEqualizerShape()
        ) { shape ->
            island.setEqualizerShape(shape)
        }
        resetCallbacks.add { updateEqShapeSeg(island.getEqualizerShape()) }
        isiCard.addView(eqShapeSeg)

        body.addView(isiCard)

        // =====================================================================
        // SECTION 2: UKURAN (Lebar, Tinggi, Sudut)
        // =====================================================================
        body.addView(sectionHeader("Ukuran"))
        val ukuranCard = groupCard()

        fun addSizeRow(
            iconRes: Int,
            rotateIcon: Float,
            label: String,
            minVal: Int,
            maxVal: Int,
            getter: () -> Int,
            formatter: (Int) -> String,
            onChange: (Int) -> Unit,
            isLast: Boolean = false
        ) {
            val topRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val lbl = TextView(activity).apply {
                text = label
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val valText = TextView(activity).apply {
                text = formatter(getter())
                setTextColor(TEXT_SECONDARY)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            }
            topRow.addView(iconBadge(iconRes, rotateIcon))
            topRow.addView(lbl)
            topRow.addView(valText)

            val slider = IosPillSlider(activity, minVal, maxVal, getter()) { v ->
                valText.text = formatter(v)
                onChange(v)
                refreshPreview()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = px(32)
                    topMargin = px(4)
                    if (!isLast) bottomMargin = px(12)
                }
            }

            resetCallbacks.add {
                val cur = getter()
                valText.text = formatter(cur)
                slider.setValue(cur)
            }

            ukuranCard.addView(topRow)
            ukuranCard.addView(slider)
        }

        addSizeRow(
            iconRes = R.drawable.ic_open_in_new,
            rotateIcon = 45f,
            label = "Lebar",
            minVal = 110,
            maxVal = 300,
            getter = { island.getPillWidthDp() },
            formatter = { "$it dp" },
            onChange = { island.setPillWidthDp(it) }
        )

        addSizeRow(
            iconRes = R.drawable.ic_open_in_new,
            rotateIcon = 0f,
            label = "Tinggi",
            minVal = 28,
            maxVal = 54,
            getter = { island.getPillHeightDp() },
            formatter = { "$it dp" },
            onChange = { island.setPillHeightDp(it) }
        )

        addSizeRow(
            iconRes = R.drawable.ic_settings,
            rotateIcon = 0f,
            label = "Sudut",
            minVal = 0,
            maxVal = 27,
            getter = { island.getEffectiveCornerRadiusDp() },
            formatter = { v ->
                val maxR = (island.getPillHeightDp() / 2).coerceAtLeast(1)
                if (v >= maxR) "Kapsul" else "$v dp"
            },
            onChange = { island.setCornerRadiusSettingDp(it) },
            isLast = true
        )

        body.addView(ukuranCard)

        // =====================================================================
        // SECTION 3: KAMERA DEPAN (Menyatu dengan tepi atas & Celah lirik)
        // =====================================================================
        body.addView(sectionHeader("Kamera depan"))
        val kameraCard = groupCard()

        // 1. Menyatu dengan tepi atas
        val mergeRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = px(16) }
        }
        val mergeCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val mergeTitle = TextView(activity).apply {
            text = "Menyatu dengan tepi atas"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            includeFontPadding = false
        }
        val mergeSub = TextView(activity).apply {
            text = "Melingkari kamera depan"
            setTextColor(TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, px(2), 0, 0)
            includeFontPadding = false
        }
        mergeCol.addView(mergeTitle)
        mergeCol.addView(mergeSub)

        val mergeSwitch = IosToggleSwitch(activity, island.isMergeWithTopEdge()) { checked ->
            island.setMergeWithTopEdge(checked)
            refreshPreview()
        }
        resetCallbacks.add { mergeSwitch.setChecked(island.isMergeWithTopEdge(), notify = false) }
        mergeRow.addView(iconBadge(R.drawable.ic_chevron_up, 180f))
        mergeRow.addView(mergeCol)
        mergeRow.addView(mergeSwitch)
        kameraCard.addView(mergeRow)

        // 2. Celah lirik (Mati | Otomatis | Atur)
        val gapHeader = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val gapLbl = TextView(activity).apply {
            text = "Celah lirik"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        gapHeader.addView(iconBadge(R.drawable.ic_settings))
        gapHeader.addView(gapLbl)
        kameraCard.addView(gapHeader)

        // Slider Lebar celah (muncul saat Celah lirik = Atur)
        val manualGapBox = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (island.getLyricGapMode() == "manual") View.VISIBLE else View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = px(44)
                topMargin = px(12)
            }
        }
        val manualGapTop = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val manualGapLbl = TextView(activity).apply {
            text = "Lebar celah kamera"
            setTextColor(Color.parseColor("#E5E7EB"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val manualGapVal = TextView(activity).apply {
            text = "${island.getManualLyricGapWidthDp()} dp"
            setTextColor(TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        }
        manualGapTop.addView(manualGapLbl)
        manualGapTop.addView(manualGapVal)

        val manualGapSlider = IosPillSlider(activity, 14, 72, island.getManualLyricGapWidthDp()) { v ->
            manualGapVal.text = "$v dp"
            island.setManualLyricGapWidthDp(v)
            refreshPreview()
        }
        manualGapBox.addView(manualGapTop)
        manualGapBox.addView(manualGapSlider)

        val (gapSeg, updateGapSeg) = buildSegmentedControl(
            listOf("off" to "Mati", "auto" to "Otomatis", "manual" to "Atur"),
            island.getLyricGapMode()
        ) { mode ->
            island.setLyricGapMode(mode)
            manualGapBox.visibility = if (mode == "manual") View.VISIBLE else View.GONE
        }
        resetCallbacks.add {
            val m = island.getLyricGapMode()
            updateGapSeg(m)
            manualGapBox.visibility = if (m == "manual") View.VISIBLE else View.GONE
            val g = island.getManualLyricGapWidthDp()
            manualGapVal.text = "$g dp"
            manualGapSlider.setValue(g)
        }

        kameraCard.addView(gapSeg)
        kameraCard.addView(manualGapBox)
        body.addView(kameraCard)

        // =====================================================================
        // SECTION 4: SISTEM & POSISI (Izin Overlay, Di Depan Status Bar, Posisi X/Y)
        // =====================================================================
        body.addView(sectionHeader("Sistem & Posisi"))
        val sysCard = groupCard()

        // Toggle Aktifkan Dynamic Island
        val activeRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = px(14) }
        }
        val activeLbl = TextView(activity).apply {
            text = "Aktifkan Dynamic Island"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val activeSwitch = IosToggleSwitch(activity, island.isEnabled()) { checked ->
            island.setEnabled(checked)
        }
        resetCallbacks.add { activeSwitch.setChecked(island.isEnabled(), notify = false) }
        activeRow.addView(activeLbl)
        activeRow.addView(activeSwitch)
        sysCard.addView(activeRow)

        // Status Di Depan Status Bar
        val aboveActive = island.isAboveStatusBarActive()
        val sbRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = px(12) }
        }
        val sbLbl = TextView(activity).apply {
            text = "Di depan baterai & sinyal"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val sbAction = TextView(activity).apply {
            text = if (aboveActive) "Aktif" else "Aktifkan"
            setTextColor(if (aboveActive) STATUS_ACTIVE_TEXT else Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(px(12), px(6), px(12), px(6))
            background = if (aboveActive) {
                roundedRect(STATUS_ACTIVE_BG, pxF(12f), Color.TRANSPARENT, 0)
            } else {
                GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(GRADIENT_START, GRADIENT_END)
                ).apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = pxF(12f)
                }
            }
            if (!aboveActive) {
                setOnClickListener {
                    dialog.dismiss()
                    onRequestAccessibilityPermission()
                }
            }
        }
        sbRow.addView(sbLbl)
        sbRow.addView(sbAction)
        sysCard.addView(sbRow)

        // Mode tampil (Selalu | Latar Belakang)
        val (modeSeg, updateModeSeg) = buildSegmentedControl(
            listOf("always" to "Selalu Tampil", "background" to "Latar Belakang"),
            island.getMode()
        ) { mode ->
            island.setMode(mode)
        }
        modeSeg.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = px(14) }
        resetCallbacks.add { updateModeSeg(island.getMode()) }
        sysCard.addView(modeSeg)

        // Slider Posisi Atas/Bawah (Y) & Kiri/Kanan (X)
        val maxYDp = ((activity.resources.displayMetrics.heightPixels / dp).toInt() - 88).coerceAtLeast(120)
        val maxXDp = ((activity.resources.displayMetrics.widthPixels / dp).toInt() / 2 - 50).coerceAtLeast(80)

        fun addPosSlider(label: String, minV: Int, maxV: Int, getter: () -> Int, onChg: (Int) -> Unit) {
            val r = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            val l = TextView(activity).apply {
                text = label
                setTextColor(Color.parseColor("#E5E7EB"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val v = TextView(activity).apply {
                text = "${getter()} dp"
                setTextColor(TEXT_SECONDARY)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            }
            r.addView(l)
            r.addView(v)
            val s = IosPillSlider(activity, minV, maxV, getter()) { actual ->
                v.text = "$actual dp"
                onChg(actual)
                refreshPreview()
            }
            resetCallbacks.add {
                val cur = getter()
                v.text = "$cur dp"
                s.setValue(cur)
            }
            sysCard.addView(r)
            sysCard.addView(s)
        }

        addPosSlider("Posisi Atas / Bawah (Y)", 0, maxYDp, { island.getOffsetYDp() }) { island.setOffsetYDp(it) }
        addPosSlider("Posisi Kiri / Kanan (X)", -maxXDp, maxXDp, { island.getOffsetXDp() }) { island.setOffsetXDp(it) }

        if (!Settings.canDrawOverlays(activity) && !aboveActive) {
            val permBtn = TextView(activity).apply {
                text = "Beri Izin Tampil di Atas Aplikasi Lain"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(px(12), px(10), px(12), px(10))
                background = roundedRect(BG_BTN_SECONDARY, pxF(14f), BORDER_SUBTLE, px(1))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = px(8) }
                setOnClickListener {
                    dialog.dismiss()
                    onRequestOverlayPermission()
                }
            }
            sysCard.addView(permBtn)
        }

        // Tombol Reset Pengaturan
        val resetBtn = TextView(activity).apply {
            text = "Reset ke Default"
            setTextColor(Color.parseColor("#F87171"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(px(12), px(11), px(12), px(11))
            background = roundedRect(BG_BTN_SECONDARY, pxF(14f), BORDER_SUBTLE, px(1))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = px(10) }
            setOnClickListener {
                island.resetPreferences()
                resetCallbacks.forEach { it() }
                refreshPreview()
                showToast(
                    context = activity,
                    title = "Pengaturan Kapsul Direset",
                    subtitle = "Semua tampilan, ukuran, dan posisi kembali ke default",
                    hostActivity = activity
                )
            }
        }
        sysCard.addView(resetBtn)
        body.addView(sysCard)

        scroll.addView(body)
        rootPage.addView(scroll)

        island.onSettingsChanged = {
            mainHandler.post {
                resetCallbacks.forEach { it() }
                refreshPreview()
            }
        }

        dialog.setOnDismissListener {
            island.onSettingsChanged = null
        }

        dialog.setContentView(rootPage)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(BG_PAGE))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        dialog.show()
    }

    /**
     * Dialog Izin Dynamic Island bergaya dark-glass modern sesuai identitas visual WANZIFY.
     */
    fun showOverlayPermissionDialog(
        activity: Activity,
        onAllow: () -> Unit,
        onLater: (() -> Unit)? = null
    ) {
        if (activity.isFinishing || activity.isDestroyed) return

        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCancelable(true)
        dialog.setCanceledOnTouchOutside(true)

        val dp = activity.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        fun pxF(v: Float) = v * dp

        val screenW = activity.resources.displayMetrics.widthPixels
        val cardW = minOf(screenW - px(40), px(344))

        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(px(22), px(22), px(22), px(20))
            background = roundedRect(BG_SURFACE, pxF(28f), BORDER_SUBTLE, px(1))
            layoutParams = FrameLayout.LayoutParams(cardW, FrameLayout.LayoutParams.WRAP_CONTENT)
            clearClippedShadow()
        }

        val previewStage = FrameLayout(activity).apply {
            background = roundedRect(BG_STAGE, pxF(20f), Color.parseColor("#18FFFFFF"), px(1))
            setPadding(px(14), px(16), px(14), px(16))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = px(18) }
        }

        val miniPill = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(8), px(5), px(12), px(5))
            background = roundedRect(Color.BLACK, pxF(18f), Color.parseColor("#24FFFFFF"), px(1))
            layoutParams = FrameLayout.LayoutParams(px(176), px(34), Gravity.CENTER)
        }

        val miniLogo = ImageView(activity).apply {
            setImageResource(R.mipmap.ic_launcher)
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LinearLayout.LayoutParams(px(22), px(22)).apply { marginEnd = px(8) }
            clipToRoundRect(pxF(7f))
        }

        val miniTitleCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val miniTitle = TextView(activity).apply {
            text = "WANZIFY"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            includeFontPadding = false
        }

        val miniSub = TextView(activity).apply {
            text = "Dynamic Island"
            setTextColor(TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f)
            includeFontPadding = false
        }
        miniTitleCol.addView(miniTitle)
        miniTitleCol.addView(miniSub)

        val miniWave = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = px(6) }
        }

        val barHeights = intArrayOf(7, 13, 10, 14, 8)
        val barColors = intArrayOf(
            Color.parseColor("#8B5CF6"),
            Color.parseColor("#A855F7"),
            Color.parseColor("#D946EF"),
            Color.parseColor("#EC4899"),
            Color.parseColor("#60A5FA")
        )
        for (i in barHeights.indices) {
            val bar = View(activity).apply {
                background = roundedRect(barColors[i], pxF(2f), Color.TRANSPARENT, 0)
                layoutParams = LinearLayout.LayoutParams(px(2), px(barHeights[i])).apply {
                    if (i < barHeights.lastIndex) marginEnd = px(2)
                }
            }
            miniWave.addView(bar)
        }

        miniPill.addView(miniLogo)
        miniPill.addView(miniTitleCol)
        miniPill.addView(miniWave)
        previewStage.addView(miniPill)

        val titleTv = TextView(activity).apply {
            text = "Aktifkan Dynamic Island"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = px(8) }
        }

        val descTv = TextView(activity).apply {
            text = "Izinkan WANZIFY tampil di atas aplikasi lain agar Dynamic Island bergaya iPhone tetap muncul, bebas digeser, dan bisa dikontrol di latar belakang."
            setTextColor(TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setLineSpacing(pxF(3f), 1.0f)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = px(20) }
        }

        val btnRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val btnLater = TextView(activity).apply {
            text = "Nanti"
            setTextColor(Color.parseColor("#D4D4D8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            background = roundedRect(BG_BTN_SECONDARY, pxF(23f), BORDER_SUBTLE, px(1))
            layoutParams = LinearLayout.LayoutParams(0, px(46), 1f).apply { marginEnd = px(10) }
            setOnClickListener {
                dialog.dismiss()
                onLater?.invoke()
            }
        }

        val btnAllow = TextView(activity).apply {
            text = "Izinkan"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(GRADIENT_START, GRADIENT_END)
            ).apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = pxF(23f)
            }
            layoutParams = LinearLayout.LayoutParams(0, px(46), 1.25f)
            setOnClickListener {
                dialog.dismiss()
                onAllow()
            }
        }

        btnRow.addView(btnLater)
        btnRow.addView(btnAllow)

        card.addView(previewStage)
        card.addView(titleTv)
        card.addView(descTv)
        card.addView(btnRow)

        val wrapper = FrameLayout(activity).apply {
            setBackgroundColor(Color.TRANSPARENT)
            addView(card)
        }

        dialog.setContentView(wrapper)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setDimAmount(0.72f)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }

        card.alpha = 0f
        card.scaleX = 0.92f
        card.scaleY = 0.92f
        dialog.show()
        card.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(240L)
            .setInterpolator(OvershootInterpolator(0.8f))
            .start()
    }

    /** Floating Toast Banner modern WANZIFY */
    fun showToast(
        context: Context,
        title: String,
        subtitle: String? = null,
        durationMs: Long = 3200L,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null,
        hostActivity: Activity? = null
    ) {
        val appCtx = context.applicationContext
        mainHandler.post {
            dismissActiveToastImmediate()

            val accSvc = MediaBridge.accessibilityService
            val canDrawOverlay = (accSvc != null) || Settings.canDrawOverlays(appCtx)
            val validActivity = hostActivity?.takeIf { !it.isFinishing && !it.isDestroyed }

            if (!canDrawOverlay && validActivity == null) {
                val fallback = if (subtitle.isNullOrBlank()) title else "$title — $subtitle"
                Toast.makeText(appCtx, fallback, Toast.LENGTH_SHORT).show()
                return@post
            }

            val uiCtx: Context = validActivity ?: appCtx
            val banner = buildToastView(
                ctx = uiCtx,
                title = title,
                subtitle = subtitle,
                actionLabel = actionLabel,
                onAction = {
                    dismissActiveToastAnimated()
                    onAction?.invoke()
                },
                onDismiss = { dismissActiveToastAnimated() }
            )

            val dp = uiCtx.resources.displayMetrics.density
            fun px(v: Int) = (v * dp).toInt()

            val shown = if (canDrawOverlay) {
                attachOverlayToast(appCtx, banner, px(72))
            } else {
                attachDecorToast(validActivity!!, banner, px(76))
            }

            if (!shown) {
                val fallback = if (subtitle.isNullOrBlank()) title else "$title — $subtitle"
                Toast.makeText(appCtx, fallback, Toast.LENGTH_SHORT).show()
                return@post
            }

            banner.alpha = 0f
            banner.translationY = px(22).toFloat()
            banner.scaleX = 0.95f
            banner.scaleY = 0.95f
            banner.animate()
                .alpha(1f)
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(240L)
                .setInterpolator(DecelerateInterpolator(1.6f))
                .start()

            val task = Runnable { dismissActiveToastAnimated() }
            dismissRunnable = task
            mainHandler.postDelayed(task, durationMs.coerceIn(1800L, 5500L))
        }
    }

    private fun buildToastView(
        ctx: Context,
        title: String,
        subtitle: String?,
        actionLabel: String?,
        onAction: () -> Unit,
        onDismiss: () -> Unit
    ): FrameLayout {
        val dp = ctx.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        fun pxF(v: Float) = v * dp

        val screenW = ctx.resources.displayMetrics.widthPixels
        val cardW = minOf(screenW - px(32), px(360))

        val root = FrameLayout(ctx).apply {
            setBackgroundColor(Color.TRANSPARENT)
            clearClippedShadow()
        }

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(12), px(11), px(14), px(11))
            background = roundedRect(BG_TOAST, pxF(22f), BORDER_TOAST, px(1))
            layoutParams = FrameLayout.LayoutParams(cardW, FrameLayout.LayoutParams.WRAP_CONTENT)
            clearClippedShadow()
            setOnClickListener { onDismiss() }
        }

        val iconFrame = FrameLayout(ctx).apply {
            background = roundedRect(Color.parseColor("#1D1D26"), pxF(11f), Color.parseColor("#24FFFFFF"), px(1))
            setPadding(px(2), px(2), px(2), px(2))
            layoutParams = LinearLayout.LayoutParams(px(36), px(36)).apply { marginEnd = px(11) }
        }

        val iconView = ImageView(ctx).apply {
            setImageResource(R.mipmap.ic_launcher)
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            clipToRoundRect(pxF(9f))
        }
        iconFrame.addView(iconView)

        val textCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val titleTv = TextView(ctx).apply {
            text = title
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }
        textCol.addView(titleTv)

        if (!subtitle.isNullOrBlank()) {
            val subTv = TextView(ctx).apply {
                text = subtitle
                setTextColor(TEXT_SECONDARY)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setLineSpacing(pxF(1.5f), 1.0f)
                maxLines = 3
                setPadding(0, px(3), 0, 0)
                includeFontPadding = false
            }
            textCol.addView(subTv)
        }

        card.addView(iconFrame)
        card.addView(textCol)

        if (!actionLabel.isNullOrBlank()) {
            val actionBtn = TextView(ctx).apply {
                text = actionLabel
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setPadding(px(12), px(7), px(12), px(7))
                background = GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(GRADIENT_START, GRADIENT_END)
                ).apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = pxF(14f)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = px(10) }
                setOnClickListener { onAction() }
            }
            card.addView(actionBtn)
        }

        root.addView(card)
        return root
    }

    private fun attachOverlayToast(appCtx: Context, view: View, bottomOffsetPx: Int): Boolean {
        val accSvc = MediaBridge.accessibilityService
        val useAcc = (accSvc != null)
        val wm = if (useAcc) {
            accSvc!!.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        } else {
            appCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        } ?: return false

        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN

        val type = if (useAcc) {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = bottomOffsetPx
        }

        return try {
            wm.addView(view, params)
            activeOverlayToast = view
            activeOverlayWm = wm
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun attachDecorToast(activity: Activity, view: View, bottomOffsetPx: Int): Boolean {
        val decor = activity.window?.decorView as? FrameLayout ?: return false
        val lp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply { bottomMargin = bottomOffsetPx }
        return try {
            decor.addView(view, lp)
            activeDecorToast = WeakReference(view)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun dismissActiveToastAnimated() {
        dismissRunnable?.let { mainHandler.removeCallbacks(it) }
        dismissRunnable = null

        val target = activeOverlayToast ?: activeDecorToast?.get()
        if (target == null) {
            dismissActiveToastImmediate()
            return
        }

        val dp = target.resources.displayMetrics.density
        target.animate().cancel()
        target.animate()
            .alpha(0f)
            .translationY(16f * dp)
            .scaleX(0.96f)
            .scaleY(0.96f)
            .setDuration(180L)
            .withEndAction { dismissActiveToastImmediate() }
            .start()
    }

    private fun dismissActiveToastImmediate() {
        dismissRunnable?.let { mainHandler.removeCallbacks(it) }
        dismissRunnable = null

        activeOverlayToast?.let { v ->
            v.animate().cancel()
            try {
                activeOverlayWm?.removeView(v)
            } catch (_: Exception) {
                // ignore
            }
        }
        activeOverlayToast = null
        activeOverlayWm = null

        activeDecorToast?.get()?.let { v ->
            v.animate().cancel()
            (v.parent as? ViewGroup)?.removeView(v)
        }
        activeDecorToast = null
    }

    private fun View.clearClippedShadow() {
        elevation = 0f
        translationZ = 0f
        stateListAnimator = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            outlineAmbientShadowColor = Color.TRANSPARENT
            outlineSpotShadowColor = Color.TRANSPARENT
        }
    }

    private fun View.clipToRoundRect(radiusPx: Float) {
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
            }
        }
    }

    private fun roundedRect(fillColor: Int, radiusPx: Float, strokeColor: Int, strokePx: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(fillColor)
            if (strokePx > 0) {
                setStroke(strokePx, strokeColor)
            }
        }
    }
}
