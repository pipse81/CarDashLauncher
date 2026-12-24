package com.cardash.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

class SpeedGaugeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var currentSpeed = 0
    private val maxSpeed = 220f
    private var isDayTheme = false

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1E293B")
        style = Paint.Style.STROKE
        strokeWidth = 20f
        strokeCap = Paint.Cap.ROUND
    }

    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00E5FF")
        style = Paint.Style.STROKE
        strokeWidth = 20f
        strokeCap = Paint.Cap.ROUND
    }

    private val speedTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }

    private val unitTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#94A3B8")
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }

    private val arcRect = RectF()

    fun setDayTheme(dayMode: Boolean) {
        isDayTheme = dayMode
        trackPaint.color = Color.parseColor(if (dayMode) "#CBD5E1" else "#1E293B")
        speedTextPaint.color = Color.parseColor(if (dayMode) "#0F172A" else "#FFFFFF")
        unitTextPaint.color = Color.parseColor(if (dayMode) "#475569" else "#94A3B8")
        updateProgressColor()
        invalidate()
    }

    fun setSpeed(speedKmh: Int) {
        val clamped = speedKmh.coerceIn(0, maxSpeed.toInt())
        if (currentSpeed == clamped) return
        currentSpeed = clamped
        updateProgressColor()
        invalidate()
    }

    private fun updateProgressColor() {
        progressPaint.color = when {
            currentSpeed >= 120 -> Color.parseColor(if (isDayTheme) "#DC2626" else "#FF3D00")
            currentSpeed >= 90 -> Color.parseColor(if (isDayTheme) "#D97706" else "#FFB300")
            else -> Color.parseColor(if (isDayTheme) "#0284C7" else "#00E5FF")
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = min(width, height).toFloat()
        if (size <= 0f) return

        val stroke = (size * 0.085f).coerceIn(12f, 24f)
        trackPaint.strokeWidth = stroke
        progressPaint.strokeWidth = stroke

        val padding = stroke + 10f
        val left = (width - size) / 2f + padding
        val top = (height - size) / 2f + padding
        arcRect.set(left, top, left + size - padding * 2f, top + size - padding * 2f)

        canvas.drawArc(arcRect, 135f, 270f, false, trackPaint)

        val sweepAngle = (currentSpeed / maxSpeed) * 270f
        if (sweepAngle > 0f) {
            canvas.drawArc(arcRect, 135f, sweepAngle, false, progressPaint)
        }

        speedTextPaint.textSize = size * 0.32f
        unitTextPaint.textSize = size * 0.095f

        val centerX = width / 2f
        val centerY = height / 2f + speedTextPaint.textSize * 0.25f
        canvas.drawText(currentSpeed.toString(), centerX, centerY, speedTextPaint)
        canvas.drawText("KM/H", centerX, centerY + unitTextPaint.textSize * 1.7f, unitTextPaint)
    }
}
