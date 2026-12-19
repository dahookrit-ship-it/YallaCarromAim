
package com.carromassist

import android.app.*
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.view.*
import android.view.WindowManager.LayoutParams
import android.widget.Toast
import androidx.core.app.NotificationCompat
import kotlin.math.*

class OverlayService : Service() {

    companion object {
        var isRunning = false
        const val ACTION_START = "com.carromassist.START"
        const val ACTION_STOP = "com.carromassist.STOP"
        const val EXTRA_RESULT_CODE = "resultCode"
        const val EXTRA_DATA = "data"
        const val EXTRA_RESULT_DATA = EXTRA_DATA
        private const val CHANNEL_ID = "carrom_overlay"
        private const val NOTIFICATION_ID = 101
    }

    private lateinit var windowManager: WindowManager
    private var overlayView: OverlayView? = null
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var handlerThread: HandlerThread? = null
    private var handler: Handler? = null

    private var screenWidth = 0
    private var screenHeight = 0
    private var screenDensity = 0

    private var processing = false
    private val lock = Any()

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int
    ): Int {

        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (isRunning) return START_STICKY

        val request = intent ?: run {
            stopSelf()
            return START_NOT_STICKY
        }

        val resultCode = request.getIntExtra(
            EXTRA_RESULT_CODE,
            Activity.RESULT_CANCELED
        )

        val data: Intent? =
            if (Build.VERSION.SDK_INT >= 33) {
                request.getParcelableExtra(EXTRA_DATA, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                request.getParcelableExtra(EXTRA_DATA)
            }

        if (data == null || resultCode != Activity.RESULT_OK) {
            stopSelf()
            return START_NOT_STICKY
        }

        startForeground(NOTIFICATION_ID, buildNotification())
        startCapture(resultCode, data)

        return START_STICKY
    }

    private fun startCapture(resultCode: Int, data: Intent) {
        try {
            val metrics = resources.displayMetrics

            screenWidth = metrics.widthPixels
            screenHeight = metrics.heightPixels
            screenDensity = metrics.densityDpi

            handlerThread = HandlerThread("CarromCapture").also {
                it.start()
            }

            handler = Handler(handlerThread!!.looper)

            val manager =
                getSystemService(MEDIA_PROJECTION_SERVICE)
                        as MediaProjectionManager

            projection = manager.getMediaProjection(resultCode, data)

            imageReader = ImageReader.newInstance(
                screenWidth,
                screenHeight,
                PixelFormat.RGBA_8888,
                2
            )

            virtualDisplay = projection?.createVirtualDisplay(
                "CarromCapture",
                screenWidth,
                screenHeight,
                screenDensity,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader?.surface,
                null,
                handler
            )

            showOverlay()

            imageReader?.setOnImageAvailableListener(
                { reader -> processLatestFrame(reader) },
                handler
            )

            isRunning = true

        } catch (e: Exception) {
            Toast.makeText(
                this,
                "Capture error: ${e.message}",
                Toast.LENGTH_LONG
            ).show()
            stopSelf()
        }
    }

    private fun showOverlay() {
        overlayView = OverlayView(this)

        val params = LayoutParams(
            LayoutParams.MATCH_PARENT,
            LayoutParams.MATCH_PARENT,
            if (Build.VERSION.SDK_INT >= 26)
                LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                LayoutParams.TYPE_PHONE,
            LayoutParams.FLAG_NOT_FOCUSABLE or
                    LayoutParams.FLAG_NOT_TOUCHABLE or
                    LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )

        windowManager.addView(overlayView, params)
    }

    private fun processLatestFrame(reader: ImageReader) {
        synchronized(lock) {
            if (processing) return
            processing = true
        }

        var image: Image? = null

        try {
            image = reader.acquireLatestImage()

            if (image == null) {
                synchronized(lock) {
                    processing = false
                }
                return
            }

            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * screenWidth

            val paddedBitmap = Bitmap.createBitmap(
                screenWidth + rowPadding / pixelStride,
                screenHeight,
                Bitmap.Config.ARGB_8888
            )

            paddedBitmap.copyPixelsFromBuffer(buffer)

            val bitmap = Bitmap.createBitmap(
                paddedBitmap,
                0,
                0,
                screenWidth,
                screenHeight
            )

            paddedBitmap.recycle()
            image.close()
            image = null

            val result = VisionEngine.detect(bitmap)

            handler?.post {
                try {
                    overlayView?.updateDetection(result)
                } finally {
                    bitmap.recycle()
                    synchronized(lock) {
                        processing = false
                    }
                }
            } ?: run {
                bitmap.recycle()
                synchronized(lock) {
                    processing = false
                }
            }

        } catch (e: Exception) {
            image?.close()
            synchronized(lock) {
                processing = false
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Carrom Aim",
                NotificationManager.IMPORTANCE_LOW
            )

            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val stopIntent = Intent(this, OverlayService::class.java).apply {
            action = ACTION_STOP
        }

        val pendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= 23)
                        PendingIntent.FLAG_IMMUTABLE
                    else 0
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Yalla Carrom Aim")
            .setContentText("Automatic aiming is active")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .addAction(
                android.R.drawable.ic_media_pause,
                "Stop",
                pendingIntent
            )
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        isRunning = false

        try {
            imageReader?.setOnImageAvailableListener(null, null)
            virtualDisplay?.release()
            imageReader?.close()
            projection?.stop()

            overlayView?.let {
                windowManager.removeView(it)
            }

            handlerThread?.quitSafely()

        } catch (_: Exception) {
        }

        overlayView = null
        virtualDisplay = null
        imageReader = null
        projection = null
        handler = null
        handlerThread = null

        super.onDestroy()
    }

    override fun onBind(intent: Intent?) = null

    private inner class OverlayView(context: Context) : View(context) {

        private var detection: VisionEngine.DetectionResult? = null

        private val aimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.GREEN
            strokeWidth = 6f
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            setShadowLayer(10f, 0f, 0f, Color.GREEN)
        }

        private val deflectPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.GREEN
            strokeWidth = 4f
            style = Paint.Style.STROKE
            pathEffect = DashPathEffect(floatArrayOf(12f, 8f), 0f)
        }

        private val ghostPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.GREEN
            strokeWidth = 4f
            style = Paint.Style.STROKE
        }

        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.GREEN
            textSize = 30f
            typeface = Typeface.DEFAULT_BOLD
        }

        fun updateDetection(result: VisionEngine.DetectionResult) {
            detection = result
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)

            val data = detection ?: return

            val striker = data.striker ?: run {
                canvas.drawText(
                    "STRIKER NOT DETECTED",
                    30f,
                    60f,
                    textPaint
                )
                return
            }

            val board = data.boardRect

            if (board == null || data.coins.isEmpty() ||
                data.pockets.isEmpty()
            ) {
                canvas.drawText(
                    "SCANNING BOARD...",
                    30f,
                    60f,
                    textPaint
                )
                return
            }

            PhysicsEngine.boardLeft = board.left
            PhysicsEngine.boardTop = board.top
            PhysicsEngine.boardRight = board.right
            PhysicsEngine.boardBottom = board.bottom
            PhysicsEngine.pockets = data.pockets

            val best = findBestAim(
                striker,
                data.coins,
                data.pockets
            )

            if (best == null) {
                canvas.drawText(
                    "NO CLEAR SHOT",
                    30f,
                    60f,
                    textPaint
                )
                return
            }

            val aimPoint = best.first
            val result = best.second

            canvas.drawLine(
                striker.cx,
                striker.cy,
                aimPoint.x,
                aimPoint.y,
                aimPaint
            )

            canvas.drawCircle(
                aimPoint.x,
                aimPoint.y,
                striker.r,
                ghostPaint
            )

            result.segments.forEach { segment ->
                canvas.drawLine(
                    segment.first.x,
                    segment.first.y,
                    segment.second.x,
                    segment.second.y,
                    aimPaint
                )
            }

            result.coinDeflectSegments.forEach { segment ->
                canvas.drawLine(
                    segment.first.x,
                    segment.first.y,
                    segment.second.x,
                    segment.second.y,
                    deflectPaint
                )
            }

            canvas.drawText(
                "AUTO AIM",
                30f,
                60f,
                textPaint
            )
        }

        private fun findBestAim(
            striker: Circle,
            coins: List<Circle>,
            pockets: List<PointF>
        ): Pair<PointF, TrajectoryResult>? {

            var best: Pair<PointF, TrajectoryResult>? = null
            var bestScore = Float.NEGATIVE_INFINITY

            for (coin in coins) {
                for (pocket in pockets) {

                    val dx = pocket.x - coin.cx
                    val dy = pocket.y - coin.cy
                    val distance = hypot(dx, dy)

                    if (distance < 1f) continue

                    val ux = dx / distance
                    val uy = dy / distance

                    val ghostX =
                        coin.cx - ux * (striker.r + coin.r)

                    val ghostY =
                        coin.cy - uy * (striker.r + coin.r)

                    val aimPoint = PointF(ghostX, ghostY)

                    val aimDx = ghostX - striker.cx
                    val aimDy = ghostY - striker.cy
                    val aimDistance = hypot(aimDx, aimDy)

                    if (aimDistance < 1f) continue

                    val direction = PhysicsEngine.normalize(
                        aimDx,
                        aimDy
                    )

                    val simulation = PhysicsEngine.trace(
                        striker.cx,
                        striker.cy,
                        direction.first,
                        direction.second,
                        coins,
                        striker.r
                    )

                    val hit = simulation.hitCoin ?: continue

                    val error = hypot(
                        hit.cx - coin.cx,
                        hit.cy - coin.cy
                    )

                    if (error > coin.r + 5f) continue

                    val score = -error - aimDistance * 0.05f

                    if (score > bestScore) {
                        bestScore = score
                        best = Pair(aimPoint, simulation)
                    }
                }
            }

            return best
        }
    }
}
