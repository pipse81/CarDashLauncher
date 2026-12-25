package com.cardash.launcher

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.TextView

class CarSplitAccessibilityService : AccessibilityService() {

    companion object {
        private const val MAPS_PKG = "com.google.android.apps.maps"

        @Volatile
        private var instance: CarSplitAccessibilityService? = null

        @Volatile
        var isCarDashVisible: Boolean = false

        @Volatile
        var isCarDashInSplitMode: Boolean = false

        fun isEnabled(): Boolean = instance != null

        fun startSplitWithGoogleMaps(onComplete: (Boolean) -> Unit) {
            val svc = instance
            if (svc == null) {
                onComplete(false)
                return
            }
            svc.beginSmartSplitSequence(onComplete)
        }

        fun setKeepScreenAwake(enabled: Boolean) {
            instance?.updateKeepAwakeOverlay(enabled)
        }

        fun setDayTheme(dayMode: Boolean) {
            instance?.updateReturnPillTheme(dayMode)
        }

        fun onMainActivityVisibilityChanged(visible: Boolean, inSplit: Boolean) {
            isCarDashVisible = visible
            isCarDashInSplitMode = inSplit
            instance?.refreshReturnPillVisibility()
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var wm: WindowManager? = null
    private var keepAwakeView: View? = null
    private var returnDashPill: TextView? = null
    private var isDayTheme: Boolean = false
    private var keepAwakeEnabled: Boolean = true
    private var carSessionActive: Boolean = false

    // State machine for reliable Split-Screen on 2GB RAM tablets
    private var awaitingMapsWindowForSplit = false
    private var splitCallback: ((Boolean) -> Unit)? = null
    private var mapsTimeoutRunnable: Runnable? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        wm = getSystemService(WINDOW_SERVICE) as WindowManager

        val prefs = getSharedPreferences("car_dash_prefs", MODE_PRIVATE)
        keepAwakeEnabled = prefs.getBoolean("keep_screen_awake", true)
        isDayTheme = prefs.getInt("theme_mode", 0) == 1

        if (keepAwakeEnabled) {
            updateKeepAwakeOverlay(true)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return

        // 1. If we're waiting for Google Maps to finish loading so we can split it reliably:
        if (awaitingMapsWindowForSplit && pkg == MAPS_PKG) {
            awaitingMapsWindowForSplit = false
            mapsTimeoutRunnable?.let { handler.removeCallbacks(it) }
            // Wait 450ms for Maps window to finish rendering, then split & dock CarDash on right
            handler.postDelayed({ executeToggleAndDockCarDash() }, 450L)
        }

        // 2. Show/Hide the sleek floating '⌂ Dash' button when user opens Settings/FM/YouTube
        if (pkg == packageName) {
            carSessionActive = true
            isCarDashVisible = true
            refreshReturnPillVisibility()
        } else if (carSessionActive && pkg != "com.android.systemui" && pkg != MAPS_PKG) {
            // Another app (Settings, FM Radio, YouTube, etc.) was opened from CarDash
            refreshReturnPillVisibility()
        }
    }

    override fun onInterrupt() {
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        removeViewSafe(keepAwakeView)
        removeViewSafe(returnDashPill)
        keepAwakeView = null
        returnDashPill = null
        if (instance === this) instance = null
    }

    // === 1. Smart Event-Driven Split-Screen Sequence (Fixes Maps staying Fullscreen on 2GB RAM) ===
    private fun beginSmartSplitSequence(onComplete: (Boolean) -> Unit) {
        val mapsIntent = packageManager.getLaunchIntentForPackage(MAPS_PKG)
        if (mapsIntent == null) {
            onComplete(false)
            return
        }

        carSessionActive = true
        splitCallback = onComplete
        awaitingMapsWindowForSplit = true
        mapsTimeoutRunnable?.let { handler.removeCallbacks(it) }

        mapsIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        try {
            startActivity(mapsIntent)
        } catch (_: Exception) {
            awaitingMapsWindowForSplit = false
            onComplete(false)
            return
        }

        // Fallback timeout (2.4s) in case Maps was already active and didn't fire a new window event
        val fallback = Runnable {
            if (awaitingMapsWindowForSplit) {
                awaitingMapsWindowForSplit = false
                executeToggleAndDockCarDash()
            }
        }
        mapsTimeoutRunnable = fallback
        handler.postDelayed(fallback, 2400L)
    }

    private fun executeToggleAndDockCarDash() {
        val toggled = performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
        if (!toggled) {
            splitCallback?.invoke(false)
            splitCallback = null
            return
        }

        // Launch CarDash Pro into the adjacent right pane after split-screen opens
        handler.postDelayed({
            launchCarDashAdjacent()

            // Verify after 900ms: if CarDash didn't dock into split-screen on a slow 2GB RAM boot, retry once
            handler.postDelayed({
                if (!isCarDashInSplitMode) {
                    launchCarDashAdjacent()
                }
                splitCallback?.invoke(true)
                splitCallback = null
            }, 900L)
        }, 700L)
    }

    private fun launchCarDashAdjacent() {
        val dashIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        try {
            startActivity(dashIntent)
        } catch (_: Exception) {
        }
    }

    private fun bringCarDashBackIntoCurrentPane() {
        val dashIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        try {
            startActivity(dashIntent)
        } catch (_: Exception) {
        }
    }

    // === 2. Permanent Keep-Screen-Awake Overlay (Works even when Maps or Settings has focus!) ===
    private fun updateKeepAwakeOverlay(enabled: Boolean) {
        keepAwakeEnabled = enabled
        handler.post {
            removeViewSafe(keepAwakeView)
            keepAwakeView = null
            if (!enabled) return@post

            val v = View(this)
            val lp = WindowManager.LayoutParams(
                1,
                1,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
            }
            try {
                wm?.addView(v, lp)
                keepAwakeView = v
            } catch (_: Exception) {
            }
        }
    }

    // === 3. Sleek Floating '⌂ Dash' Return Button (Appears ONLY when inside Settings/Apps!) ===
    private fun refreshReturnPillVisibility() {
        handler.post {
            val shouldShow = carSessionActive && !isCarDashVisible
            if (shouldShow) {
                showReturnPill()
            } else {
                removeViewSafe(returnDashPill)
                returnDashPill = null
            }
        }
    }

    private fun updateReturnPillTheme(dayMode: Boolean) {
        isDayTheme = dayMode
        handler.post {
            returnDashPill?.let { styleReturnPill(it) }
        }
    }

    private fun showReturnPill() {
        if (returnDashPill != null) {
            styleReturnPill(returnDashPill!!)
            return
        }
        val d = resources.displayMetrics.density
        val pill = TextView(this).apply {
            text = "⌂ Dash"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding((14 * d).toInt(), (8 * d).toInt(), (14 * d).toInt(), (8 * d).toInt())
            setOnClickListener {
                bringCarDashBackIntoCurrentPane()
            }
        }
        styleReturnPill(pill)

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            x = (14 * d).toInt()
            y = (58 * d).toInt()
        }
        try {
            wm?.addView(pill, lp)
            returnDashPill = pill
        } catch (_: Exception) {
        }
    }

    private fun styleReturnPill(pill: TextView) {
        val d = resources.displayMetrics.density
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 18f * d
            setColor(Color.parseColor(if (isDayTheme) "#EE0369A1" else "#EE00E5FF"))
            setStroke((1.5f * d).toInt(), Color.parseColor(if (isDayTheme) "#FFFFFF" else "#090D16"))
        }
        pill.background = bg
        pill.setTextColor(Color.parseColor(if (isDayTheme) "#FFFFFF" else "#090D16"))
    }

    private fun removeViewSafe(view: View?) {
        if (view == null) return
        try {
            wm?.removeViewImmediate(view)
        } catch (_: Exception) {
            try {
                wm?.removeView(view)
            } catch (_: Exception) {
            }
        }
    }
}
