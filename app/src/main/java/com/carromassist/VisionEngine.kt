
package com.carromassist

import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.RectF
import android.util.Log
import org.opencv.android.Utils
import org.opencv.core.*
import org.opencv.imgproc.Imgproc

object VisionEngine {

    // Wooden Carrom Board HSV
    private val BOARD_LOWER =
        Scalar(5.0, 25.0, 80.0)

    private val BOARD_UPPER =
        Scalar(35.0, 220.0, 255.0)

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

            if (src.empty()) {
                return emptyResult()
            }

            // RGB2HSV accepts 3 or 4 channel input
            Imgproc.cvtColor(
                src,
                hsv,
                Imgproc.COLOR_RGB2HSV
            )

            val boardRect = detectBoard(
                hsv,
                src.width(),
                src.height()
            ) ?: return emptyResult()

            val pockets = derivePockets(boardRect)

            // RGB2GRAY also accepts 3 or 4 channel input
            Imgproc.cvtColor(
                src,
                gray,
                Imgproc.COLOR_RGB2GRAY
            )

            Imgproc.medianBlur(
                gray,
                gray,
                5
            )

            Imgproc.HoughCircles(
                gray,
                circles,
                Imgproc.HOUGH_GRADIENT,
                1.2,
                25.0,
                100.0,
                28.0,
                10,
                45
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

                    if (!boardRect.contains(cx, cy)) {
                        continue
                    }

                    val color = getAverageHSV(
                        hsv,
                        cx.toInt(),
                        cy.toInt(),
                        radius.toInt()
                    ) ?: continue

                    val h = color[0]
                    val s = color[1]
                    val v = color[2]

                    val detectedCircle =
                        Circle(cx, cy, radius)

                    if (isStriker(h, s, v)) {

                        // Keep largest green candidate
                        if (striker == null ||
                            radius > strikerRadius
                        ) {
                            striker = detectedCircle
                            strikerRadius = radius
                        }

                    } else if (isCoinColor(h, s, v)) {

                        coins.add(detectedCircle)
                    }
                }
            }

            Log.d(
                "VisionEngine",
                "Board detected. Striker=${striker != null}, Coins=${coins.size}"
            )

            return DetectionResult(
                striker,
                coins,
                boardRect,
                pockets
            )

        } catch (e: Exception) {

            Log.e(
                "VisionEngine",
                "Detection failed",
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
        w: Int,
        h: Int
    ): RectF? {

        val mask = Mat()

        val kernel = Imgproc.getStructuringElement(
            Imgproc.MORPH_RECT,
            Size(7.0, 7.0)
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

                val area = Imgproc.contourArea(contour)

                if (area < w * h * 0.08) {
                    continue
                }

                val rect = Imgproc.boundingRect(contour)

                val ratio =
                    rect.width.toFloat() /
                    rect.height.toFloat()

                if (ratio < 0.70f ||
                    ratio > 1.40f
                ) {
                    continue
                }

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

            for (contour in contours) {
                contour.release()
            }
        }
    }

    private fun getAverageHSV(
        hsv: Mat,
        x: Int,
        y: Int,
        radius: Int
    ): DoubleArray? {

        val size = maxOf(2, radius / 3)

        val left = maxOf(0, x - size)
        val top = maxOf(0, y - size)

        val right = minOf(
            hsv.cols(),
            x + size + 1
        )

        val bottom = minOf(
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

        // Green striker
        return h in 35.0..95.0 &&
               s > 65.0 &&
               v > 65.0
    }

    private fun isCoinColor(
        h: Double,
        s: Double,
        v: Double
    ): Boolean {

        val red =
            (h <= 12.0 || h >= 170.0) &&
            s > 65.0 &&
            v > 65.0

        val white =
            s < 75.0 &&
            v > 130.0

        val black =
            v < 105.0

        return red || white || black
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
            null,
            emptyList(),
            null,
            emptyList()
        )
    }
}
