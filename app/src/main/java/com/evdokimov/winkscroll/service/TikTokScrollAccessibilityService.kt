package com.evdokimov.winkscroll.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import com.evdokimov.winkscroll.data.TrackerBus
import com.evdokimov.winkscroll.vision.ScrollCommand

/**
 * Performs realistic swipe and double-tap gestures across any foreground video app (e.g. TikTok).
 */
class TikTokScrollAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        TrackerBus.updateSnapshot { it.copy(accessibilityReady = true) }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // No screen reading needed; gestures are dispatched strictly on eye-wink commands.
    }

    override fun onInterrupt() {
        // Required override.
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        TrackerBus.updateSnapshot { it.copy(accessibilityReady = false) }
        super.onDestroy()
    }

    fun performScroll(command: ScrollCommand): Boolean {
        if (command == ScrollCommand.DISABLED) return false
        val (w, h) = screenSizePx()
        return when (command) {
            ScrollCommand.NEXT_VIDEO -> dispatchSwipe(
                startX = w * 0.52f,
                startY = h * 0.76f,
                endX = w * 0.49f,
                endY = h * 0.22f,
                durationMs = 240L,
            )
            ScrollCommand.PREV_VIDEO -> dispatchSwipe(
                startX = w * 0.48f,
                startY = h * 0.24f,
                endX = w * 0.51f,
                endY = h * 0.78f,
                durationMs = 240L,
            )
            ScrollCommand.LIKE_DOUBLE_TAP -> dispatchDoubleTap(w * 0.50f, h * 0.48f)
            ScrollCommand.DISABLED -> false
        }
    }

    private fun dispatchSwipe(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long,
    ): Boolean {
        val path = Path().apply {
            moveTo(startX, startY)
            // Slight natural thumb curve so TikTok treats gesture smoothly as human scroll
            quadTo(
                (startX + endX) * 0.5f + 14f,
                (startY + endY) * 0.5f,
                endX,
                endY,
            )
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, mainHandler)
    }

    private fun dispatchDoubleTap(x: Float, y: Float): Boolean {
        val tap1 = Path().apply { moveTo(x, y) }
        val stroke1 = GestureDescription.StrokeDescription(tap1, 0L, 45L)
        val firstOk = dispatchGesture(GestureDescription.Builder().addStroke(stroke1).build(), null, mainHandler)
        if (!firstOk) return false

        mainHandler.postDelayed({
            val tap2 = Path().apply { moveTo(x + 6f, y - 4f) }
            val stroke2 = GestureDescription.StrokeDescription(tap2, 0L, 45L)
            dispatchGesture(GestureDescription.Builder().addStroke(stroke2).build(), null, mainHandler)
        }, 115L)
        return true
    }

    @Suppress("DEPRECATION")
    private fun screenSizePx(): Pair<Float, Float> {
        val wm = getSystemService(WindowManager::class.java)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            bounds.width().toFloat() to bounds.height().toFloat()
        } else {
            val dm = DisplayMetrics()
            wm.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels.toFloat() to dm.heightPixels.toFloat()
        }
    }

    companion object {
        @Volatile
        var instance: TikTokScrollAccessibilityService? = null
            private set
    }
}
