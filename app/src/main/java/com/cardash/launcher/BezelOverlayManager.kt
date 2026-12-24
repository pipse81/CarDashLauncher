package com.cardash.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * محرك البرواز التغطية (Seamless Bezel Masking Overlay):
 * يرسم إطاراً دائرياً متطابقاً مع تصميم اللانشر فوق نوافذ خرائط جوجل والراديو FM:
 * 1) طبقة البرواز (غير لمسية - لا تعيق اللمس داخل الخريطة أو الراديو):
 *    تقص الزوايا المربعة القبيحة وتحولها لحواف دائرية 18dp وتغطي الحواف الجانبية والسفلية،
 *    مع إمكانية تفعيل فلتر تعتيم ليلي فوق الخريطة.
 * 2) شريط العنوان البديل (لمسي فقط فوق الشريط الرمادي العلوي للنافذة الحرة):
 *    يُخفي تماماً شريط [ ] [X] الرمادي ويضع مكانه شريطاً أنيقاً متطابق الألوان يحتوي على أزرار سريعة
 *    تعمل بدون فقدان التركيز أو إخفاء خرائط جوجل!
 */
class BezelOverlayManager(private val context: Context) {

    interface OverlayCallbacks {
        fun onToggleDayNight()
        fun onMapsFullscreen()
        fun onMapsDarkDimToggle()
        fun onHideMapsOverlay()
        fun onSelectRadio()
        fun onSelectMusic()
        fun onSelectVideo()
        fun onSelectYoutube()
        fun onHideRightOverlay()
    }

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val density = context.resources.displayMetrics.density

    private var mapsFrameView: BezelFrameView? = null
    private var mapsHeaderView: LinearLayout? = null
    private var mapsBounds: Rect? = null

    private var rightFrameView: BezelFrameView? = null
    private var rightHeaderView: LinearLayout? = null
    private var rightBounds: Rect? = null
    private var rightLabel: String = "الراديو FM"

    private var isDayTheme: Boolean = false
    private var captionMaskHeightDp: Int = 38
    private var mapsNightDimEnabled: Boolean = false
    private var callbacks: OverlayCallbacks? = null

    fun setCallbacks(cb: OverlayCallbacks) {
        callbacks = cb
    }

    fun canDraw(): Boolean = Settings.canDrawOverlays(context)

    fun updateStyle(dayTheme: Boolean, captionHeightDp: Int, nightDimMaps: Boolean) {
        isDayTheme = dayTheme
        captionMaskHeightDp = captionHeightDp.coerceIn(26, 56)
        mapsNightDimEnabled = nightDimMaps

        mapsBounds?.let { showMapsBezel(it) }
        rightBounds?.let { showRightBezel(it, rightLabel) }
    }

    fun showMapsBezel(bounds: Rect) {
        mapsBounds = Rect(bounds)
        if (!canDraw() || bounds.width() < 120 || bounds.height() < 120) return
        hideMapsBezel(keepBounds = true)

        val pad = dp(3)
        val captionPx = dp(captionMaskHeightDp)
        val frameRect = Rect(
            (bounds.left - pad).coerceAtLeast(0),
            (bounds.top - pad).coerceAtLeast(0),
            bounds.right + pad,
            bounds.bottom + pad
        )

        // 1. طبقة البرواز الدائري غير اللمسية (تغطي الجوانب والزوايا المربعة + تعتيم ليلي اختياري)
        val frame = BezelFrameView(context).apply {
            configure(
                outerBgColor = outerBgColor(),
                strokeColor = strokeColor(),
                cornerRadiusPx = dp(18).toFloat(),
                topInsetPx = (captionPx + pad).toFloat(),
                sideInsetPx = (pad + dp(2)).toFloat(),
                bottomInsetPx = (pad + dp(2)).toFloat(),
                innerDimAlpha = if (!isDayTheme && mapsNightDimEnabled) 0x52 else 0x00
            )
        }
        addOverlayView(frame, frameRect, touchable = false)
        mapsFrameView = frame

        // 2. شريط التغطية العلوي الأنيق (يغطي الشريط الرمادي [ ] [X] لخرائط جوجل بالكامل)
        val inset = dp(2)
        val headerRect = Rect(
            bounds.left + inset,
            bounds.top + inset,
            bounds.right - inset,
            bounds.top + captionPx
        )
        val header = buildMapsHeaderBar()
        addOverlayView(header, headerRect, touchable = true)
        mapsHeaderView = header
    }

