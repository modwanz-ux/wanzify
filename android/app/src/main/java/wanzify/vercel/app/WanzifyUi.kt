package wanzify.vercel.app

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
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
import android.widget.TextView
import android.widget.Toast
import java.lang.ref.WeakReference

object WanzifyUi {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeOverlayToast: View? = null
    private var activeOverlayWm: WindowManager? = null
    private var activeDecorToast: WeakReference<View>? = null
    private var dismissRunnable: Runnable? = null

    private val BG_SURFACE = Color.parseColor("#13131A")
    private val BG_TOAST = Color.parseColor("#F5121218")
    private val BG_STAGE = Color.parseColor("#09090D")
    private val BG_BTN_SECONDARY = Color.parseColor("#1E1E28")
    private val BORDER_SUBTLE = Color.parseColor("#26FFFFFF")
    private val BORDER_TOAST = Color.parseColor("#2BFFFFFF")
    private val TEXT_SECONDARY = Color.parseColor("#A1A1AA")
    private val GRADIENT_START = Color.parseColor("#7C3AED")
    private val GRADIENT_END = Color.parseColor("#EC4899")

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

        // === Pratinjau Mini Dynamic Island ===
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

        // === Judul & Deskripsi ===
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

        // === Chip Fitur Singkat ===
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

        // === Tombol Aksi Pil Modern ===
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
     * Floating Toast Banner modern yang selaras dengan UI WANZIFY, tidak terpotong,
     * dan bisa tampil di dalam aplikasi maupun di layar utama HP.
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

            val canDrawOverlay = Settings.canDrawOverlays(appCtx)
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

            // Animasi masuk halus (hardware-accelerated)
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
            mainHandler.postDelayed(task, durationMs.coerceIn(1800L, 5000L))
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

        // Ikon WANZIFY dengan frame halus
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

        // Teks Judul & Subjudul (penuh tanpa terpotong)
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
        val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return false
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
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
