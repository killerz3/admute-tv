package com.admute.tv.service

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
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.admute.tv.R
import com.admute.tv.core.AdMuteCoordinator
import com.admute.tv.core.DetectionSource
import com.admute.tv.core.MatchResult
import com.admute.tv.core.RegionFilter
import com.admute.tv.core.ScanConfig
import com.admute.tv.core.ScanPass
import com.admute.tv.ui.MainActivity
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Fallback detector: captures the screen via MediaProjection at reduced resolution and runs
 * on-device ML Kit OCR over it, looking for ad markers.
 *
 * Lines inside the scan zone are grouped per OCR text block and fed to a [ScanPass], so a
 * "Never Mute" phrase that OCR split over two lines of one block ("Ad" / "Astra") still applies,
 * and the Whole Screen scope can veto the entire frame.
 */
class ScreenOcrService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())

    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null

    /**
     * Guards [virtualDisplay], [imageReader] and [recognizer]: the worker thread holds it while it
     * acquires and copies a frame, and [stopCapture] (main thread) holds it while it releases them,
     * so a reader can never be closed mid-`acquireLatestImage()` / `copyPixelsFromBuffer()`.
     */
    private val captureLock = Any()

    private var projection: MediaProjection? = null
    @Volatile private var virtualDisplay: VirtualDisplay? = null
    @Volatile private var imageReader: ImageReader? = null
    @Volatile private var recognizer: TextRecognizer? = null

    private val inFlight = AtomicBoolean(false)
    @Volatile private var capturing = false

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            // User or system ended the projection (e.g. revoked from the status UI).
            mainHandler.post { stopSelf() }
        }
    }

    private val scanTick = object : Runnable {
        override fun run() {
            if (!capturing) return
            try {
                captureAndRecognize()
                AdMuteCoordinator.checkTimeout(this@ScreenOcrService)
            } catch (t: Throwable) {
                Log.w(TAG, "OCR tick failed", t)
            } finally {
                if (capturing) {
                    val interval = AdMuteCoordinator.getPrefs(this@ScreenOcrService)
                        .scanIntervalMs.coerceAtLeast(MIN_INTERVAL_MS)
                    workerHandler?.postDelayed(this, interval)
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        SkipMuteOverlay.install(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                val data = getResultData(intent)
                if (data == null) {
                    Log.w(TAG, "Missing projection result data")
                    // Started with startForegroundService(): startForeground() must still be called
                    // before stopping, or Android 8-14 throws ForegroundServiceDidNotStartInTime.
                    enterForeground()
                    stopSelf()
                    return START_NOT_STICKY
                }
                // Must be foreground (with mediaProjection type) BEFORE getMediaProjection() on 14+.
                if (!enterForeground()) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                startCapture(resultCode, data)
            }
            else -> {
                // Restarted without a one-shot projection token: nothing we can do.
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopCapture()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- foreground

    /**
     * Returns false if the system refused (e.g. ForegroundServiceStartNotAllowedException on 12+,
     * or a SecurityException on 14+ when the projection consent is missing) instead of crashing.
     */
    private fun enterForeground(): Boolean {
        return try {
            createChannel()
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), type)
            true
        } catch (t: RuntimeException) {
            Log.e(TAG, "Could not enter the foreground", t)
            false
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.app_name),
                NotificationManager.IMPORTANCE_LOW,
            )
            channel.setShowBadge(false)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val contentPi = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = Intent(this, ScreenOcrService::class.java).setAction(ACTION_STOP)
        val stopPi = PendingIntent.getService(
            this, 1, stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_volume_off)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("Screen text detection is running")
            .setContentIntent(contentPi)
            .addAction(R.drawable.ic_volume_off, "Stop", stopPi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    // ---------------------------------------------------------------- capture

    private fun startCapture(resultCode: Int, data: Intent) {
        stopCapture() // tolerate repeated START commands

        try {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val thread = HandlerThread("admute-ocr").also { it.start() }
            val handler = Handler(thread.looper)
            workerThread = thread
            workerHandler = handler

            val mp = mpm.getMediaProjection(resultCode, data)
                ?: throw IllegalStateException("MediaProjection unavailable")
            projection = mp
            // Android 14+: callback must be registered before createVirtualDisplay().
            mp.registerCallback(projectionCallback, handler)

            val screen = DisplayInfo.screenSize(this)
            val screenW = screen.width.coerceAtLeast(2)
            val screenH = screen.height.coerceAtLeast(2)
            val dpi = screen.densityDpi.coerceAtLeast(1)
            val scale = if (screenW > MAX_FRAME_WIDTH) MAX_FRAME_WIDTH.toFloat() / screenW else 1f
            val w = (screenW * scale).toInt().coerceAtLeast(2)
            val h = (screenH * scale).toInt().coerceAtLeast(2)

            synchronized(captureLock) {
                val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
                imageReader = reader

                virtualDisplay = mp.createVirtualDisplay(
                    "AdMuteCapture",
                    w, h, dpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.surface,
                    null,
                    handler,
                )

                recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                capturing = true
            }
            AdMuteCoordinator.setServiceActive(this, DetectionSource.OCR, true)
            handler.postDelayed(scanTick, MIN_INTERVAL_MS)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to start screen capture", t)
            stopSelf()
        }
    }

    private fun stopCapture() {
        capturing = false
        workerHandler?.removeCallbacksAndMessages(null)

        // Waits (at most one frame copy) for an in-progress capture on the worker thread to finish.
        synchronized(captureLock) {
            try { virtualDisplay?.release() } catch (t: Throwable) { Log.w(TAG, "vd release", t) }
            virtualDisplay = null

            try { imageReader?.setOnImageAvailableListener(null, null) } catch (_: Throwable) {}
            try { imageReader?.close() } catch (t: Throwable) { Log.w(TAG, "reader close", t) }
            imageReader = null

            // Pending ML Kit tasks just fail; their completion listener recycles the bitmap.
            try { recognizer?.close() } catch (t: Throwable) { Log.w(TAG, "recognizer close", t) }
            recognizer = null
        }

        projection?.let {
            try { it.unregisterCallback(projectionCallback) } catch (_: Throwable) {}
            try { it.stop() } catch (t: Throwable) { Log.w(TAG, "projection stop", t) }
        }
        projection = null

        workerThread?.quitSafely()
        workerThread = null
        workerHandler = null

        inFlight.set(false)
        AdMuteCoordinator.setServiceActive(this, DetectionSource.OCR, false)
    }

    /** Runs on the worker thread. Skips if the previous OCR pass is still running. */
    private fun captureAndRecognize() {
        val prefs = AdMuteCoordinator.getPrefs(this)
        // While AdMute's own screens are showing, OCR would read our settings / pill / toasts:
        // never let those count as an ad.
        val ignoreFrame = !prefs.masterEnabled || AdMuteCoordinator.isAppUiInForeground
        if (ignoreFrame) {
            synchronized(captureLock) {
                if (!capturing) return
                try { imageReader?.acquireLatestImage()?.close() } catch (_: IllegalStateException) {} // keep the reader drained
            }
            AdMuteCoordinator.reportScan(this, DetectionSource.OCR, MatchResult.NO_MATCH)
            return
        }
        if (!inFlight.compareAndSet(false, true)) return

        var bitmap: Bitmap? = null
        try {
            // Acquire + copy under the lock so stopCapture() cannot close the reader mid-frame.
            val frame: Pair<Bitmap, TextRecognizer>? = synchronized(captureLock) {
                val reader = imageReader
                val r = recognizer
                val image = if (capturing && reader != null && r != null) reader.acquireLatestImage() else null
                if (image == null || r == null) {
                    null
                } else {
                    try {
                        imageToBitmap(image) to r
                    } finally {
                        image.close()
                    }
                }
            }
            if (frame == null) {
                inFlight.set(false)
                return
            }
            val (bmp, rec) = frame
            bitmap = bmp

            val input = InputImage.fromBitmap(bmp, 0)
            val width = bmp.width
            val height = bmp.height
            val scanConfig = AdMuteCoordinator.getScanConfig(this)

            rec.process(input)
                .addOnSuccessListener { visionText ->
                    try {
                        handleResult(visionText, width, height, scanConfig)
                    } catch (t: Throwable) {
                        Log.w(TAG, "OCR result handling failed", t)
                    }
                }
                .addOnFailureListener { Log.w(TAG, "OCR failed", it) }
                .addOnCompleteListener {
                    if (!bmp.isRecycled) bmp.recycle()
                    inFlight.set(false)
                }
            bitmap = null // ownership handed to the completion listener
        } catch (t: Throwable) {
            Log.w(TAG, "Capture failed", t)
            bitmap?.let { if (!it.isRecycled) it.recycle() }
            inFlight.set(false)
        }
    }

    private fun handleResult(visionText: Text, width: Int, height: Int, scanConfig: ScanConfig) {
        if (!capturing) return
        if (AdMuteCoordinator.isAppUiInForeground) {
            // AdMute's UI came up while this frame was being recognised.
            AdMuteCoordinator.reportScan(this, DetectionSource.OCR, MatchResult.NO_MATCH)
            return
        }
        val pass = AdMuteCoordinator.newScanPass(this)
        for (block in visionText.textBlocks) {
            val lines = block.lines.filter { line ->
                val rect = line.boundingBox
                val box = rect?.let { RegionFilter.Box(it.left, it.top, it.right, it.bottom) }
                scanConfig.accepts(box, width, height)
            }
            if (lines.isEmpty()) continue
            if (pass.offer(lines.joinToString("\n") { it.text })) break
        }
        AdMuteCoordinator.reportScan(this, DetectionSource.OCR, pass.result())
    }

    /** Copies an RGBA_8888 [Image] into a tightly-sized Bitmap, discarding row-stride padding. */
    private fun imageToBitmap(image: Image): Bitmap {
        val plane = image.planes[0]
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * image.width
        val paddedWidth = image.width + rowPadding / pixelStride

        val padded = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
        try {
            padded.copyPixelsFromBuffer(plane.buffer)
            if (paddedWidth == image.width) return padded
            val cropped = Bitmap.createBitmap(padded, 0, 0, image.width, image.height)
            padded.recycle()
            return cropped
        } catch (t: Throwable) {
            padded.recycle()
            throw t
        }
    }

    @Suppress("DEPRECATION")
    private fun getResultData(intent: Intent): Intent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
        }

    companion object {
        private const val TAG = "ScreenOcrService"
        private const val CHANNEL_ID = "admute_ocr_channel"
        private const val NOTIFICATION_ID = 4201
        private const val MAX_FRAME_WIDTH = 960
        private const val MIN_INTERVAL_MS = 250L

        const val ACTION_START = "com.admute.tv.action.START_OCR"
        const val ACTION_STOP = "com.admute.tv.action.STOP_OCR"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"

        fun start(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, ScreenOcrService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_RESULT_CODE, resultCode)
                .putExtra(EXTRA_RESULT_DATA, data)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ScreenOcrService::class.java))
        }
    }
}
