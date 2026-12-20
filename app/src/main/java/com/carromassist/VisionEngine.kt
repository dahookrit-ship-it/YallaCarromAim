
package com.carromassist

import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.RectF
import android.util.Log
import org.opencv.android.Utils
import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

object VisionEngine {

    private const val TAG = "VisionEngine"

    // Yalla Ludo wooden board HSV
    private val BOARD_LOWER = Scalar(5.0, 20.0, 65.0)
    private val BOARD_UPPER = Scalar(35.0, 240.0, 255.0)

    data class DetectionResult(
        val striker: Circle?,
        val coins: List<Circle>,
        val boardRect: RectF?,
        val pockets: List<PointF>
    )

    fun detect(bitmap: Bitmap): DetectionResult {

        if (bitmap.isRecycled ||
            bitmap.width <= 0 ||
            bitmap.height <= 0
        ) {
            return emptyResult()
        }

        val src = Mat()
        val hsv = Mat()
        val gray = Mat()
        val circles = Mat()

        try {

            Utils.bitmapToMat(bitmap, src)

            if (src.empty()) return emptyResult()

            // Android Bitmap is RGBA
            Imgproc.cvtColor(
                src,
                hsv,
                Imgproc.COLOR_RGBA2HSV
            )

            Imgproc.cvtColor(
                src,
                gray,
                Imgproc.COLOR_RGBA2GRAY
            )

            val board = detectBoard(
                hsv,
                src.cols(),
                src.rows()
            ) ?: return emptyResult()

            val pockets = derivePockets(board)

            Imgproc.medianBlur(
                gray,
                gray,
                5
            )

            val minDimension = min(
                src.cols(),
                src.rows()
            ).toDouble()

            val minRadius = max(
                7,
                (minDimension * 0.011).toInt()
            )

            val maxRadius = max(
                minRadius + 5,
                (minDimension * 0.040).toInt()
            )

            Imgproc.HoughCircles(
                gray,
                circles,
                Imgproc.HOUGH_GRADIENT,
                1.2,
                max(18.0, minDimension * 0.027),
                100.0,
                24.0,
                minRadius,
                maxRadius
            )

            var striker: Circle? = null
            var strikerRadius = 0f

            val coins = mutableListOf<Circle>()

            if (!circles.empty()) {

                for (i in 0 until circles.cols()) {

                    val data = circles.get(0, i)
                        ?: continue

                    if (data.size < 3) continue

                    val cx = data[0].toFloat()
                    val cy = data[1].toFloat()
                    val radius = data[2].toFloat()

                    if (!board.contains(cx, cy)) {
                        continue
                    }

                    if (radius < minRadius ||
                        radius > maxRadius
                    ) continue

                    val color = getAverageHSV(
                        hsv,
                        cx.toInt(),
                        cy.toInt(),
                        radius.toInt()
                    ) ?: continue

                    val h = color[0]
                    val s = color[1]
                    val v = color[2]

                    val detected = Circle(
                        cx,
                        cy,
                        radius
                    )

                    when {

                        isStriker(h, s, v) -> {

                            if (striker == null ||
                                radius > strikerRadius
                            ) {
                                striker = detected
                                strikerRadius = radius
                            }
                        }

                        isCoinColor(h, s, v) -> {

                            if (!isDuplicate(
                                    detected,
                                    coins
                                )
                            ) {
                                coins.add(detected)
                            }
                        }
                    }
                }
            }

            Log.d(
                TAG,
                "YALLA DETECTION: " +
                    "Board=true, " +
                    "Striker=${striker != null}, " +
                    "Coins=${coins.size}, " +
                    "Pockets=${pockets.size}"
            )

            return DetectionResult(
                striker = striker,
                coins = coins,
                boardRect = board,
                pockets = pockets
            )

        } catch (e: Exception) {

            Log.e(
                TAG,
                "Detection error",
                e
            )

            return emptyResult()

        } finally {

            src.release()
            hsv.release()
            gray.release()
            circles.release()
        }
    }

