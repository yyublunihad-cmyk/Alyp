package io.alyp.mobile

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var accessibilityStatus: TextView
    private lateinit var preview: ImageView
    private val handler = Handler(Looper.getMainLooper())
    private val inferenceExecutor = Executors.newSingleThreadExecutor()
    private val analysisRunning = AtomicBoolean(false)
    private var visionEngine: VisionEngine? = null
    private val projectionRequest = 41
    private val notificationRequest = 42

    private val refreshPreview = object : Runnable {
        override fun run() {
            val frame = ScreenCaptureService.copyLatestFrame()
            if (frame != null) {
                preview.setImageBitmap(frame)
                frameStatus.text = "Ekran: ${frame.width} × ${frame.height}"
            }
            handler.postDelayed(this, 500)
        }
    }
    private lateinit var frameStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildScreen()
        handler.post(refreshPreview)
    }

    override fun onDestroy() {
        handler.removeCallbacks(refreshPreview)
        inferenceExecutor.execute {
            visionEngine?.close()
            visionEngine = null
        }
        inferenceExecutor.shutdown()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        if (::accessibilityStatus.isInitialized) {
            accessibilityStatus.text = "Accessibility: ${
                if (AlypAccessibilityService.isEnabled(this)) "aktivdir" else "aktiv deyil"
            }"
        }
    }

    @Deprecated("Deprecated in Android API; retained for broad device compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == projectionRequest && resultCode == RESULT_OK && data != null) {
            val service = Intent(this, ScreenCaptureService::class.java).apply {
                putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, resultCode)
                putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(service)
            else startService(service)
            status.text = "Ekran paylaşımı aktivdir. Oyunu açıb ekranda saxlayın."
        } else if (requestCode == projectionRequest) {
            status.text = "Ekran paylaşımı icazəsi verilmədi."
        }
    }

    private fun buildScreen() {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(24, 28, 24, 24)
        }
        val title = TextView(this).apply {
            text = "Alyp for Android"
            textSize = 25f
        }
        status = TextView(this).apply {
            text = "Hazırdır. Ekran paylaşımını başladın və modeli yoxlayın."
            textSize = 16f
            setPadding(0, 14, 0, 14)
        }
        accessibilityStatus = TextView(this).apply {
            text = "Accessibility: ${
                if (AlypAccessibilityService.isEnabled(this@MainActivity)) "aktivdir" else "aktiv deyil"
            }"
            textSize = 14f
        }
        frameStatus = TextView(this).apply {
            text = "Ekran hələ paylaşılmayıb."
            textSize = 14f
        }
        preview = ImageView(this).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "Captured screen preview"
        }

        content.addView(title)
        content.addView(status)
        content.addView(accessibilityStatus)
        content.addView(frameStatus)
        content.addView(button("Accessibility icazələrini aç") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        content.addView(button("Ekran paylaşımını başlat") {
            requestNotificationPermissionThenCapture()
        })
        content.addView(button("AI modelində analiz et") {
            analyzeLatestFrame()
        })
        content.addView(button("Botu başladın") {
            startBot()
        })
        content.addView(button("Botu dayandırın") {
            stopBot()
        })
        content.addView(button("Ekran paylaşımını dayandır") {
            stopService(Intent(this, ScreenCaptureService::class.java))
            status.text = "Ekran paylaşımı dayandırıldı."
        })
        content.addView(
            preview,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )
        setContentView(content)
    }

    private fun startBot() {
        if (!AlypAccessibilityService.isEnabled(this) || !AlypAccessibilityService.isConnected()) {
            status.text = "Əvvəl Accessibility xidmətini aktivləşdirin."
            return
        }
        val frame = ScreenCaptureService.copyLatestFrame()
        if (frame == null) {
            status.text = "Əvvəl ekran paylaşımını başladın."
            return
        }
        frame.recycle()
        startService(
            Intent(this, ScreenCaptureService::class.java)
                .setAction(ScreenCaptureService.ACTION_START_BOT)
        )
        status.text = "Bot başladı. Oyunu açın; dayandırmaq üçün Alyp-i və ya bildirişi istifadə edin."
    }

    private fun stopBot() {
        startService(
            Intent(this, ScreenCaptureService::class.java)
                .setAction(ScreenCaptureService.ACTION_STOP_BOT)
        )
        status.text = "Bot dayandırma əmri göndərildi."
    }

    private fun analyzeLatestFrame() {
        if (!analysisRunning.compareAndSet(false, true)) return
        status.text = "ONNX modelləri yüklənir və kadr analiz edilir..."
        inferenceExecutor.execute {
            var frame: android.graphics.Bitmap? = null
            try {
                frame = ScreenCaptureService.copyLatestFrame()
                    ?: throw IllegalStateException("Əvvəl ekran paylaşımını başladın.")
                val engine = visionEngine ?: VisionEngine(applicationContext).also {
                    visionEngine = it
                }
                val analysis = engine.analyze(frame)
                val detections = analysis.detections
                val suggestion = NavigationEngine.suggest(
                    analysis,
                    frame.width.toFloat() / frame.height
                )
                val summary = detections.take(8)
                    .joinToString { "${it.label} ${(it.score * 100).toInt()}%" }
                val direction = suggestion.directionX?.let {
                    "move (${String.format("%.2f", it)}, ${String.format("%.2f", suggestion.directionY)})"
                } ?: "no movement"
                handler.post {
                    if (!isDestroyed) {
                        status.text = if (detections.isEmpty()) {
                            "AI: obyekt tapılmadı; ${suggestion.message}; $direction."
                        } else {
                            "AI: $summary. ${suggestion.message}; $direction."
                        }
                    }
                }
            } catch (error: Exception) {
                handler.post {
                    if (!isDestroyed) status.text = "AI xətası: ${error.message ?: error.javaClass.simpleName}"
                }
            } finally {
                frame?.recycle()
                analysisRunning.set(false)
            }
        }
    }

    private fun button(label: String, action: () -> Unit) =
        Button(this).apply {
            text = label
            setOnClickListener { action() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

    private fun requestNotificationPermissionThenCapture() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), notificationRequest)
            return
        }
        requestScreenCapture()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == notificationRequest) requestScreenCapture()
    }

    private fun requestScreenCapture() {
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        @Suppress("DEPRECATION")
        startActivityForResult(manager.createScreenCaptureIntent(), projectionRequest)
    }
}
