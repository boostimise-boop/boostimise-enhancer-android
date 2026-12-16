package com.boostimise.enhancer.core

import java.io.File
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

// PC check of ZoomMath against Pillow (tools/zoom_oracle.py writes the reference file). Nothing here ships in the app.

private class OracleCase(val o: Int, val sw: Int, val sh: Int, val dw: Int, val dh: Int, val stored: IntArray, val shown: IntArray)

private fun readOracle(f: File): List<OracleCase> {
    val lines = f.readLines().filter { it.isNotBlank() }
    val numbers = { s: String -> s.trim().split(" ").map { it.toInt() }.toIntArray() }
    val out = ArrayList<OracleCase>()
    var i = 0
    while (i < lines.size) {
        val h = lines[i].trim().split(" ")
        require(h[0] == "O" && h.size == 6) { "unexpected line in the oracle file: ${lines[i]}" }
        out += OracleCase(h[1].toInt(), h[2].toInt(), h[3].toInt(), h[4].toInt(), h[5].toInt(), numbers(lines[i + 1]), numbers(lines[i + 2]))
        i += 3
    }
    return out
}

private val RECTS = listOf(
    doubleArrayOf(0.0, 0.0, 1.0, 1.0),
    doubleArrayOf(0.0, 0.0, 0.3, 0.3),
    doubleArrayOf(0.7, 0.7, 1.0, 1.0),
    doubleArrayOf(0.13, 0.21, 0.58, 0.77),
    doubleArrayOf(0.5, 0.5, 0.52, 0.52),
    doubleArrayOf(0.25, 0.0, 0.75, 1.0),
    doubleArrayOf(0.0, 0.4, 1.0, 0.6),
)

private fun near(a: Double, b: Double) = abs(a - b) < 1e-9

