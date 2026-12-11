package com.evdokimov.winkscroll.vision

import kotlin.math.hypot

data class Point2f(val x: Float, val y: Float)

/**
 * Pure geometric Eye Aspect Ratio & head yaw calculation from 478 MediaPipe landmarks.
 */
object EyeMath {
    private fun dist(a: Point2f, b: Point2f): Float = hypot(a.x - b.x, a.y - b.y)

    /**
     * Computes 6-point EAR = (||p2 - p6|| + ||p3 - p5||) / (2 * ||p1 - p4||).
     */
    fun computeEar(
        outerCorner: Point2f,
        upperOuter: Point2f,
        upperInner: Point2f,
        innerCorner: Point2f,
        lowerInner: Point2f,
        lowerOuter: Point2f,
    ): Float {
        val horiz = dist(outerCorner, innerCorner)
        if (horiz < 1e-5f) return 0f
        val v1 = dist(upperOuter, lowerOuter)
        val v2 = dist(upperInner, lowerInner)
        return (v1 + v2) / (2f * horiz)
    }

    /**
     * Normalized horizontal face asymmetry ratio around 0f (centered face).
     */
    fun computeYawRatio(
        noseTip: Point2f,
        leftCheek: Point2f,
        rightCheek: Point2f,
    ): Float {
        val minX = minOf(leftCheek.x, rightCheek.x)
        val maxX = maxOf(leftCheek.x, rightCheek.x)
        val width = maxX - minX
        if (width < 0.05f) return 1f
        return ((noseTip.x - minX) / width) - 0.5f
    }
}
