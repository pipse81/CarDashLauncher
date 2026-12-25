package com.cardash.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.sin

class RadioDialView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var frequencyMhz = 98.2f
    private var isPlaying = false
    private var isDayTheme = false
    private var phase = 0f

    private val handler = Handler(Looper.getMainLooper())
    private val animator = object : Runnable {
        override fun run() {
            if (isPlaying && visibility == VISIBLE) {
                phase += 0.25f
                if (phase > 628f) phase = 0f
                invalidate()
                handler.postDelayed(this, 75L)
            }
        }
    }

    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#475569")
        strokeWidth = 2.5f
        strokeCap = Paint.Cap.ROUND
    }

    private val majorTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#94A3B8")
        strokeWidth = 3.5f
        strokeCap = Paint.Cap.ROUND
    }

    private val needlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF5252")
        strokeWidth = 4.5f
        strokeCap = Paint.Cap.ROUND
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#94A3B8")
        textAlign = Paint.Align.CENTER
    }

    fun setFrequency(freq: Float) {
        frequencyMhz = freq.coerceIn(87.5f, 108.0f)
        invalidate()
    }

    fun setPlaying(playing: Boolean) {
        if (isPlaying == playing) return
        isPlaying = playing
        handler.removeCallbacks(animator)
        if (playing) handler.post(animator)
        invalidate()
    }

    fun setDayTheme(dayMode: Boolean) {
        isDayTheme = dayMode
        tickPaint.color = Color.parseColor(if (dayMode) "#94A3B8" else "#334155")
        majorTickPaint.color = Color.parseColor(if (dayMode) "#475A73" else "#94A3B8")
        needlePaint.color = Color.parseColor(if (dayMode) "#0369A1" else "#00E5FF")
        labelPaint.color = Color.parseColor(if (dayMode) "#475A73" else "#94A3B8")
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (isPlaying) handler.post(animator)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        handler.removeCallbacks(animator)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 20f || h <= 20f) return

        val density = resources.displayMetrics.density
        labelPaint.textSize = 10f * density

        val centerX = w / 2f
        val baselineY = h * 0.88f
        val maxTickH = h * 0.44f
        val spanMhz = 3.0f // shows +/- 1.5 MHz around current frequency

        val startSteps = ((frequencyMhz - spanMhz / 2f) * 10).toInt()
        val endSteps = ((frequencyMhz + spanMhz / 2f) * 10).toInt()

        for (step in startSteps..endSteps) {
            val f = step / 10f
            val ratio = (f - frequencyMhz) / (spanMhz / 2f) // -1..1
            val x = centerX + ratio * (w * 0.46f)
            if (x < 8f || x > w - 8f) continue

            val distFade = (1f - abs(ratio) * 0.65f).coerceIn(0.25f, 1f)
            val isMajor = (step % 5 == 0)
            val wave = if (isPlaying) (0.75f + 0.25f * sin(phase + step * 0.7f)) else 1f
            val tickH = (if (isMajor) maxTickH else maxTickH * 0.55f) * wave

            val p = if (isMajor) majorTickPaint else tickPaint
            p.alpha = (255 * distFade).toInt()
            canvas.drawLine(x, baselineY, x, baselineY - tickH, p)

            if (isMajor) {
                labelPaint.alpha = (230 * distFade).toInt()
                canvas.drawText(String.format("%.1f", f), x, baselineY - maxTickH - 6f * density, labelPaint)
            }
        }

        // Center tuning needle
        needlePaint.alpha = 255
        canvas.drawLine(centerX, baselineY + 2f * density, centerX, baselineY - maxTickH * 1.15f, needlePaint)
    }
}