    fun showRightBezel(bounds: Rect, title: String) {
        rightBounds = Rect(bounds)
        rightLabel = title
        if (!canDraw() || bounds.width() < 120 || bounds.height() < 120) return
        hideRightBezel(keepBounds = true)

        val pad = dp(3)
        val captionPx = dp(captionMaskHeightDp)
        val frameRect = Rect(
            (bounds.left - pad).coerceAtLeast(0),
            (bounds.top - pad).coerceAtLeast(0),
            bounds.right + pad,
            bounds.bottom + pad
        )

        // 1. طبقة البرواز الدائري غير اللمسية فوق الراديو / يوتيوب / التطبيق الجانبي
        val frame = BezelFrameView(context).apply {
            configure(
                outerBgColor = outerBgColor(),
                strokeColor = strokeColor(),
                cornerRadiusPx = dp(18).toFloat(),
                topInsetPx = (captionPx + pad).toFloat(),
                sideInsetPx = (pad + dp(2)).toFloat(),
                bottomInsetPx = (pad + dp(2)).toFloat(),
                innerDimAlpha = 0x00
            )
        }
        addOverlayView(frame, frameRect, touchable = false)
        rightFrameView = frame

        // 2. شريط التغطية العلوي الأنيق (يغطي الشريط الرمادي للراديو ويوفر تبديل الميديا مباشرة)
        val inset = dp(2)
        val headerRect = Rect(
            bounds.left + inset,
            bounds.top + inset,
            bounds.right - inset,
            bounds.top + captionPx
        )
        val header = buildRightHeaderBar(title)
        addOverlayView(header, headerRect, touchable = true)
        rightHeaderView = header
    }

    fun hideMapsBezel(keepBounds: Boolean = false) {
        removeOverlaySafe(mapsFrameView)
        removeOverlaySafe(mapsHeaderView)
        mapsFrameView = null
        mapsHeaderView = null
        if (!keepBounds) mapsBounds = null
    }

    fun hideRightBezel(keepBounds: Boolean = false) {
        removeOverlaySafe(rightFrameView)
        removeOverlaySafe(rightHeaderView)
        rightFrameView = null
        rightHeaderView = null
        if (!keepBounds) rightBounds = null
    }

    fun hideAllTemporarily() {
        removeOverlaySafe(mapsFrameView)
        removeOverlaySafe(mapsHeaderView)
        removeOverlaySafe(rightFrameView)
        removeOverlaySafe(rightHeaderView)
        mapsFrameView = null
        mapsHeaderView = null
        rightFrameView = null
        rightHeaderView = null
    }

    fun restoreAllIfActive() {
        if (!canDraw()) return
        mapsBounds?.let { showMapsBezel(it) }
        rightBounds?.let { showRightBezel(it, rightLabel) }
    }

    fun hasActiveMapsBezel(): Boolean = mapsBounds != null
    fun hasActiveRightBezel(): Boolean = rightBounds != null

