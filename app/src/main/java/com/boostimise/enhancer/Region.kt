package com.boostimise.enhancer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.boostimise.enhancer.core.ZoomMath
import java.io.File

/** A decoded piece of a photo, and the part of the displayed photo it covers (fractions 0..1 of its width and height). */
class Detail(val image: ImageBitmap, val u0: Float, val v0: Float, val u1: Float, val v1: Float)

/**
 * A photo file read in pieces. The comparison shows a picture of at most 2048 px; when the user zooms in beyond what
 * that can show, only the part on screen is decoded from the file, at the screen's resolution - so a 40 MP result can
 * be inspected pixel by pixel without ever being held whole in memory. Used from worker threads (decoding is serialized).
 */
class RegionSource(private val file: File) {
    private val lock = Any()
    private var decoder: BitmapRegionDecoder? = null
    private var orientation = 1
    private var unusable = false

    private fun open(): BitmapRegionDecoder? {
        decoder?.let { return it }
        if (unusable) return null
        return try {
            orientation = readOrientation(file)
            @Suppress("DEPRECATION")
            BitmapRegionDecoder.newInstance(file.path, false)
        } catch (_: Throwable) {
            null
        }.also { if (it == null) unusable = true else decoder = it }
    }

    /**
     * The part ``window`` (displayed fractions u0, v0, u1, v1) of the photo, decoded for a screen that shows the whole
     * photo ``screenWidth`` px wide. Null when the picture already on screen (``baseWidth`` px wide) is as sharp as the
     * photo or the screen allows, or when the file can't be read in pieces (the zoom then stays on the picture).
     */
    fun detail(window: DoubleArray, baseWidth: Int, screenWidth: Double): Detail? = synchronized(lock) {
        try {
            val d = open() ?: return null
            val shownWidth = if (ZoomMath.swapsAxes(orientation)) d.height else d.width
            if (baseWidth >= shownWidth || baseWidth >= screenWidth) return null
            val r = ZoomMath.storedPixels(orientation, window[0], window[1], window[2], window[3], d.width, d.height)
            var sample = ZoomMath.sampleSize(shownWidth / screenWidth)
            while ((r[2] - r[0]).toLong() / sample * ((r[3] - r[1]).toLong() / sample) > MAX_PIXELS) sample *= 2
            val raw = d.decodeRegion(Rect(r[0], r[1], r[2], r[3]), BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }) ?: return null
            val turn = orientationMatrix(orientation)
            val upright = if (turn == null) raw else Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, turn, true).also { if (it !== raw) raw.recycle() }
            val f = ZoomMath.displayFractions(orientation, r[0], r[1], r[2], r[3], d.width, d.height)
            Detail(upright.asImageBitmap(), f[0].toFloat(), f[1].toFloat(), f[2].toFloat(), f[3].toFloat())
        } catch (_: Throwable) {
            null                              // out of memory or an unreadable file: the picture stays as it is
        }
    }

    fun close() = synchronized(lock) {
        unusable = true
        decoder?.recycle()
        decoder = null
    }

    private companion object {
        const val MAX_PIXELS = 6_000_000L     // ~24 MB per piece
    }
}