fun zoomCheck(oracle: File): Boolean {
    var all = true
    for (c in readOracle(oracle)) {
        val tag = "orientation ${c.o} (${c.sw}x${c.sh} stored, ${c.dw}x${c.dh} shown)"

        all = report("$tag: axes swap", ZoomMath.swapsAxes(c.o) == (c.dw == c.sh && c.dh == c.sw)) && all

        // every stored pixel lands on the displayed pixel that holds the same number
        var bad = 0
        for (y in 0 until c.sh) for (x in 0 until c.sw) {
            val uv = ZoomMath.toDisplay(c.o, (x + 0.5) / c.sw, (y + 0.5) / c.sh)
            val xx = floor(uv[0] * c.dw).toInt()
            val yy = floor(uv[1] * c.dh).toInt()
            if (xx !in 0 until c.dw || yy !in 0 until c.dh || c.shown[yy * c.dw + xx] != c.stored[y * c.sw + x]) bad++
        }
        all = report("$tag: stored -> displayed", bad == 0, if (bad > 0) "$bad pixels wrong" else "${c.sw * c.sh} pixels") && all

        // every displayed pixel comes from the stored pixel that toStored names
        bad = 0
        for (yy in 0 until c.dh) for (xx in 0 until c.dw) {
            val ab = ZoomMath.toStored(c.o, (xx + 0.5) / c.dw, (yy + 0.5) / c.dh)
            val x = floor(ab[0] * c.sw).toInt()
            val y = floor(ab[1] * c.sh).toInt()
            if (x !in 0 until c.sw || y !in 0 until c.sh || c.stored[y * c.sw + x] != c.shown[yy * c.dw + xx]) bad++
        }
        all = report("$tag: displayed -> stored", bad == 0, if (bad > 0) "$bad pixels wrong" else "${c.dw * c.dh} pixels") && all

        // rectangles: the block of stored pixels holds every displayed pixel of the rectangle, and not much more
        var rectOk = true
        val why = ArrayList<String>()
        for (r in RECTS) {
            val (u0, v0, u1, v1) = r.toList()
            val b = ZoomMath.storedPixels(c.o, u0, v0, u1, v1, c.sw, c.sh)
            val (x0, y0, x1, y1) = b.toList()
            // 1. coverage
            for (yy in 0 until c.dh) for (xx in 0 until c.dw) {
                val u = (xx + 0.5) / c.dw
                val v = (yy + 0.5) / c.dh
                if (u in u0..u1 && v in v0..v1) {
                    val n = c.shown[yy * c.dw + xx]
                    val sx = n % c.sw
                    val sy = n / c.sw
                    if (sx !in x0 until x1 || sy !in y0 until y1) { rectOk = false; why += "pixel ($xx,$yy) of rect ${r.toList()} outside block ${b.toList()}" }
                }
            }
            // 2. tightness
            val p = ZoomMath.toStored(c.o, u0, v0)
            val q = ZoomMath.toStored(c.o, u1, v1)
            val wantW = ceil(abs(p[0] - q[0]) * c.sw - 1e-6).toInt() + 1
            val wantH = ceil(abs(p[1] - q[1]) * c.sh - 1e-6).toInt() + 1
            if (x1 - x0 > wantW || y1 - y0 > wantH) { rectOk = false; why += "block ${b.toList()} too large for rect ${r.toList()}" }
            // 3. the displayed fractions of the block contain the rectangle (within one displayed pixel)
            val f = ZoomMath.displayFractions(c.o, x0, y0, x1, y1, c.sw, c.sh)
            val slackU = 1.0 / c.dw + 1e-9
            val slackV = 1.0 / c.dh + 1e-9
            if (f[0] > u0 + 1e-9 || f[1] > v0 + 1e-9 || f[2] < u1 - 1e-9 || f[3] < v1 - 1e-9 ||
                f[0] < u0 - slackU || f[1] < v0 - slackV || f[2] > u1 + slackU || f[3] > v1 + slackV
            ) { rectOk = false; why += "fractions ${f.toList()} do not fit rect ${r.toList()}" }
            // 4. every stored pixel of the block lies inside those fractions
            for (y in y0 until y1) for (x in x0 until x1) {
                val uv = ZoomMath.toDisplay(c.o, (x + 0.5) / c.sw, (y + 0.5) / c.sh)
                if (uv[0] < f[0] - 1e-9 || uv[0] > f[2] + 1e-9 || uv[1] < f[1] - 1e-9 || uv[1] > f[3] + 1e-9) {
                    rectOk = false; why += "stored pixel ($x,$y) outside fractions ${f.toList()}"
                }
            }
        }
        all = report("$tag: ${RECTS.size} rectangles", rectOk, why.take(3).joinToString("; ")) && all
    }

    // power-of-two sample sizes
    val samples = listOf(0.3 to 1, 1.0 to 1, 1.999 to 1, 2.0 to 2, 3.9 to 2, 4.0 to 4, 7.99 to 4, 8.0 to 8, 1000.0 to 512, 1e12 to 16384)
    val badSamples = samples.filter { ZoomMath.sampleSize(it.first) != it.second }
    all = report("sample sizes", badSamples.isEmpty(), badSamples.joinToString { "${it.first} -> ${ZoomMath.sampleSize(it.first)} (want ${it.second})" }) && all

    // the visible window
    fun win(vararg a: Double) = a
    val windows = listOf(
        Triple("whole picture", ZoomMath.viewWindow(0.0, 0.0, 1000.0, 750.0, 1.0, 0.0), win(0.0, 0.0, 1.0, 1.0)),
        Triple("right half of the top at 2x", ZoomMath.viewWindow(-1000.0, 0.0, 1000.0, 750.0, 2.0, 0.0), win(0.5, 0.0, 1.0, 0.5)),
        Triple("4x with a margin", ZoomMath.viewWindow(-300.0, -150.0, 1000.0, 750.0, 4.0, 0.25), win(0.0125, 0.0, 0.3875, 0.3625)),
        Triple("bottom right corner at 3x", ZoomMath.viewWindow(-2000.0, -1500.0, 1000.0, 750.0, 3.0, 0.0), win(2.0 / 3, 2.0 / 3, 1.0, 1.0)),
        Triple("margin stays inside", ZoomMath.viewWindow(-2000.0, -1500.0, 1000.0, 750.0, 3.0, 0.5), win(0.5, 0.5, 1.0, 1.0)),
    )
    for ((name, got, want) in windows) {
        all = report("window: $name", got.indices.all { near(got[it], want[it]) }, "got ${got.toList()}") && all
    }
    return all
}
