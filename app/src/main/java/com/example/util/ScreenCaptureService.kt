package com.example.util

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.aistudio.alphaai.phrone.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileOutputStream

private const val TAG = "ScreenCaptureService"
private const val CHANNEL_ID = "alpha_screen_capture_channel"
private const val NOTIFICATION_ID = 4207

sealed interface ScreenCaptureEvent {
    data object Idle : ScreenCaptureEvent
    data object Capturing : ScreenCaptureEvent
    data class Captured(val uri: Uri) : ScreenCaptureEvent
    data class Error(val message: String) : ScreenCaptureEvent
}

object ScreenCaptureCoordinator {
    private val _event = MutableStateFlow<ScreenCaptureEvent>(ScreenCaptureEvent.Idle)
    val event: StateFlow<ScreenCaptureEvent> = _event.asStateFlow()

    fun emitCapturing() {
        _event.value = ScreenCaptureEvent.Capturing
    }

    fun emitCaptured(uri: Uri) {
        _event.value = ScreenCaptureEvent.Captured(uri)
    }

    fun emitError(message: String) {
        _event.value = ScreenCaptureEvent.Error(message)
    }

    fun clear() {
        _event.value = ScreenCaptureEvent.Idle
    }
}

class ScreenCaptureService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureHandled = false
    @Volatile
    private var isCleanedUp = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            cleanupAndStop()
            return START_NOT_STICKY
        }

        ensureNotificationChannel()
        val notification = buildForegroundNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Unable to start MediaProjection foreground service", e)
            ScreenCaptureCoordinator.emitError("Screen capture permission or foreground service denied: ${e.localizedMessage}")
            stopSelf()
            return START_NOT_STICKY
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (resultCode != Activity.RESULT_OK || resultData == null) {
            ScreenCaptureCoordinator.emitError("Screen capture authorization was cancelled.")
            cleanupAndStop()
            return START_NOT_STICKY
        }

        captureSingleFrame(resultCode, resultData)
        return START_NOT_STICKY
    }

    private fun captureSingleFrame(resultCode: Int, resultData: Intent) {
        ScreenCaptureCoordinator.emitCapturing()
        captureHandled = false

        try {
            val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = projectionManager.getMediaProjection(resultCode, resultData)
            if (projection == null) {
                ScreenCaptureCoordinator.emitError("System returned a null MediaProjection handle.")
                cleanupAndStop()
                return
            }
            mediaProjection = projection

            val windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val metrics = resources.displayMetrics
            val (rawWidth, rawHeight) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bounds = windowManager.currentWindowMetrics.bounds
                bounds.width() to bounds.height()
            } else {
                metrics.widthPixels to metrics.heightPixels
            }
            val width = rawWidth.coerceIn(320, 1440)
            val height = rawHeight.coerceIn(320, 2560)
            val densityDpi = metrics.densityDpi.coerceAtLeast(160)

            val mainHandler = Handler(Looper.getMainLooper())
            projection.registerCallback(
                object : MediaProjection.Callback() {
                    override fun onStop() {
                        if (!captureHandled) {
                            ScreenCaptureCoordinator.emitError("Screen capture stopped before frame was captured.")
                        }
                        cleanupAndStop()
                    }
                },
                mainHandler
            )

            val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            imageReader = reader

            reader.setOnImageAvailableListener({ r ->
                if (captureHandled) return@setOnImageAvailableListener
                val image = try {
                    r.acquireLatestImage()
                } catch (_: Exception) {
                    null
                } ?: return@setOnImageAvailableListener

                captureHandled = true
                try {
                    val plane = image.planes[0]
                    val buffer = plane.buffer
                    val pixelStride = plane.pixelStride
                    val rowStride = plane.rowStride
                    val rowPadding = rowStride - pixelStride * width
                    val fullBitmap = Bitmap.createBitmap(
                        width + rowPadding / pixelStride,
                        height,
                        Bitmap.Config.ARGB_8888
                    )
                    fullBitmap.copyPixelsFromBuffer(buffer)
                    val cropped = Bitmap.createBitmap(fullBitmap, 0, 0, width, height)
                    if (cropped !== fullBitmap) {
                        fullBitmap.recycle()
                    }

                    val outFile = File(cacheDir, "alpha_screen_${System.currentTimeMillis()}.png")
                    FileOutputStream(outFile).use { fos ->
                        cropped.compress(Bitmap.CompressFormat.PNG, 95, fos)
                    }
                    cropped.recycle()
                    ScreenCaptureCoordinator.emitCaptured(Uri.fromFile(outFile))
                } catch (e: Exception) {
                    Log.e(TAG, "Failed saving screen frame", e)
                    ScreenCaptureCoordinator.emitError("Failed saving screen capture: ${e.localizedMessage}")
                } finally {
                    image.close()
                    cleanupAndStop()
                }
            }, mainHandler)

            virtualDisplay = projection.createVirtualDisplay(
                "AlphaScreenCapture",
                width,
                height,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                mainHandler
            )

            // Safety timeout if OS fails to deliver a frame
            mainHandler.postDelayed({
                if (!captureHandled) {
                    captureHandled = true
                    ScreenCaptureCoordinator.emitError("Screen capture timed out waiting for frame.")
                    cleanupAndStop()
                }
            }, 6000L)
        } catch (e: Exception) {
            Log.e(TAG, "MediaProjection setup failed", e)
            ScreenCaptureCoordinator.emitError(e.localizedMessage ?: "Failed to start screen capture.")
            cleanupAndStop()
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Alpha AI Screen Capture",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Active while capturing a single screen frame for Alpha AI analysis."
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildForegroundNotification(): Notification {
        val stopIntent = Intent(this, ScreenCaptureService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            101,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Alpha AI Screen Capture")
            .setContentText("Capturing a single frame for visual analysis…")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
            .addAction(0, "Stop", stopPendingIntent)
            .build()
    }

    private fun cleanupAndStop() {
        if (isCleanedUp) return
        isCleanedUp = true
        try {
            virtualDisplay?.release()
        } catch (_: Exception) {
        }
        virtualDisplay = null

        try {
            imageReader?.close()
        } catch (_: Exception) {
        }
        imageReader = null

        try {
            mediaProjection?.stop()
        } catch (_: Exception) {
        }
        mediaProjection = null

        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (!isCleanedUp) {
            cleanupAndStop()
        }
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.example.util.ScreenCaptureService.START"
        const val ACTION_STOP = "com.example.util.ScreenCaptureService.STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        fun createStartIntent(context: Context, resultCode: Int, data: Intent): Intent {
            return Intent(context, ScreenCaptureService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }
        }
    }
}
