
package com.carromassist

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.graphics.*
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.view.*
import android.view.WindowManager.LayoutParams
import android.view.Gravity
import androidx.core.app.NotificationCompat
import kotlin.math.*

class OverlayService : Service() {

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val NOTIF_CHANNEL = "carrom_pro"
        var isRunning = false
    }

    private lateinit var wm: WindowManager
    private lateinit var overlayView: OverlayView
    private lateinit var projection: MediaProjection
    private lateinit var imageReader: ImageReader
    private lateinit var virtualDisplay: VirtualDisplay

    private val handler = Handler(Looper.getMainLooper())

    private var screenW = 0
    private var screenH = 0
    private var screenDensity = 0

    private var bufferBmp: Bitmap? = null
    private var procBmp: Bitmap? = null

    private var processing = false
    private var lastMatchTime = 0L

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int
    ): Int {

        if (intent?.action == "STOP") {
            stopSelf()
            return START_NOT_STICKY
        }

        if (isRunning) return START_NOT_STICKY

        isRunning = true

        startForeground(
            1,
            buildNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        )

        val metrics = resources.displayMetrics

        screenW = metrics.widthPixels
        screenH = metrics.heightPixels
        screenDensity = metrics.densityDpi

        val code = intent?.getIntExtra(
            EXTRA_RESULT_CODE,
            Activity.RESULT_CANCELED
        ) ?: Activity.RESULT_CANCELED

        val data = intent?.getParcelableExtra<Intent>(
            EXTRA_RESULT_DATA
        )

        if (data == null || code != Activity.RESULT_OK) {
            stopSelf()
            return START_NOT_STICKY
        }

        try {
            setupMediaProjection(code, data)
            setupOverlay()
            scheduleLoop()
        } catch (e: Exception) {
            android.util.Log.e("CarromService", "Start failed", e)
            stopSelf()
        }

        return START_NOT_STICKY
    }

    private fun setupMediaProjection(
        code: Int,
        data: Intent
    ) {

        val manager = getSystemService(
            MEDIA_PROJECTION_SERVICE
        ) as MediaProjectionManager

        projection = manager.getMediaProjection(code, data)

        imageReader = ImageReader.newInstance(
            screenW,
            screenH,
            PixelFormat.RGBA_8888,
            3
        )

        virtualDisplay = projection.createVirtualDisplay(
            "CarromPro",
            screenW,
            screenH,
            screenDensity,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader.surface,
            null,
            handler
        )
    }

    private fun setupOverlay() {

        wm = getSystemService(WINDOW_SERVICE) as WindowManager

        overlayView = OverlayView(this)

        val params = LayoutParams(
            MATCH_PARENT,
            MATCH_PARENT,
            TYPE_APPLICATION_OVERLAY,
            FLAG_NOT_FOCUSABLE or
                FLAG_NOT_TOUCHABLE or
                FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )

        params.gravity = Gravity.TOP or Gravity.START

        wm.addView(overlayView, params)
    }

    private fun scheduleLoop() {

        if (!isRunning) return

        handler.postDelayed({

            processFrame()

            scheduleLoop()

        }, 100L)
    }

    private fun processFrame() {

        if (processing) return

        val image = try {
            imageReader.acquireLatestImage()
        } catch (e: Exception) {
            null
        } ?: return

        processing = true

        try {

            val plane = image.planes[0]
            val buffer = plane.buffer

            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride

            val bitmapWidth = rowStride / pixelStride

            if (bufferBmp == null ||
                bufferBmp!!.width != bitmapWidth ||
                bufferBmp!!.height != screenH
            ) {

                bufferBmp = Bitmap.createBitmap(
                    bitmapWidth,
                    screenH,
                    Bitmap.Config.ARGB_8888
                )

                procBmp = Bitmap.createBitmap(
                    screenW,
                    screenH,
                    Bitmap.Config.ARGB_8888
                )
            }

            bufferBmp!!.copyPixelsFromBuffer(buffer)

            val source = bufferBmp!!
            val target = procBmp!!

            val canvas = Canvas(target)

            canvas.drawBitmap(
                source,
                0f,
                0f,
                null
            )

            Thread {

                try {

                    val result = VisionEngine.detect(target)

                    if (result.boardRect != null) {

                        PhysicsEngine.boardLeft =
                            result.boardRect.left

                        PhysicsEngine.boardTop =
                            result.boardRect.top

                        PhysicsEngine.boardRight =
                            result.boardRect.right

                        PhysicsEngine.boardBottom =
                            result.boardRect.bottom

                        PhysicsEngine.pockets =
                            result.pockets

                        lastMatchTime =
                            SystemClock.uptimeMillis()
                    }

                    val trajectory =
                        if (result.striker != null &&
                            result.boardRect != null
                        ) {
                            autoAim(
                                result.striker,
                                result.coins
                            )
                        } else {
                            null
                        }

                    handler.post {

                        if (isRunning) {
                            overlayView.update(
                                result,
                                trajectory
                            )
                        }

                        processing = false
                    }

                } catch (e: Exception) {

                    android.util.Log.e(
                        "CarromService",
                        "Frame processing failed",
                        e
                    )

                    handler.post {
                        processing = false
                    }
                }

            }.start()

        } catch (e: Exception) {

            processing = false

            android.util.Log.e(
                "CarromService",
                "Capture failed",
                e
            )

        } finally {

            image.close()
        }
    }

    private fun autoAim(
        striker: Circle,
        coins: List<Circle>
    ): TrajectoryResult? {

        if (coins.isEmpty()) return null

        if (PhysicsEngine.pockets.isEmpty()) return null

        var bestResult: TrajectoryResult? = null
        var bestScore = Float.MAX_VALUE

        for (coin in coins) {

            for (pocket in PhysicsEngine.pockets) {

                val px = pocket.x - coin.cx
                val py = pocket.y - coin.cy

                val length = sqrt(px * px + py * py)

                if (length < 1f) continue

                val ux = px / length
                val uy = py / length

                val ghostX =
                    coin.cx - ux * (coin.r + striker.r)

                val ghostY =
                    coin.cy - uy * (coin.r + striker.r)

                val dx = ghostX - striker.cx
                val dy = ghostY - striker.cy

                val distance = sqrt(dx * dx + dy * dy)

                if (distance < 1f) continue

                val (nx, ny) =
                    PhysicsEngine.normalize(dx, dy)

                val result = PhysicsEngine.trace(
                    striker.cx,
                    striker.cy,
                    nx,
                    ny,
                    coins,
                    striker.r
                )

                if (result.hitCoin != null) {

                    val score =
                        distance +
                        abs(distance - length) * 0.05f

                    if (score < bestScore) {

                        bestScore = score
                        bestResult = result
                    }
                }
            }
        }

        return bestResult
    }

    private fun buildNotification(): Notification {

        val channel = NotificationChannel(
            NOTIF_CHANNEL,
            "Carrom Assist",
            NotificationManager.IMPORTANCE_LOW
        )

        (getSystemService(NOTIFICATION_SERVICE)
            as NotificationManager)
            .createNotificationChannel(channel)

        val stopIntent = PendingIntent.getService(
            this,
            0,
            Intent(this, OverlayService::class.java)
                .setAction("STOP"),
            PendingIntent.FLAG_IMMUTABLE or
                PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(
            this,
            NOTIF_CHANNEL
        )
            .setContentTitle("Yalla Carrom Aim")
            .setContentText("Automatic aiming active")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "STOP",
                stopIntent
            )
            .build()
    }

    override fun onDestroy() {

        isRunning = false

        handler.removeCallbacksAndMessages(null)

        try {
            if (::virtualDisplay.isInitialized) {
                virtualDisplay.release()
            }

            if (::imageReader.isInitialized) {
                imageReader.close()
            }

            if (::projection.isInitialized) {
                projection.stop()
            }

            if (::overlayView.isInitialized &&
                overlayView.isAttachedToWindow
            ) {
                wm.removeView(overlayView)
            }

        } catch (e: Exception) {
            android.util.Log.e(
                "CarromService",
                "Cleanup failed",
                e
            )
        }

        bufferBmp?.recycle()
        procBmp?.recycle()

        super.onDestroy()
    }
}

