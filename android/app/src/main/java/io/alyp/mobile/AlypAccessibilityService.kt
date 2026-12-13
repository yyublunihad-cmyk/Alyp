package io.alyp.mobile

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.accessibility.AccessibilityEvent
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class AlypAccessibilityService : AccessibilityService() {
    private val mainHandler = Handler(Looper.getMainLooper())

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

    fun cycle(
        width: Int,
        height: Int,
        directionX: Float?,
        directionY: Float?,
        aimX: Float?,
        aimY: Float?,
        attack: Boolean
    ): Boolean {
        if (width <= 0 || height <= 0) return false
        val gestures = mutableListOf<Gesture>()
        if (directionX != null && directionY != null) {
            val x = width * MOVE_X
            val y = height * MOVE_Y
            gestures += Gesture(
                x,
                y,
                x + directionX * MOVE_RADIUS * height,
                y + directionY * MOVE_RADIUS * height,
                CYCLE_DURATION_MS
            )
        }
        if (attack && aimX != null && aimY != null) {
            val x = width * ATTACK_X
            val y = height * ATTACK_Y
            gestures += Gesture(
                x,
                y,
                x + aimX * AIM_RADIUS * height,
                y + aimY * AIM_RADIUS * height,
                TAP_DURATION_MS
            )
        }
        if (gestures.isEmpty()) return true
        return dispatch(gestures)
    }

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
        val description = builder.build()
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return dispatchGesture(description, null, null)
        }
        val accepted = AtomicBoolean(false)
        val completed = CountDownLatch(1)
        if (!mainHandler.post {
                accepted.set(dispatchGesture(description, null, null))
                completed.countDown()
            }
        ) return false
        return try {
            completed.await(DISPATCH_TIMEOUT_MS, TimeUnit.MILLISECONDS) && accepted.get()
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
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

        private const val MOVE_X = 0.094f
        private const val MOVE_Y = 0.833f
        private const val ATTACK_X = 0.897f
        private const val ATTACK_Y = 0.734f
        private const val MOVE_RADIUS = 0.075f
        private const val AIM_RADIUS = 0.09f
        private const val TAP_DURATION_MS = 60L
        private const val CYCLE_DURATION_MS = 180L
        private const val DISPATCH_TIMEOUT_MS = 1000L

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

        fun isConnected(): Boolean = instance != null

        fun tap(x: Float, y: Float): Boolean = instance?.tap(x, y) ?: false

        fun swipe(
            x1: Float,
            y1: Float,
            x2: Float,
            y2: Float,
            durationMs: Long = 300
        ): Boolean = instance?.swipe(x1, y1, x2, y2, durationMs) ?: false

        fun cycle(
            width: Int,
            height: Int,
            directionX: Float?,
            directionY: Float?,
            aimX: Float?,
            aimY: Float?,
            attack: Boolean
        ): Boolean = instance?.cycle(width, height, directionX, directionY, aimX, aimY, attack)
            ?: false
    }
}
