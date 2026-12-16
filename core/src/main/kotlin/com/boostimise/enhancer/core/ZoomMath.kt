package com.boostimise.enhancer.core

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * The arithmetic behind zooming a result to its real pixels: which part of a photo FILE is on screen, and how
 * coarsely that part may be decoded.
 *
 * Two kinds of fractions are used. (u, v) run left to right and top to bottom over the photo as it is DISPLAYED
 * (EXIF orientation applied, 0..1). (a, b) are the same over the photo as it is STORED in the file. They differ
 * only for the photos a phone's camera saved sideways or mirrored (EXIF orientation 2..8).
 *
 * Plain Kotlin (no Android classes): checked on a PC against Pillow's orientation handling, see ZoomCheck.kt.
 */
object ZoomMath {
    /** Stored fractions (a, b) of the displayed point (u, v), for EXIF orientation 1..8 (anything else counts as 1). */
    fun toStored(orientation: Int, u: Double, v: Double): DoubleArray = when (orientation) {
        2 -> doubleArrayOf(1 - u, v)             // mirrored left-right
        3 -> doubleArrayOf(1 - u, 1 - v)         // upside down
        4 -> doubleArrayOf(u, 1 - v)             // mirrored top-bottom
        5 -> doubleArrayOf(v, u)                 // transposed
        6 -> doubleArrayOf(v, 1 - u)             // shown rotated a quarter turn clockwise
        7 -> doubleArrayOf(1 - v, 1 - u)         // transversed
        8 -> doubleArrayOf(1 - v, u)             // shown rotated a quarter turn counter-clockwise
        else -> doubleArrayOf(u, v)
    }

    /** Displayed fractions (u, v) of the stored point (a, b): the reverse of [toStored]. */
    fun toDisplay(orientation: Int, a: Double, b: Double): DoubleArray = when (orientation) {
        2 -> doubleArrayOf(1 - a, b)
        3 -> doubleArrayOf(1 - a, 1 - b)
        4 -> doubleArrayOf(a, 1 - b)
        5 -> doubleArrayOf(b, a)
        6 -> doubleArrayOf(1 - b, a)
        7 -> doubleArrayOf(1 - b, 1 - a)
        8 -> doubleArrayOf(b, 1 - a)
        else -> doubleArrayOf(a, b)
    }

    /** Whether the displayed photo is the stored one turned sideways (width and height swap). */
    fun swapsAxes(orientation: Int): Boolean = orientation in 5..8

    /**
     * The displayed rectangle [u0,u1] x [v0,v1] as the smallest block of whole stored pixels [x0,x1) x [y0,y1)
     * that holds it, in a file of sw x sh pixels. Returns x0, y0, x1, y1.
     */
    fun storedPixels(orientation: Int, u0: Double, v0: Double, u1: Double, v1: Double, sw: Int, sh: Int): IntArray {
        val p = toStored(orientation, u0, v0)
        val q = toStored(orientation, u1, v1)
        val x0 = floor(min(p[0], q[0]) * sw + EPS).toInt().coerceIn(0, sw - 1)
        val y0 = floor(min(p[1], q[1]) * sh + EPS).toInt().coerceIn(0, sh - 1)
        val x1 = ceil(max(p[0], q[0]) * sw - EPS).toInt().coerceIn(x0 + 1, sw)
        val y1 = ceil(max(p[1], q[1]) * sh - EPS).toInt().coerceIn(y0 + 1, sh)
        return intArrayOf(x0, y0, x1, y1)
    }

    /** The displayed fractions u0, v0, u1, v1 covered by the stored pixel block [x0,x1) x [y0,y1) of an sw x sh file. */
    fun displayFractions(orientation: Int, x0: Int, y0: Int, x1: Int, y1: Int, sw: Int, sh: Int): DoubleArray {
        val p = toDisplay(orientation, x0.toDouble() / sw, y0.toDouble() / sh)
        val q = toDisplay(orientation, x1.toDouble() / sw, y1.toDouble() / sh)
        return doubleArrayOf(min(p[0], q[0]), min(p[1], q[1]), max(p[0], q[0]), max(p[1], q[1]))
    }

    /**
     * The largest power of two that is at most ``ratio`` (but not below 1): when the file has ``ratio`` pixels for
     * each screen pixel, decoding every n-th pixel still leaves at least one file pixel per screen pixel.
     */
    fun sampleSize(photoPixelsPerScreenPixel: Double): Int {
        var s = 1
        while (photoPixelsPerScreenPixel >= s * 2.0 && s < 1 shl 14) s *= 2
        return s
    }

    /**
     * The part of the picture that is on screen, as displayed fractions u0, v0, u1, v1, grown by ``margin`` (a fraction
     * of its size) on every side and kept inside 0..1. The picture is boxW x boxH px at zoom 1; at ``zoom`` it is
     * drawn zoom times larger with its top-left corner at (offX, offY) (both <= 0 once it is bigger than the box).
     */
    fun viewWindow(offX: Double, offY: Double, boxW: Double, boxH: Double, zoom: Double, margin: Double): DoubleArray {
        val span = 1.0 / zoom
        val u0 = -offX / (boxW * zoom)
        val v0 = -offY / (boxH * zoom)
        val m = span * margin
        return doubleArrayOf(max(0.0, u0 - m), max(0.0, v0 - m), min(1.0, u0 + span + m), min(1.0, v0 + span + m))
    }

    private const val EPS = 1e-6
}
