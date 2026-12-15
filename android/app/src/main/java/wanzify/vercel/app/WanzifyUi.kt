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

    private val BG_SURFACE = Color.parseColor("#13131A")
    private val BG_CARD_INNER = Color.parseColor("#1A1A24")
    private val BG_TOAST = Color.parseColor("#F5121218")
    private val BG_STAGE = Color.parseColor("#09090D")
    private val BG_BTN_SECONDARY = Color.parseColor("#1E1E28")
    private val BORDER_SUBTLE = Color.parseColor("#26FFFFFF")
    private val BORDER_TOAST = Color.parseColor("#2BFFFFFF")
    private val TEXT_SECONDARY = Color.parseColor("#A1A1AA")
    private val GRADIENT_START = Color.parseColor("#7C3AED")
    private val GRADIENT_END = Color.parseColor("#EC4899")
    private val STATUS_ACTIVE_BG = Color.parseColor("#2422C55E")
    private val STATUS_ACTIVE_TEXT = Color.parseColor("#4ADE80")
    private val STATUS_WARN_BG = Color.parseColor("#26F59E0B")
    private val STATUS_WARN_TEXT = Color.parseColor("#FBBF24")

    /** Custom Switch pil gradien ungu-magenta sesuai tema WANZIFY */
    private class WanzifySwitch(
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
        private var gradientShader: LinearGradient? = null
        private var lastW = 0

        init {
            isClickable = true
            setOnClickListener {
                setChecked(!checked, notify = true)
            }
        }

        fun setChecked(next: Boolean, notify: Boolean = false) {
            if (checked == next) return
            checked = next
            animator?.cancel()
            animator = ValueAnimator.ofFloat(fraction, if (checked) 1f else 0f).apply {
                duration = 180L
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
            setMeasuredDimension((48 * dp).toInt(), (28 * dp).toInt())
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            if (lastW != width) {
                lastW = width
                gradientShader = LinearGradient(
                    0f, 0f, w, 0f,
                    GRADIENT_START, GRADIENT_END,
                    Shader.TileMode.CLAMP
                )
            }

            val r = h * 0.5f
            trackRect.set(0f, 0f, w, h)

            // Latar off
            trackPaint.shader = null
            trackPaint.color = Color.parseColor("#2B2B38")
            trackPaint.alpha = 255
            canvas.drawRoundRect(trackRect, r, r, trackPaint)

            // Latar on (gradien fade-in)
            if (fraction > 0.01f) {
                trackPaint.shader = gradientShader
                trackPaint.alpha = (fraction * 255).toInt().coerceIn(0, 255)
                canvas.drawRoundRect(trackRect, r, r, trackPaint)
            }

            val pad = 3f * dp
            val thumbR = (h - pad * 2f) * 0.5f
            val cx = pad + thumbR + (w - (pad + thumbR) * 2f) * fraction
            canvas.drawCircle(cx, h * 0.5f, thumbR, thumbPaint)
        }
    }

    /** Custom Slider gradien ungu-magenta dengan thumb putih bersih */
    private class WanzifySlider(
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
            color = Color.parseColor("#262633")
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val thumbHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#44EC4899")
        }
        private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
        }
        private val rect = RectF()
        private var lastW = 0

        fun setValue(value: Int) {
            val clamped = value.coerceIn(minVal, maxVal)
            if (clamped != currentVal) {
                currentVal = clamped
                invalidate()
            }
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            setMeasuredDimension(w, (34 * dp).toInt())
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            val pad = 11f * dp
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

            val pad = 11f * dp
            val trackH = 5f * dp
            val cy = h * 0.5f
            val top = cy - trackH * 0.5f
            val bottom = cy + trackH * 0.5f
            val r = trackH * 0.5f

            if (lastW != width) {
                lastW = width
                fillPaint.shader = LinearGradient(
                    pad, 0f, w - pad, 0f,
                    GRADIENT_START, GRADIENT_END,
                    Shader.TileMode.CLAMP
                )
            }

            rect.set(pad, top, w - pad, bottom)
            canvas.drawRoundRect(rect, r, r, trackPaint)

            val span = (maxVal - minVal).coerceAtLeast(1).toFloat()
            val ratio = ((currentVal - minVal) / span).coerceIn(0f, 1f)
            val thumbX = pad + (w - pad * 2f) * ratio

            if (thumbX > pad + 1f) {
                rect.set(pad, top, thumbX, bottom)
                canvas.drawRoundRect(rect, r, r, fillPaint)
            }

            if (dragging) {
                canvas.drawCircle(thumbX, cy, 13f * dp, thumbHaloPaint)
            }
            canvas.drawCircle(thumbX, cy, if (dragging) 9.5f * dp else 8.5f * dp, thumbPaint)
        }
    }

    /**
     * Dialog Pengaturan Dynamic Island bergaya dark-glass premium sesuai identitas WANZIFY.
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
        dialog.setCanceledOnTouchOutside(true)

        val dp = activity.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        fun pxF(v: Float) = v * dp

        val screenW = activity.resources.displayMetrics.widthPixels
        val cardW = minOf(screenW - px(32), px(360))

        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20), px(20), px(20), px(18))
            background = roundedRect(BG_SURFACE, pxF(28f), BORDER_SUBTLE, px(1))
            layoutParams = FrameLayout.LayoutParams(cardW, FrameLayout.LayoutParams.WRAP_CONTENT)
            clearClippedShadow()
        }

        // === Header (Logo + Judul + Tombol Tutup Bulat) ===
        val headerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = px(16)
            }
        }

        val appIcon = ImageView(activity).apply {
            setImageResource(R.mipmap.ic_launcher)
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LinearLayout.LayoutParams(px(34), px(34)).apply {
                marginEnd = px(11)
            }
            clipToRoundRect(pxF(10f))
        }

        val headerTextCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val headerTitle = TextView(activity).apply {
            text = "Pengaturan Dynamic Island"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            includeFontPadding = false
        }

        val headerSub = TextView(activity).apply {
            text = "Kustomisasi posisi, ukuran & tampilan"
            setTextColor(TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(0, px(2), 0, 0)
            includeFontPadding = false
        }
        headerTextCol.addView(headerTitle)
        headerTextCol.addView(headerSub)

        val closeBtn = ImageView(activity).apply {
            setImageResource(R.drawable.ic_close)
            setColorFilter(Color.parseColor("#D4D4D8"))
            setPadding(px(7), px(7), px(7), px(7))
            background = roundedRect(BG_BTN_SECONDARY, pxF(16f), BORDER_SUBTLE, px(1))
            layoutParams = LinearLayout.LayoutParams(px(32), px(32))
            setOnClickListener { dialog.dismiss() }
        }

        headerRow.addView(appIcon)
        headerRow.addView(headerTextCol)
        headerRow.addView(closeBtn)
        card.addView(headerRow)

        val contentCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        // === 1. Toggle Aktifkan Dynamic Island ===
        val enableCard = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(14), px(12), px(14), px(12))
            background = roundedRect(BG_CARD_INNER, pxF(18f), Color.parseColor("#1AFFFFFF"), px(1))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = px(10)
            }
        }

        val enableCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val enableTitle = TextView(activity).apply {
            text = "Aktifkan Dynamic Island"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            includeFontPadding = false
        }
        val enableSub = TextView(activity).apply {
            text = "Tampilkan kapsul pemutar musik melayang"
            setTextColor(TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(0, px(2), 0, 0)
            includeFontPadding = false
        }
        enableCol.addView(enableTitle)
        enableCol.addView(enableSub)

        val enableSwitch = WanzifySwitch(activity, island.isEnabled()) { checked ->
            island.setEnabled(checked)
        }
        enableCard.addView(enableCol)
        enableCard.addView(enableSwitch)
        contentCol.addView(enableCard)

        // === 2. Kartu Tampil di Depan Status Bar (Baterai, Sinyal, Wi-Fi) ===
        val aboveActive = island.isAboveStatusBarActive()
        val statusBarCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(14), px(12), px(14), px(12))
            background = roundedRect(BG_CARD_INNER, pxF(18f), Color.parseColor("#1AFFFFFF"), px(1))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = px(12)
            }
        }

        val sbTopRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val sbTitle = TextView(activity).apply {
            text = "Di Depan Status Bar"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val sbBadge = TextView(activity).apply {
            text = if (aboveActive) "Aktif" else "Belum Aktif"
            setTextColor(if (aboveActive) STATUS_ACTIVE_TEXT else STATUS_WARN_TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(px(9), px(4), px(9), px(4))
            background = roundedRect(
                if (aboveActive) STATUS_ACTIVE_BG else STATUS_WARN_BG,
                pxF(10f),
                Color.TRANSPARENT,
                0
            )
        }
        sbTopRow.addView(sbTitle)
        sbTopRow.addView(sbBadge)

        val sbDesc = TextView(activity).apply {
            text = if (aboveActive) {
                "Dynamic Island tampil di depan indikator baterai, sinyal data & Wi-Fi."
            } else {
                "Aktifkan Aksesibilitas WANZIFY agar Dynamic Island menutupi baterai, sinyal & Wi-Fi di semua layar."
            }
            setTextColor(TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setLineSpacing(pxF(2f), 1.0f)
            setPadding(0, px(5), 0, if (aboveActive) 0 else px(10))
        }

        statusBarCard.addView(sbTopRow)
        statusBarCard.addView(sbDesc)

        if (!aboveActive) {
            val btnEnableAcc = TextView(activity).apply {
                text = "Aktifkan Aksesibilitas WANZIFY"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(px(12), px(9), px(12), px(9))
                background = GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(GRADIENT_START, GRADIENT_END)
                ).apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = pxF(14f)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                setOnClickListener {
                    dialog.dismiss()
                    onRequestAccessibilityPermission()
                }
            }
            statusBarCard.addView(btnEnableAcc)
        }
        contentCol.addView(statusBarCard)

        // === 3. Segmented Control Mode Tampil ===
        val modeLabel = TextView(activity).apply {
            text = "Mode Tampil"
            setTextColor(Color.parseColor("#D4D4D8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = px(6)
            }
        }
        contentCol.addView(modeLabel)

        val segmentTrack = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(px(4), px(4), px(4), px(4))
            background = roundedRect(BG_STAGE, pxF(16f), Color.parseColor("#1CFFFFFF"), px(1))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = px(14)
            }
        }

        lateinit var segAlways: TextView
        lateinit var segBg: TextView

        fun updateSegmentStyle(mode: String) {
            val alwaysActive = (mode != "background")
            val activeBg = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(GRADIENT_START, GRADIENT_END)
            ).apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = pxF(12f)
            }
            segAlways.background = if (alwaysActive) activeBg else ColorDrawable(Color.TRANSPARENT)
            segAlways.setTextColor(if (alwaysActive) Color.WHITE else TEXT_SECONDARY)

            val activeBg2 = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(GRADIENT_START, GRADIENT_END)
            ).apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = pxF(12f)
            }
            segBg.background = if (!alwaysActive) activeBg2 else ColorDrawable(Color.TRANSPARENT)
            segBg.setTextColor(if (!alwaysActive) Color.WHITE else TEXT_SECONDARY)
        }

        segAlways = TextView(activity).apply {
            text = "Selalu Tampil"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(px(8), px(9), px(8), px(9))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                island.setMode("always")
                updateSegmentStyle("always")
            }
        }

        segBg = TextView(activity).apply {
            text = "Latar Belakang"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(px(8), px(9), px(8), px(9))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                island.setMode("background")
                updateSegmentStyle("background")
            }
        }

        updateSegmentStyle(island.getMode())
        segmentTrack.addView(segAlways)
        segmentTrack.addView(segBg)
        contentCol.addView(segmentTrack)

        // === 4. Custom Sliders (Y, X, Lebar Kapsul) ===
        val slidersCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(14), px(12), px(14), px(6))
            background = roundedRect(BG_CARD_INNER, pxF(18f), Color.parseColor("#1AFFFFFF"), px(1))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = px(14)
            }
        }

        val sliderUpdaters = mutableListOf<() -> Unit>()

        fun addModernSlider(
            label: String,
            minVal: Int,
            maxVal: Int,
            getter: () -> Int,
            onChange: (Int) -> Unit
        ) {
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            val lbl = TextView(activity).apply {
                text = label
                setTextColor(Color.parseColor("#E4E4E7"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val valBadge = TextView(activity).apply {
                text = "${getter()}dp"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setPadding(px(8), px(3), px(8), px(3))
                background = roundedRect(BG_STAGE, pxF(9f), Color.parseColor("#22FFFFFF"), px(1))
            }
            row.addView(lbl)
            row.addView(valBadge)

            val slider = WanzifySlider(activity, minVal, maxVal, getter()) { actual ->
                valBadge.text = "${actual}dp"
                onChange(actual)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = px(6)
                }
            }

            sliderUpdaters.add {
                val cur = getter()
                valBadge.text = "${cur}dp"
                slider.setValue(cur)
            }

            slidersCard.addView(row)
            slidersCard.addView(slider)
        }

        val maxYDp = ((activity.resources.displayMetrics.heightPixels / dp).toInt() - 88).coerceAtLeast(120)
        val maxXDp = ((activity.resources.displayMetrics.widthPixels / dp).toInt() / 2 - 50).coerceAtLeast(80)

        addModernSlider("Posisi Atas / Bawah (Y)", 0, maxYDp, { island.getOffsetYDp() }) { island.setOffsetYDp(it) }
        addModernSlider("Posisi Kiri / Kanan (X)", -maxXDp, maxXDp, { island.getOffsetXDp() }) { island.setOffsetXDp(it) }
        addModernSlider("Lebar Kapsul", 136, 260, { island.getPillWidthDp() }) { island.setPillWidthDp(it) }

        contentCol.addView(slidersCard)

        if (!Settings.canDrawOverlays(activity) && !aboveActive) {
            val permBtn = TextView(activity).apply {
                text = "Beri Izin Tampil di Atas Aplikasi Lain"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(px(12), px(11), px(12), px(11))
                background = roundedRect(BG_BTN_SECONDARY, pxF(16f), BORDER_SUBTLE, px(1))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = px(12)
                }
                setOnClickListener {
                    dialog.dismiss()
                    onRequestOverlayPermission()
                }
            }
            contentCol.addView(permBtn)
        }

        val scroll = ScrollView(activity).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            addView(contentCol)
        }
        card.addView(scroll)

        // === Footer Tombol Aksi (Reset & Tampilkan Sekarang) ===
        val footerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = px(4)
            }
        }

        val btnReset = TextView(activity).apply {
            text = "Reset"
            setTextColor(Color.parseColor("#D4D4D8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            background = roundedRect(BG_BTN_SECONDARY, pxF(22f), BORDER_SUBTLE, px(1))
            layoutParams = LinearLayout.LayoutParams(0, px(44), 0.85f).apply {
                marginEnd = px(10)
            }
            setOnClickListener {
                island.resetPreferences()
                enableSwitch.setChecked(island.isEnabled(), notify = false)
                updateSegmentStyle(island.getMode())
                sliderUpdaters.forEach { it() }
                showToast(
                    context = activity,
                    title = "Pengaturan Direset",
                    subtitle = "Dynamic Island kembali ke posisi & ukuran default",
                    hostActivity = activity
                )
            }
        }

        val btnShowNow = TextView(activity).apply {
            text = "Tampilkan Sekarang"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(GRADIENT_START, GRADIENT_END)
            ).apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = pxF(22f)
            }
            layoutParams = LinearLayout.LayoutParams(0, px(44), 1.45f)
            setOnClickListener {
                dialog.dismiss()
                if (!island.isAboveStatusBarActive() && !Settings.canDrawOverlays(activity)) {
                    onRequestOverlayPermission()
                } else {
                    island.restoreAndShow()
                }
            }
        }

        footerRow.addView(btnReset)
        footerRow.addView(btnShowNow)
        card.addView(footerRow)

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
        card.scaleX = 0.93f
        card.scaleY = 0.93f
        dialog.show()
        card.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(230L)
            .setInterpolator(OvershootInterpolator(0.7f))
            .start()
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
            ).apply {
                bottomMargin = px(18)
            }
        }

        val miniPill = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(8), px(5), px(12), px(5))
            background = roundedRect(Color.BLACK, pxF(18f), Color.parseColor("#24FFFFFF"), px(1))
            layoutParams = FrameLayout.LayoutParams(
                px(176),
                px(34),
                Gravity.CENTER
            )
        }

        val miniLogo = ImageView(activity).apply {
            setImageResource(R.mipmap.ic_launcher)
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LinearLayout.LayoutParams(px(22), px(22)).apply {
                marginEnd = px(8)
            }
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
            ).apply {
                marginStart = px(6)
            }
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
            ).apply {
                bottomMargin = px(8)
            }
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
            ).apply {
                bottomMargin = px(14)
            }
        }

        val chipsRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = px(20)
            }
        }

        fun makeTag(label: String): TextView = TextView(activity).apply {
            text = label
            setTextColor(Color.parseColor("#D4D4D8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setPadding(px(10), px(5), px(10), px(5))
            background = roundedRect(Color.parseColor("#1A1A23"), pxF(12f), Color.parseColor("#1CFFFFFF"), px(1))
        }

        val tag1 = makeTag("Bebas Digeser").apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = px(6) }
        }
        val tag2 = makeTag("Kontrol Latar Belakang")
        chipsRow.addView(tag1)
        chipsRow.addView(tag2)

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
            layoutParams = LinearLayout.LayoutParams(0, px(46), 1f).apply {
                marginEnd = px(10)
            }
            setOnClickListener {
                dialog.dismiss()
                onLater?.invoke()
            }
        }

        val allowBg = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(GRADIENT_START, GRADIENT_END)
        ).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = pxF(23f)
        }

        val btnAllow = TextView(activity).apply {
            text = "Izinkan"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            background = allowBg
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
        card.addView(chipsRow)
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

    /**
     * Floating Toast Banner modern yang selaras dengan UI WANZIFY.
     */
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
            layoutParams = LinearLayout.LayoutParams(px(36), px(36)).apply {
                marginEnd = px(11)
            }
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
                ).apply {
                    marginStart = px(10)
                }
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
        ).apply {
            bottomMargin = bottomOffsetPx
        }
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
