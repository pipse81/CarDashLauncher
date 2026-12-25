package com.cardash.launcher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.View
import java.util.Calendar
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

class ModernAnalogClockView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val calendar: Calendar = Calendar.getInstance()
    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            if (visibility == VISIBLE) invalidate()
            handler.postDelayed(this, 1000L)
        }
    }

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#334155")
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }

    private val hourPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeWidth = 7f
        strokeCap = Paint.Cap.ROUND
    }

    private val minutePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CBD5E1")
        strokeWidth = 5f
        strokeCap = Paint.Cap.ROUND
    }

    private val secondPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00E5FF")
        strokeWidth = 2.5f
        strokeCap = Paint.Cap.ROUND
    }

    fun setDayTheme(dayMode: Boolean) {
        ringPaint.color = Color.parseColor(if (dayMode) "#94A7BC" else "#334155")
        hourPaint.color = Color.parseColor(if (dayMode) "#132033" else "#FFFFFF")
        minutePaint.color = Color.parseColor(if (dayMode) "#3B4F66" else "#CBD5E1")
        secondPaint.color = Color.parseColor(if (dayMode) "#0369A1" else "#00E5FF")
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        handler.post(ticker)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        handler.removeCallbacks(ticker)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val radius = min(cx, cy) - 10f
        if (radius <= 10f) return

        canvas.drawCircle(cx, cy, radius, ringPaint)

        for (i in 0 until 12) {
            val angle = Math.toRadians((i * 30 - 90).toDouble())
            val startR = if (i % 3 == 0) radius * 0.80f else radius * 0.88f
            val endR = radius * 0.96f
            canvas.drawLine(
                (cx + cos(angle) * startR).toFloat(),
                (cy + sin(angle) * startR).toFloat(),
                (cx + cos(angle) * endR).toFloat(),
                (cy + sin(angle) * endR).toFloat(),
                ringPaint
            )
        }

        calendar.timeInMillis = System.currentTimeMillis()
        val sec = calendar.get(Calendar.SECOND)
        val min = calendar.get(Calendar.MINUTE)
        val hr = calendar.get(Calendar.HOUR)

        drawHand(canvas, cx, cy, (hr + min / 60f) * 30f, radius * 0.48f, hourPaint)
        drawHand(canvas, cx, cy, (min + sec / 60f) * 6f, radius * 0.70f, minutePaint)
        drawHand(canvas, cx, cy, sec * 6f, radius * 0.78f, secondPaint)
        canvas.drawCircle(cx, cy, 5.5f, secondPaint)
    }

    private fun drawHand(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        degrees: Float,
        length: Float,
        paint: Paint
    ) {
        val angle = Math.toRadians((degrees - 90f).toDouble())
        canvas.drawLine(
            cx,
            cy,
            (cx + cos(angle) * length).toFloat(),
            (cy + sin(angle) * length).toFloat(),
            paint
        )
    }
}
