
package com.carromassist

import android.graphics.PointF
import kotlin.math.*

data class Circle(
    val cx: Float,
    val cy: Float,
    val r: Float
)

data class TrajectoryResult(
    val segments: List<Pair<PointF, PointF>>,
    val hitCoin: Circle?,
    val coinDeflectSegments: List<Pair<PointF, PointF>>,
    val ghostBallCenter: PointF?,
    val bounceCount: Int,
    val pocketedCoin: Circle?
)

object PhysicsEngine {

    private const val STEP = 2.5f
    private const val MAX_STEPS = 3000
    private const val MAX_BOUNCES = 5
    private const val DRAW_INTERVAL = 8

    var boardLeft = 0f
    var boardTop = 0f
    var boardRight = 0f
    var boardBottom = 0f

    var pockets: List<PointF> = emptyList()

    fun trace(
        sx: Float,
        sy: Float,
        dx: Float,
        dy: Float,
        coins: List<Circle>,
        strikerR: Float
    ): TrajectoryResult {

        val segments =
            mutableListOf<Pair<PointF, PointF>>()

        val deflectSegments =
            mutableListOf<Pair<PointF, PointF>>()

        var x = sx
        var y = sy

        val direction = normalize(dx, dy)

        var vx = direction.first
        var vy = direction.second

        var prevX = x
        var prevY = y

        var hitCoin: Circle? = null
        var ghost: PointF? = null
        var pocketed: Circle? = null

        var bounces = 0

        for (step in 0 until MAX_STEPS) {

            val nx = x + vx * STEP
            val ny = y + vy * STEP

            if (isNearPocket(nx, ny, strikerR)) {
                addSegment(
                    segments,
                    prevX,
                    prevY,
                    x,
                    y
                )
                break
            }

            var bounced = false

            if (nx < boardLeft + strikerR) {
                vx = abs(vx)
                bounced = true
            } else if (nx > boardRight - strikerR) {
                vx = -abs(vx)
                bounced = true
            }

            if (ny < boardTop + strikerR) {
                vy = abs(vy)
                bounced = true
            } else if (ny > boardBottom - strikerR) {
                vy = -abs(vy)
                bounced = true
            }

            if (bounced) {
                bounces++

                if (bounces > MAX_BOUNCES) break
            }

            x = nx
            y = ny

            if (step % DRAW_INTERVAL == 0) {
                addSegment(
                    segments,
                    prevX,
                    prevY,
                    x,
                    y
                )

                prevX = x
                prevY = y
            }

            var collision: Circle? = null
            var collisionDistance = Float.MAX_VALUE

            for (coin in coins) {

                val distance = hypot(
                    x - coin.cx,
                    y - coin.cy
                )

                if (distance < strikerR + coin.r &&
                    distance < collisionDistance
                ) {
                    collision = coin
                    collisionDistance = distance
                }
            }

            if (collision != null) {

                val coin = collision

                addSegment(
                    segments,
                    prevX,
                    prevY,
                    x,
                    y
                )

                hitCoin = coin

                ghost = PointF(x, y)

                val normal = normalize(
                    coin.cx - x,
                    coin.cy - y
                )

                deflectSegments.addAll(
                    traceCoinPath(
                        coin.cx,
                        coin.cy,
                        normal.first,
                        normal.second,
                        coin.r,
                        coins.filter { it !== coin }
                    )
                )

                if (isNearPocket(
                        coin.cx,
                        coin.cy,
                        coin.r
                    )
                ) {
                    pocketed = coin
                } else if (
                    deflectSegments.isNotEmpty()
                ) {

                    val last =
                        deflectSegments.last().second

                    if (isNearPocket(
                            last.x,
                            last.y,
                            coin.r
                        )
                    ) {
                        pocketed = coin
                    }
                }

                return TrajectoryResult(
                    segments,
                    hitCoin,
                    deflectSegments,
                    ghost,
                    bounces,
                    pocketed
                )
            }
        }

        addSegment(
            segments,
            prevX,
            prevY,
            x,
            y
        )

        return TrajectoryResult(
            segments,
            null,
            emptyList(),
            null,
            bounces,
            null
        )
    }

    private fun traceCoinPath(
        sx: Float,
        sy: Float,
        dx: Float,
        dy: Float,
        coinR: Float,
        others: List<Circle>
    ): List<Pair<PointF, PointF>> {

        val segments =
            mutableListOf<Pair<PointF, PointF>>()

        var x = sx
        var y = sy

        val direction = normalize(dx, dy)

        var vx = direction.first
        var vy = direction.second

        var prevX = x
        var prevY = y

        var bounces = 0

        for (step in 0 until MAX_STEPS) {

            val nx = x + vx * STEP
            val ny = y + vy * STEP

            if (isNearPocket(nx, ny, coinR)) {

                addSegment(
                    segments,
                    prevX,
                    prevY,
                    nx,
                    ny
                )

                break
            }

            var bounced = false

            if (nx < boardLeft + coinR) {
                vx = abs(vx)
                bounced = true
            } else if (nx > boardRight - coinR) {
                vx = -abs(vx)
                bounced = true
            }

            if (ny < boardTop + coinR) {
                vy = abs(vy)
                bounced = true
            } else if (ny > boardBottom - coinR) {
                vy = -abs(vy)
                bounced = true
            }

            if (bounced) {
                bounces++

                if (bounces > 3) break
            }

            x = nx
            y = ny

            if (step % DRAW_INTERVAL == 0) {

                addSegment(
                    segments,
                    prevX,
                    prevY,
                    x,
                    y
                )

                prevX = x
                prevY = y
            }

            // Check collision with another coin
            for (other in others) {

                val distance = hypot(
                    x - other.cx,
                    y - other.cy
                )

                if (distance < coinR + other.r) {

                    addSegment(
                        segments,
                        prevX,
                        prevY,
                        x,
                        y
                    )

                    return segments
                }
            }
        }

        addSegment(
            segments,
            prevX,
            prevY,
            x,
            y
        )

        return segments
    }

    private fun addSegment(
        list: MutableList<Pair<PointF, PointF>>,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float
    ) {

        if (hypot(x2 - x1, y2 - y1) < 1f) {
            return
        }

        list.add(
            PointF(x1, y1) to PointF(x2, y2)
        )
    }

    private fun isNearPocket(
        x: Float,
        y: Float,
        coinR: Float
    ): Boolean {

        return pockets.any { pocket ->

            hypot(
                x - pocket.x,
                y - pocket.y
            ) < coinR * 3.5f
        }
    }

    fun normalize(
        dx: Float,
        dy: Float
    ): Pair<Float, Float> {

        val length = hypot(dx, dy)

        return if (length < 0.001f) {
            0f to -1f
        } else {
            dx / length to dy / length
        }
    }
}
