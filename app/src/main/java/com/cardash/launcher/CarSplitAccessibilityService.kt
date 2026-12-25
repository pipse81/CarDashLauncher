package com.cardash.launcher

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent

class CarSplitAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        private var instance: CarSplitAccessibilityService? = null

        fun isEnabled(): Boolean = instance != null

        /**
         * Launches Google Maps on the left pane and CarDash Pro on the right pane
         * using Android's native Split-Screen API (zero title bars, zero disappearance!).
         */
        fun startSplitWithGoogleMaps(onComplete: (Boolean) -> Unit) {
            val svc = instance
            if (svc == null) {
                onComplete(false)
                return
            }
            svc.performSplitSequence(onComplete)
        }
    }

    private val handler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Lightweight: no event processing overhead on 2GB RAM
    }

    override fun onInterrupt() {
    }

    override fun onDestroy() {
        super.onDestroy()
        if (instance === this) instance = null
    }

    private fun performSplitSequence(onComplete: (Boolean) -> Unit) {
        val mapsIntent = packageManager.getLaunchIntentForPackage("com.google.android.apps.maps")
        if (mapsIntent == null) {
            onComplete(false)
            return
        }

        // Step 1: Bring Google Maps to foreground
        mapsIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(mapsIntent)
        } catch (_: Exception) {
            onComplete(false)
            return
        }

        // Step 2: Enter Native Split-Screen with Google Maps docked on the left
        handler.postDelayed({
            val toggled = performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
            if (!toggled) {
                onComplete(false)
                return@postDelayed
            }

            // Step 3: Launch CarDash Pro into the adjacent right pane
            handler.postDelayed({
                val dashIntent = Intent(this, MainActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    )
                }
                try {
                    startActivity(dashIntent)
                    onComplete(true)
                } catch (_: Exception) {
                    onComplete(false)
                }
            }, 550L)
        }, 700L)
    }
}
