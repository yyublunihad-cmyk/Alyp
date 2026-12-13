package io.alyp.mobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
import java.nio.ByteBuffer

class ScreenCaptureService : Service() {
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var displayManager: DisplayManager? = null
    private var displayListener: DisplayManager.DisplayListener? = null
    private var captureWidth = 0
    private var captureHeight = 0
    private var captureDensity = 0

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (projection != null) return START_NOT_STICKY
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val data = intent?.let { getResultData(it) }
        if (resultCode != RESULT_OK || data == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        startCaptureForeground()
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = manager.getMediaProjection(resultCode, data).also { mediaProjection ->
            mediaProjection.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    stopSelf()
                }
            }, null)
            beginCapture(mediaProjection)
        }
        return START_NOT_STICKY
    }

    private fun beginCapture(mediaProjection: MediaProjection) {
        displayManager = getSystemService(DisplayManager::class.java)
        displayListener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit

            override fun onDisplayChanged(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY) resizeCapture()
            }
        }.also { displayManager?.registerDisplayListener(it, Handler(Looper.getMainLooper())) }
        resizeCapture(mediaProjection)
    }

    private fun resizeCapture(mediaProjection: MediaProjection? = projection) {
        val activeProjection = mediaProjection ?: return
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay
            .getRealMetrics(metrics)
        if (display != null && metrics.widthPixels == captureWidth &&
            metrics.heightPixels == captureHeight && metrics.densityDpi == captureDensity
        ) return

        val imageReader = ImageReader.newInstance(
            metrics.widthPixels,
            metrics.heightPixels,
            PixelFormat.RGBA_8888,
            2
        )
        imageReader.setOnImageAvailableListener({ source ->
            source.acquireLatestImage()?.use(::saveFrame)
        }, Handler(Looper.getMainLooper()))
        val oldReader = reader
        reader = imageReader
        if (display == null) {
            display = activeProjection.createVirtualDisplay(
                "Alyp screen capture",
                metrics.widthPixels,
                metrics.heightPixels,
                metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader.surface,
                null,
                null
            )
        } else {
            display?.resize(metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
            display?.surface = imageReader.surface
        }
        captureWidth = metrics.widthPixels
        captureHeight = metrics.heightPixels
        captureDensity = metrics.densityDpi
        oldReader?.close()
    }

    private fun saveFrame(image: Image) {
        val plane = image.planes.firstOrNull() ?: return
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val paddedWidth = rowStride / pixelStride
        val buffer: ByteBuffer = plane.buffer
        val padded = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
        padded.copyPixelsFromBuffer(buffer)
        val cropped = Bitmap.createBitmap(padded, 0, 0, image.width, image.height)
        padded.recycle()
        synchronized(frameLock) {
            latestFrame?.recycle()
            latestFrame = cropped
        }
    }

    private fun startCaptureForeground() {
        val channelId = "alyp_capture"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "Alyp screen capture",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, channelId)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }.setContentTitle("Alyp ekranı oxuyur")
            .setContentText("Ekran paylaşımını dayandırmaq üçün Alyp-i açın.")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    @Suppress("DEPRECATION")
    private fun getResultData(intent: Intent): Intent? =
        if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
        }

    override fun onDestroy() {
        displayListener?.let { displayManager?.unregisterDisplayListener(it) }
        display?.release()
        reader?.close()
        projection?.stop()
        synchronized(frameLock) {
            latestFrame?.recycle()
            latestFrame = null
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val EXTRA_RESULT_CODE = "io.alyp.mobile.RESULT_CODE"
        const val EXTRA_RESULT_DATA = "io.alyp.mobile.RESULT_DATA"
        private const val NOTIFICATION_ID = 101
        private const val RESULT_OK = -1
        private val frameLock = Any()
        private var latestFrame: Bitmap? = null

        fun copyLatestFrame(): Bitmap? = synchronized(frameLock) {
            latestFrame?.copy(Bitmap.Config.ARGB_8888, false)
        }
    }
}