    private fun buildMapsHeaderBar(): LinearLayout {
        val bar = createStyledHeaderContainer()
        val titleTv = TextView(context).apply {
            text = "خرائط جوجل"
            setTextColor(primaryTextColor())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        bar.addView(titleTv)

        bar.addView(createPillAction(if (mapsNightDimEnabled) "تعتيم ✓" else "تعتيم") {
            callbacks?.onMapsDarkDimToggle()
        })
        bar.addView(createPillAction(if (isDayTheme) "ليلي" else "نهاري") {
            callbacks?.onToggleDayNight()
        })
        bar.addView(createPillAction("⛶") {
            callbacks?.onMapsFullscreen()
        })
        bar.addView(createPillAction("✕", isDanger = true) {
            callbacks?.onHideMapsOverlay()
        })
        return bar
    }

    private fun buildRightHeaderBar(title: String): LinearLayout {
        val bar = createStyledHeaderContainer()
        val titleTv = TextView(context).apply {
            text = title
            setTextColor(accentColor())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        bar.addView(titleTv)

        bar.addView(createPillAction("FM") { callbacks?.onSelectRadio() })
        bar.addView(createPillAction("موسيقى") { callbacks?.onSelectMusic() })
        bar.addView(createPillAction("فيديو") { callbacks?.onSelectVideo() })
        bar.addView(createPillAction("يوتيوب") { callbacks?.onSelectYoutube() })
        bar.addView(createPillAction("✕", isDanger = true) { callbacks?.onHideRightOverlay() })
        return bar
    }

    private fun createStyledHeaderContainer(): LinearLayout {
        val r = dp(18).toFloat()
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(cardSurfaceColor())
            setStroke(dp(1), strokeColor())
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            background = bg
            setPadding(dp(12), dp(2), dp(8), dp(2))
        }
    }

    private fun createPillAction(label: String, isDanger: Boolean = false, onClick: () -> Unit): TextView {
        val pillBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(8).toFloat()
            setColor(
                when {
                    isDanger -> Color.parseColor(if (isDayTheme) "#FEE2E2" else "#3B151D")
                    isDayTheme -> Color.parseColor("#E2E8F0")
                    else -> Color.parseColor("#1E293B")
                }
            )
            setStroke(
                dp(1),
                if (isDanger) Color.parseColor("#EF4444") else strokeColor()
            )
        }
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            dp(26)
        ).apply {
            marginStart = dp(5)
        }
        return TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            setTextColor(
                when {
                    isDanger -> Color.parseColor(if (isDayTheme) "#DC2626" else "#FCA5A5")
                    else -> primaryTextColor()
                }
            )
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            background = pillBg
            setPadding(dp(8), 0, dp(8), 0)
            layoutParams = lp
            setOnClickListener { onClick() }
        }
    }

    private fun addOverlayView(view: View, rect: Rect, touchable: Boolean) {
        val baseFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL

        val flags = if (touchable) {
            baseFlags
        } else {
            baseFlags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }

        val lp = WindowManager.LayoutParams(
            rect.width(),
            rect.height(),
            rect.left,
            rect.top,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
            }
        }

        try {
            wm.addView(view, lp)
        } catch (_: Exception) {
        }
    }

    private fun removeOverlaySafe(view: View?) {
        if (view == null) return
        try {
            wm.removeViewImmediate(view)
        } catch (_: Exception) {
            try {
                wm.removeView(view)
            } catch (_: Exception) {
            }
        }
    }

    private fun outerBgColor(): Int = Color.parseColor(if (isDayTheme) "#E2E8F0" else "#090D16")
    private fun cardSurfaceColor(): Int = Color.parseColor(if (isDayTheme) "#FFFFFF" else "#141B2D")
    private fun strokeColor(): Int = Color.parseColor(if (isDayTheme) "#CBD5E1" else "#24304A")
    private fun primaryTextColor(): Int = Color.parseColor(if (isDayTheme) "#0F172A" else "#F8FAFC")
    private fun accentColor(): Int = Color.parseColor(if (isDayTheme) "#0284C7" else "#00E5FF")

    private fun dp(value: Int): Int = (value * density).toInt().coerceAtLeast(1)

    /**
     * رسم البرواز الدائري (الزوايا المربعة تُغطّى بلون خلفية اللانشر، ويُترك الوسط شفافاً تماماً للمس)
     */
    private class BezelFrameView(context: Context) : View(context) {
        private var outerBg = Color.parseColor("#090D16")
        private var borderColor = Color.parseColor("#24304A")
        private var cornerRadius = 36f
        private var topInset = 76f
        private var sideInset = 6f
        private var bottomInset = 6f
        private var innerDimAlpha = 0

        private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }
        private val outerPath = Path()
        private val cutoutPath = Path()
        private val borderRect = RectF()
        private val cutoutRect = RectF()

        fun configure(
            outerBgColor: Int,
            strokeColor: Int,
            cornerRadiusPx: Float,
            topInsetPx: Float,
            sideInsetPx: Float,
            bottomInsetPx: Float,
            innerDimAlpha: Int
        ) {
            this.outerBg = outerBgColor
            this.borderColor = strokeColor
            this.cornerRadius = cornerRadiusPx
            this.topInset = topInsetPx
            this.sideInset = sideInsetPx
            this.bottomInset = bottomInsetPx
            this.innerDimAlpha = innerDimAlpha
            maskPaint.color = outerBgColor
            borderPaint.color = strokeColor
            borderPaint.strokeWidth = 1.6f * resources.displayMetrics.density
            dimPaint.color = Color.argb(innerDimAlpha, 9, 13, 22)
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            // منطقة العرض الشفافة داخل البرواز (حواف سفلية دائرية متطابقة مع البطاقة)
            cutoutRect.set(sideInset, topInset, w - sideInset, h - bottomInset)
            val r = cornerRadius
            val bottomRadii = floatArrayOf(0f, 0f, 0f, 0f, r, r, r, r)

            outerPath.reset()
            outerPath.addRect(0f, 0f, w, h, Path.Direction.CW)

            cutoutPath.reset()
            cutoutPath.addRoundRect(cutoutRect, bottomRadii, Path.Direction.CW)
            outerPath.op(cutoutPath, Path.Op.DIFFERENCE)

            // رسم البرواز الخارجي الذي يغطي الزوايا المربعة والحواف القبيحة
            canvas.drawPath(outerPath, maskPaint)

            // فلتر التعتيم الليلي الاختياري فوق الخريطة
            if (innerDimAlpha > 0) {
                canvas.drawPath(cutoutPath, dimPaint)
            }

            // رسم إطار البطاقة الدائري الكامل
            borderRect.set(sideInset, sideInset, w - sideInset, h - bottomInset)
            canvas.drawRoundRect(borderRect, r, r, borderPaint)
        }
    }
}
