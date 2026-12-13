package io.alyp.mobile

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.graphics.Path
import android.provider.Settings
import android.text.TextUtils
import android.view.accessibility.AccessibilityEvent

class AlypAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() {
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun tap(x: Float, y: Float, durationMs: Long = 60): Boolean =
        dispatch(listOf(Gesture(x, y, x, y, durationMs)))

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean =
        dispatch(listOf(Gesture(x1, y1, x2, y2, durationMs)))

    private fun dispatch(gestures: List<Gesture>): Boolean {
        if (gestures.isEmpty() || gestures.any { it.durationMs <= 0 }) return false
        val builder = GestureDescription.Builder()
        gestures.forEach { gesture ->
            val path = Path().apply {
                moveTo(gesture.startX, gesture.startY)
                lineTo(gesture.endX, gesture.endY)
            }
            builder.addStroke(
                GestureDescription.StrokeDescription(path, 0, gesture.durationMs)
            )
        }
        return dispatchGesture(builder.build(), null, null)
    }

    private data class Gesture(
        val startX: Float,
        val startY: Float,
        val endX: Float,
        val endY: Float,
        val durationMs: Long
    )

    companion object {
        @Volatile
        private var instance: AlypAccessibilityService? = null

        fun isEnabled(context: Context): Boolean {
            val expected = ComponentName(context, AlypAccessibilityService::class.java)
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            val splitter = TextUtils.SimpleStringSplitter(':')
            splitter.setString(enabled)
            return splitter.any { ComponentName.unflattenFromString(it) == expected }
        }

        fun tap(x: Float, y: Float): Boolean = instance?.tap(x, y) ?: false

        fun swipe(
            x1: Float,
            y1: Float,
            x2: Float,
            y2: Float,
            durationMs: Long = 300
        ): Boolean = instance?.swipe(x1, y1, x2, y2, durationMs) ?: false
    }
}