    private fun detectBoard(
        hsv: Mat,
        width: Int,
        height: Int
    ): RectF? {

        val mask = Mat()
        val kernel = Imgproc.getStructuringElement(
            Imgproc.MORPH_RECT,
            Size(9.0, 9.0)
        )

        val contours = mutableListOf<MatOfPoint>()
        val hierarchy = Mat()

        try {

            Core.inRange(
                hsv,
                BOARD_LOWER,
                BOARD_UPPER,
                mask
            )

            Imgproc.morphologyEx(
                mask,
                mask,
                Imgproc.MORPH_CLOSE,
                kernel
            )

            Imgproc.findContours(
                mask,
                contours,
                hierarchy,
                Imgproc.RETR_EXTERNAL,
                Imgproc.CHAIN_APPROX_SIMPLE
            )

            var bestRect: RectF? = null
            var bestArea = 0.0

            for (contour in contours) {

                val area = Imgproc.contourArea(
                    contour
                )

                if (area < width * height * 0.06) {
                    continue
                }

                val rect = Imgproc.boundingRect(
                    contour
                )

                val ratio =
                    rect.width.toFloat() /
                    rect.height.toFloat()

                // Carrom board is approximately square
                if (ratio < 0.70f ||
                    ratio > 1.40f
                ) continue

                if (rect.width < width * 0.35 ||
                    rect.height < height * 0.20
                ) continue

                if (area > bestArea) {

                    bestArea = area

                    bestRect = RectF(
                        rect.x.toFloat(),
                        rect.y.toFloat(),
                        (rect.x + rect.width).toFloat(),
                        (rect.y + rect.height).toFloat()
                    )
                }
            }

            return bestRect

        } finally {

            mask.release()
            kernel.release()
            hierarchy.release()

            contours.forEach {
                it.release()
            }
        }
    }

    private fun getAverageHSV(
        hsv: Mat,
        x: Int,
        y: Int,
        radius: Int
    ): DoubleArray? {

        val size = max(2, radius / 3)

        val left = max(0, x - size)
        val top = max(0, y - size)

        val right = min(
            hsv.cols(),
            x + size + 1
        )

        val bottom = min(
            hsv.rows(),
            y + size + 1
        )

        if (right <= left || bottom <= top) {
            return null
        }

        val roi = hsv.submat(
            Rect(
                left,
                top,
                right - left,
                bottom - top
            )
        )

        try {

            return Core.mean(roi).`val`

        } finally {

            roi.release()
        }
    }

    private fun isStriker(
        h: Double,
        s: Double,
        v: Double
    ): Boolean {

        return h in 35.0..95.0 &&
            s > 55.0 &&
            v > 55.0
    }

    private fun isCoinColor(
        h: Double,
        s: Double,
        v: Double
    ): Boolean {

        val red =
            (h <= 12.0 || h >= 170.0) &&
            s > 60.0 &&
            v > 65.0

        val white =
            s < 90.0 &&
            v > 120.0

        val black =
            v < 100.0

        return red || white || black
    }

    private fun isDuplicate(
        candidate: Circle,
        existing: List<Circle>
    ): Boolean {

        for (coin in existing) {

            val dx = candidate.x - coin.x
            val dy = candidate.y - coin.y

            val distance = sqrt(
                dx * dx + dy * dy
            )

            if (distance <
                min(candidate.radius, coin.radius) * 0.75f
            ) {
                return true
            }
        }

        return false
    }

    private fun derivePockets(
        board: RectF
    ): List<PointF> {

        val p = board.width() * 0.055f

        return listOf(

            PointF(
                board.left + p,
                board.top + p
            ),

            PointF(
                board.right - p,
                board.top + p
            ),

            PointF(
                board.left + p,
                board.bottom - p
            ),

            PointF(
                board.right - p,
                board.bottom - p
            )
        )
    }

    private fun emptyResult(): DetectionResult {

        return DetectionResult(
            striker = null,
            coins = emptyList(),
            boardRect = null,
            pockets = emptyList()
        )
    }
}
