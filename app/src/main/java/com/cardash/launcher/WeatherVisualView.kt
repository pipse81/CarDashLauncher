package com.cardash.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

class WeatherVisualView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var tempC: Int? = null
    private var feelsLikeC: Int? = null
    private var humidity: Int? = null
    private var windKmh: Int? = null
    private var weatherCode: Int = 0
    private var isDay: Boolean = true
    private var description: String = "اضغط للتحديث"

    private var animPhase = 0f
    private var isAnimating = false

    private val handler = Handler(Looper.getMainLooper())
    private val animator = object : Runnable {
        override fun run() {
            if (isAnimating && visibility == VISIBLE) {
                animPhase += 0.045f
                if (animPhase > 628.3f) animPhase = 0f
                invalidate()
                // Smooth ~16 FPS for minimal CPU/RAM usage on 2GB tablet
                handler.postDelayed(this, 60L)
            }
        }
    }

    private val clipPath = Path()
    private val cardRect = RectF()
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sunPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val cloudPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#99BAE6FD")
        strokeWidth = 3f
        strokeCap = Paint.Cap.ROUND
    }
    private val starPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E2E8F0")
    }
    private val boltPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FDE047")
        style = Paint.Style.FILL
    }
    private val tempPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.RIGHT
        setShadowLayer(6f, 0f, 2f, Color.parseColor("#88000000"))
    }
    private val descPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F1F5F9")
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.RIGHT
        setShadowLayer(4f, 0f, 1f, Color.parseColor("#88000000"))
    }
    private val metaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#DCE7F5")
        textAlign = Paint.Align.RIGHT
        setShadowLayer(3f, 0f, 1f, Color.parseColor("#88000000"))
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = Color.parseColor("#33FFFFFF")
    }

    private var cachedWidth = 0
    private var cachedHeight = 0
    private var gradientDirty = true

    fun updateWeather(result: WeatherResult) {
        tempC = result.tempC
        feelsLikeC = result.feelsLikeC
        humidity = result.humidity
        windKmh = result.windKmh
        weatherCode = result.weatherCode
        isDay = result.isDay
        description = result.description
        gradientDirty = true
        invalidate()
    }

    fun setStatusMessage(msg: String) {
        description = msg
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isAnimating = true
        handler.post(animator)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        isAnimating = false
        handler.removeCallbacks(animator)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        cachedWidth = w
        cachedHeight = h
        cardRect.set(1f, 1f, w - 1f, h - 1f)
        val radius = 18f * resources.displayMetrics.density
        clipPath.reset()
        clipPath.addRoundRect(cardRect, radius, radius, Path.Direction.CW)
        gradientDirty = true
    }

    private fun refreshGradient() {
        if (cachedWidth <= 0 || cachedHeight <= 0) return
        val colors = getSkyGradientColors()
        bgPaint.shader = LinearGradient(
            0f, 0f, cachedWidth.toFloat(), cachedHeight.toFloat(),
            colors.first, colors.second, Shader.TileMode.CLAMP
        )
        gradientDirty = false
    }

    private fun getSkyGradientColors(): Pair<Int, Int> {
        val t = tempC ?: 24
        return when {
            isStorm() -> Pair(Color.parseColor("#1E293B"), Color.parseColor("#0F172A"))
            isRain() -> Pair(Color.parseColor("#1E3A5F"), Color.parseColor("#172554"))
            isFog() -> Pair(Color.parseColor("#334155"), Color.parseColor("#1E293B"))
            !isDay -> Pair(Color.parseColor("#0F172A"), Color.parseColor("#1E1B4B"))
            t >= 34 -> Pair(Color.parseColor("#EA580C"), Color.parseColor("#7C2D12"))
            t >= 26 -> Pair(Color.parseColor("#0284C7"), Color.parseColor("#1D4ED8"))
            t <= 14 -> Pair(Color.parseColor("#0369A1"), Color.parseColor("#0F172A"))
            else -> Pair(Color.parseColor("#0EA5E9"), Color.parseColor("#1E3A8A"))
        }
    }

    private fun isRain(): Boolean = weatherCode in listOf(51, 53, 55, 61, 63, 65, 80, 81, 82)
    private fun isStorm(): Boolean = weatherCode in listOf(95, 96, 99)
    private fun isFog(): Boolean = weatherCode in listOf(45, 48)
    private fun isCloudy(): Boolean = weatherCode in listOf(1, 2, 3)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        if (gradientDirty) refreshGradient()

        val saveCount = canvas.save()
        canvas.clipPath(clipPath)

        // 1. Natural sky gradient background
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        // 2. Natural animated weather elements on the left side
        val sceneCenterX = width * 0.24f
        val sceneCenterY = height * 0.50f
        val baseSize = min(width * 0.34f, height * 0.72f)

        if (!isDay && !isRain() && !isStorm()) {
            drawNightStars(canvas)
        }

        when {
            isStorm() -> {
                drawCloud(canvas, sceneCenterX, sceneCenterY - baseSize * 0.08f, baseSize * 0.85f, Color.parseColor("#CBD5E1"))
                drawRainDrops(canvas, sceneCenterX, sceneCenterY + baseSize * 0.14f, baseSize)
                if (((animPhase * 4).toInt() % 14) == 0) {
                    drawLightning(canvas, sceneCenterX, sceneCenterY + baseSize * 0.05f, baseSize * 0.45f)
                }
            }
            isRain() -> {
                drawCloud(canvas, sceneCenterX, sceneCenterY - baseSize * 0.10f, baseSize * 0.85f, Color.parseColor("#E2E8F0"))
                drawRainDrops(canvas, sceneCenterX, sceneCenterY + baseSize * 0.12f, baseSize)
            }
            isFog() -> {
                drawFogLayers(canvas, sceneCenterX, sceneCenterY, baseSize)
            }
            isCloudy() -> {
                if (isDay) {
                    drawSun(canvas, sceneCenterX - baseSize * 0.18f, sceneCenterY - baseSize * 0.14f, baseSize * 0.34f)
                } else {
                    drawCrescentMoon(canvas, sceneCenterX - baseSize * 0.18f, sceneCenterY - baseSize * 0.14f, baseSize * 0.30f)
                }
                val drift = sin(animPhase * 0.8f) * (baseSize * 0.07f)
                drawCloud(canvas, sceneCenterX + baseSize * 0.08f + drift, sceneCenterY + baseSize * 0.10f, baseSize * 0.78f, Color.parseColor("#F8FAFC"))
            }
            else -> {
                if (isDay) {
                    drawSun(canvas, sceneCenterX, sceneCenterY, baseSize * 0.42f)
                } else {
                    drawCrescentMoon(canvas, sceneCenterX, sceneCenterY, baseSize * 0.38f)
                }
            }
        }

        // 3. Temperature & interactive details on the right side
        val rightEdge = width - (16f * resources.displayMetrics.density)
        tempPaint.textSize = (height * 0.44f).coerceIn(28f, 64f)
        descPaint.textSize = (height * 0.18f).coerceIn(14f, 24f)
        metaPaint.textSize = (height * 0.14f).coerceIn(11f, 18f)

        val tempText = tempC?.let { "$it°" } ?: "--°"
        val tempY = height * 0.46f
        canvas.drawText(tempText, rightEdge, tempY, tempPaint)

        val descY = height * 0.70f
        canvas.drawText(description, rightEdge, descY, descPaint)

        val details = buildString {
            feelsLikeC?.let { append("محسوسة $it°") }
            humidity?.let {
                if (isNotEmpty()) append(" • ")
                append("رطوبة $it%")
            }
            windKmh?.let {
                if (isNotEmpty()) append(" • ")
                append("$it كم/س")
            }
        }
        val metaText = if (details.isNotEmpty()) details else "اضغط لعرض التفاصيل"
        canvas.drawText(metaText, rightEdge, height * 0.90f, metaPaint)

        canvas.restoreToCount(saveCount)
        canvas.drawPath(clipPath, strokePaint)
    }

    private fun drawSun(canvas: Canvas, cx: Float, cy: Float, radius: Float) {
        val pulse = 1f + 0.06f * sin(animPhase * 1.4f)
        // Outer warm halo
        glowPaint.color = Color.parseColor("#44FBBF24")
        canvas.drawCircle(cx, cy, radius * 1.45f * pulse, glowPaint)

        // Rotating sun rays
        rayPaint.color = Color.parseColor("#FDE047")
        rayPaint.strokeWidth = (radius * 0.14f).coerceAtLeast(3f)
        val rayCount = 8
        for (i in 0 until rayCount) {
            val angle = (i * (Math.PI * 2.0 / rayCount)) + (animPhase * 0.25)
            val r1 = radius * 1.15f
            val r2 = radius * 1.42f * pulse
            canvas.drawLine(
                (cx + cos(angle) * r1).toFloat(),
                (cy + sin(angle) * r1).toFloat(),
                (cx + cos(angle) * r2).toFloat(),
                (cy + sin(angle) * r2).toFloat(),
                rayPaint
            )
        }

        // Core sun disc
        sunPaint.color = Color.parseColor("#FACC15")
        canvas.drawCircle(cx, cy, radius * 0.88f, sunPaint)
        sunPaint.color = Color.parseColor("#FEF08A")
        canvas.drawCircle(cx - radius * 0.18f, cy - radius * 0.18f, radius * 0.40f, sunPaint)
    }

    private fun drawCrescentMoon(canvas: Canvas, cx: Float, cy: Float, radius: Float) {
        glowPaint.color = Color.parseColor("#2A93C5FD")
        canvas.drawCircle(cx, cy, radius * 1.45f, glowPaint)

        sunPaint.color = Color.parseColor("#FEF3C7")
        canvas.drawCircle(cx, cy, radius, sunPaint)

        // Cut-out circle matching night sky to form crescent
        sunPaint.color = Color.parseColor("#131838")
        canvas.drawCircle(cx + radius * 0.36f, cy - radius * 0.22f, radius * 0.85f, sunPaint)
    }

    private fun drawNightStars(canvas: Canvas) {
        val coords = arrayOf(
            0.08f to 0.22f,
            0.16f to 0.78f,
            0.36f to 0.20f,
            0.44f to 0.75f,
            0.52f to 0.30f
        )
        coords.forEachIndexed { idx, (fx, fy) ->
            val twinkle = (0.4f + 0.6f * ((sin(animPhase * 1.8f + idx * 1.5f) + 1f) * 0.5f))
            starPaint.alpha = (twinkle * 220).toInt()
            canvas.drawCircle(width * fx, height * fy, 2.5f + (idx % 2), starPaint)
        }
    }

    private fun drawCloud(canvas: Canvas, cx: Float, cy: Float, size: Float, color: Int) {
        cloudPaint.color = color
        val r = size * 0.24f
        canvas.drawCircle(cx - r * 0.95f, cy + r * 0.2f, r * 0.85f, cloudPaint)
        canvas.drawCircle(cx - r * 0.15f, cy - r * 0.25f, r * 1.10f, cloudPaint)
        canvas.drawCircle(cx + r * 0.85f, cy + r * 0.12f, r * 0.88f, cloudPaint)
        canvas.drawRoundRect(
            cx - r * 1.75f,
            cy + r * 0.1f,
            cx + r * 1.65f,
            cy + r * 1.05f,
            r * 0.5f,
            r * 0.5f,
            cloudPaint
        )
    }

    private fun drawRainDrops(canvas: Canvas, cx: Float, startY: Float, size: Float) {
        val spread = size * 0.70f
        for (i in 0 until 5) {
            val offset = ((animPhase * 18f + i * 11f) % (size * 0.45f))
            val x = cx - spread * 0.5f + (i * (spread / 4f)) - offset * 0.25f
            val y = startY + offset
            canvas.drawLine(x, y, x - 4f, y + 12f, rainPaint)
        }
    }

    private fun drawLightning(canvas: Canvas, cx: Float, startY: Float, size: Float) {
        val path = Path().apply {
            moveTo(cx + size * 0.1f, startY)
            lineTo(cx - size * 0.18f, startY + size * 0.48f)
            lineTo(cx + size * 0.04f, startY + size * 0.48f)
            lineTo(cx - size * 0.12f, startY + size * 0.95f)
            lineTo(cx + size * 0.26f, startY + size * 0.36f)
            lineTo(cx + size * 0.04f, startY + size * 0.36f)
            close()
        }
        canvas.drawPath(path, boltPaint)
    }

    private fun drawFogLayers(canvas: Canvas, cx: Float, cy: Float, size: Float) {
        cloudPaint.color = Color.parseColor("#99CBD5E1")
        for (i in -1..1) {
            val drift = sin(animPhase * 0.9f + i) * 10f
            val y = cy + i * (size * 0.22f)
            canvas.drawRoundRect(
                cx - size * 0.45f + drift,
                y - 5f,
                cx + size * 0.45f + drift,
                y + 5f,
                5f,
                5f,
                cloudPaint
            )
        }
    }
}