class OverlayView(context: Context) : View(context) {

    private var detection: VisionEngine.DetectionResult? = null
    private var trajectory: TrajectoryResult? = null

    private val green = Color.parseColor("#00FFC8")
    private val red = Color.RED
    private val yellow = Color.YELLOW

    private val aimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = green
        strokeWidth = 6f
        style = Paint.Style.STROKE
        setShadowLayer(12f, 0f, 0f, green)
    }

    private val deflectPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = red
        strokeWidth = 5f
        style = Paint.Style.STROKE
        setShadowLayer(10f, 0f, 0f, red)
    }

    private val bouncePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = yellow
        strokeWidth = 4f
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(
            floatArrayOf(18f, 12f),
            0f
        )
    }

    private val ghostPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(100, 0, 255, 200)
        style = Paint.Style.FILL
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = green
        textSize = 36f
        typeface = Typeface.DEFAULT_BOLD
    }

    fun update(
        d: VisionEngine.DetectionResult,
        t: TrajectoryResult?
    ) {
        detection = d
        trajectory = t
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {

        super.onDraw(canvas)

        val det = detection ?: return

        val striker = det.striker ?: return

        val traj = trajectory

        if (traj == null) {
            canvas.drawText(
                "SEARCHING TARGET...",
                30f,
                80f,
                textPaint
            )
            return
        }

        // Striker position
        canvas.drawCircle(
            striker.cx,
            striker.cy,
            striker.r + 8f,
            aimPaint
        )

        // Main aiming trajectory
        traj.segments.forEachIndexed { index, segment ->

            canvas.drawLine(
                segment.first.x,
                segment.first.y,
                segment.second.x,
                segment.second.y,
                if (index == 0) aimPaint else bouncePaint
            )
        }

        // Ghost ball position
        traj.ghostBallCenter?.let {

            canvas.drawCircle(
                it.x,
                it.y,
                striker.r,
                ghostPaint
            )
        }

        // Coin direction after impact
        traj.coinDeflectSegments.forEach { segment ->

            canvas.drawLine(
                segment.first.x,
                segment.first.y,
                segment.second.x,
                segment.second.y,
                deflectPaint
            )
        }

        // Target status
        if (traj.hitCoin != null) {

            canvas.drawText(
                if (traj.pocketedCoin != null)
                    "TARGET POCKET!"
                else
                    "TARGET FOUND",
                30f,
                80f,
                textPaint
            )

        } else {

            canvas.drawText(
                "CALCULATING...",
                30f,
                80f,
                textPaint
            )
        }
    }
}
