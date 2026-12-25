package com.cardash.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.view.View

/**
 * Minimalist flat weather readout drawn directly on the plain launcher card background.
 * Zero graphics, zero sky gradients, and zero background animation loop (lowest possible CPU/RAM).
 */
class WeatherVisualView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var tempC: Int? = null
    private var feelsLikeC: Int? = null
    private var humidity: Int? = null
    private var windKmh: Int? = null
    private var description: String = "Tap to refresh"
    private var isDayTheme: Boolean = false

    private val tempPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F8FAFC")
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.LEFT
    }

    private val descPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00E5FF")
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.RIGHT
    }

    private val metaPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#94A3B8")
        typeface = Typeface.DEFAULT
        textAlign = Paint.Align.CENTER
    }

    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#24304A")
        strokeWidth = 1.5f
    }

    fun setDayTheme(dayMode: Boolean) {
        isDayTheme = dayMode
        tempPaint.color = Color.parseColor(if (dayMode) "#132033" else "#F8FAFC")
        descPaint.color = Color.parseColor(if (dayMode) "#0369A1" else "#00E5FF")
        metaPaint.color = Color.parseColor(if (dayMode) "#475A73" else "#94A3B8")
        dividerPaint.color = Color.parseColor(if (dayMode) "#C0CEDE" else "#24304A")
        invalidate()
    }

    fun updateWeather(result: WeatherResult) {
        tempC = result.tempC
        feelsLikeC = result.feelsLikeC
        humidity = result.humidity
        windKmh = result.windKmh
        description = result.description
        invalidate()
    }

    fun setStatusMessage(msg: String) {
        description = msg
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 20f || h <= 20f) return

        val d = resources.displayMetrics.density
        val padH = 14f * d

        // Responsive text sizing so it stays sharp even at 50% split-screen width
        tempPaint.textSize = (h * 0.36f).coerceIn(22f * d, 40f * d)
        descPaint.textSize = (h * 0.16f).coerceIn(12f * d, 18f * d)
        metaPaint.textSize = (h * 0.125f).coerceIn(10f * d, 14f * d)

        val tempText = tempC?.let { "$it°C" } ?: "--°C"
        val tempWidth = tempPaint.measureText(tempText)

        // Top section: Temperature (left) + Condition (right)
        val topBaseline = h * 0.48f
        canvas.drawText(tempText, padH, topBaseline, tempPaint)

        val availDescWidth = (w - padH * 2f - tempWidth - 10f * d).coerceAtLeast(40f)
        val ellipsizedDesc = TextUtils.ellipsize(description, descPaint, availDescWidth, TextUtils.TruncateAt.END).toString()
        canvas.drawText(ellipsizedDesc, w - padH, topBaseline - (tempPaint.textSize * 0.12f), descPaint)

        // Subtle horizontal hairline separator
        val sepY = h * 0.64f
        dividerPaint.strokeWidth = 1f * d
        canvas.drawLine(padH, sepY, w - padH, sepY, dividerPaint)

        // Bottom section: Details (Feels like • Humidity • Wind)
        val details = buildString {
            feelsLikeC?.let { append("Feels $it°") }
            humidity?.let {
                if (isNotEmpty()) append("  •  ")
                append("Hum $it%")
            }
            windKmh?.let {
                if (isNotEmpty()) append("  •  ")
                append("$it km/h")
            }
        }.ifEmpty { "Tap for live weather details" }

        val availMetaWidth = (w - padH * 2f).coerceAtLeast(60f)
        val ellipsizedMeta = TextUtils.ellipsize(details, metaPaint, availMetaWidth, TextUtils.TruncateAt.END).toString()
        val metaBaseline = h * 0.86f
        canvas.drawText(ellipsizedMeta, w / 2f, metaBaseline, metaPaint)
    }
}
