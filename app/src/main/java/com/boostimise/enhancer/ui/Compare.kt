package com.boostimise.enhancer.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.boostimise.enhancer.Detail
import com.boostimise.enhancer.RegionSource
import com.boostimise.enhancer.core.ZoomMath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Where the comparison is: the divider (percent), the zoom and where the zoomed picture sits. The "box" is the
 * result's aspect ratio, as large as fits; zoom 1 is the whole picture in the box.
 */
class CompareState(val resW: Int, val resH: Int) {
    var pos by mutableFloatStateOf(50f)
    var zoom by mutableFloatStateOf(1f)
    var offX by mutableFloatStateOf(0f)
    var offY by mutableFloatStateOf(0f)
    var boxW by mutableFloatStateOf(1f)
    var boxH by mutableFloatStateOf(1f)

    /** Pieces decoded from the files at full detail while zoomed in (drawn over the 2048 px pictures). */
    var detailBefore by mutableStateOf<Detail?>(null)
    var detailAfter by mutableStateOf<Detail?>(null)

    fun oneToOne(): Float = if (boxW > 0f) max(1f, resW / boxW) else 1f
    fun maxZoom(): Float = max(8f, oneToOne() * 2f)

    private fun clampX(x: Float, z: Float) = min(0f, max(boxW - boxW * z, x))
    private fun clampY(y: Float, z: Float) = min(0f, max(boxH - boxH * z, y))

    fun setBox(w: Float, h: Float) {
        if (abs(w - boxW) < 0.5f && abs(h - boxH) < 0.5f) return
        boxW = w
        boxH = h
        panBy(0f, 0f)
    }

    fun zoomAt(z: Float, px: Float, py: Float) {
        val nz = min(maxZoom(), max(1f, z))
        val k = nz / zoom
        offX = clampX(px - (px - offX) * k, nz)
        offY = clampY(py - (py - offY) * k, nz)
        zoom = nz
    }

    fun panBy(dx: Float, dy: Float) {
        offX = clampX(offX + dx, zoom)
        offY = clampY(offY + dy, zoom)
    }

    fun zoomCenter(f: Float) = zoomAt(zoom * f, boxW / 2, boxH / 2)
    fun fit() = zoomAt(1f, 0f, 0f)
    fun actualPixels() = zoomAt(oneToOne(), boxW / 2, boxH / 2)
    fun percent(): Int = (zoom / oneToOne() * 100f).roundToInt()
}

/**
 * Before / after: drag the divider, pinch or double-tap to zoom, drag to move the zoomed picture. A vertical
 * swipe on the picture is left to the page, so it still scrolls.
 */
@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
@Composable
fun CompareView(
    state: CompareState, before: ImageBitmap?, after: ImageBitmap?, modifier: Modifier = Modifier,
    beforeSource: RegionSource? = null, afterSource: RegionSource? = null,
) {
    val density = LocalDensity.current
    val screenH = LocalConfiguration.current.screenHeightDp

    // Zoomed beyond what the (at most 2048 px) pictures can show: decode the part on screen from the files.
    LaunchedEffect(state, before, after, beforeSource, afterSource) {
        snapshotFlow { ZoomKey(state.zoom, state.offX, state.offY, state.boxW, state.boxH) }
            .debounce(150)
            .collectLatest { k ->
                val window = ZoomMath.viewWindow(k.offX.toDouble(), k.offY.toDouble(), k.boxW.toDouble(), k.boxH.toDouble(), k.zoom.toDouble(), 0.25)
                val screenW = k.boxW.toDouble() * k.zoom
                val a = if (afterSource != null && after != null) withContext(Dispatchers.IO) { afterSource.detail(window, after.width, screenW) } else null
                val b = if (beforeSource != null && before != null) withContext(Dispatchers.IO) { beforeSource.detail(window, before.width, screenW) } else null
                state.detailAfter = a
                state.detailBefore = b
            }
    }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val maxWpx = with(density) { maxWidth.toPx() }
        val maxHpx = with(density) { (screenH * 0.6f).dp.toPx() }
        val k = min(maxWpx / state.resW, maxHpx / state.resH)
        val wPx = state.resW * k
        val hPx = state.resH * k
        SideEffect { state.setBox(wPx, hPx) }
        val grab = with(density) { 28.dp.toPx() }
        val shape = RoundedCornerShape(14.dp)
        Box(
            Modifier.align(Alignment.TopCenter).size(with(density) { wPx.toDp() }, with(density) { hPx.toDp() })
                .clip(shape).checkerboard()
                .pointerInput(state) {
                    detectTapGestures(
                        onDoubleTap = { o -> state.zoomAt(if (state.zoom > 1.5f) 1f else 3f, o.x, o.y) },
                        onTap = { o -> state.pos = (o.x / state.boxW * 100f).coerceIn(0f, 100f) },
                    )
                }
                .pointerInput(state) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val start = down.position
                        val bw = state.boxW
                        val nearDivider = abs(start.x - state.pos / 100f * bw) < grab
                        val panMode = state.zoom > 1.001f && !nearDivider
                        val slop = viewConfiguration.touchSlop
                        var moving = false
                        var pinching = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.isEmpty()) break
                            if (pressed.size >= 2) {
                                pinching = true
                                moving = true
                                val z = event.calculateZoom()
                                val c = event.calculateCentroid()
                                val p = event.calculatePan()
                                state.zoomAt(state.zoom * z, c.x, c.y)
                                state.panBy(p.x, p.y)
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                                continue
                            }
                            if (pinching) continue
                            val ch = pressed[0]
                            if (!moving) {
                                val t = ch.position - start
                                if (panMode) {
                                    if (t.getDistance() > slop) moving = true
                                } else if (abs(t.x) > slop && abs(t.x) >= abs(t.y)) {
                                    moving = true
                                } else if (abs(t.y) > slop) {
                                    return@awaitEachGesture              // a vertical swipe: the page scrolls
                                }
                            }
                            if (moving) {
                                if (panMode) {
                                    val d = ch.positionChange()
                                    state.panBy(d.x, d.y)
                                } else {
                                    state.pos = (ch.position.x / bw * 100f).coerceIn(0f, 100f)
                                }
                                ch.consume()
                            }
                        }
                    }
                },
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val bw = size.width
                val bh = size.height
                val dstSize = IntSize((bw * state.zoom).roundToInt(), (bh * state.zoom).roundToInt())
                val dstOffset = IntOffset(state.offX.roundToInt(), state.offY.roundToInt())
                if (after != null) {
                    drawImage(after, IntOffset.Zero, IntSize(after.width, after.height), dstOffset, dstSize, filterQuality = FilterQuality.High)
                    state.detailAfter?.let { drawDetail(it, state, bw, bh) }
                }
                val bx = bw * state.pos / 100f
                if (before != null && bx > 0f) {
                    clipRect(0f, 0f, bx, bh) {
                        if (after == null) drawRect(C.Muted)
                        drawImage(before, IntOffset.Zero, IntSize(before.width, before.height), dstOffset, dstSize, filterQuality = FilterQuality.High)
                        state.detailBefore?.let { drawDetail(it, state, bw, bh) }
                    }
                }
            }
            if (after == null) {
                val t = rememberInfiniteTransition(label = "load")
                val a by t.animateFloat(0.4f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "dot")
                Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = 0.4f)), contentAlignment = Alignment.Center) {
                    Row(
                        Modifier.clip(RoundedCornerShape(18.dp)).background(Color.White.copy(alpha = 0.92f)).padding(horizontal = 16.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(C.Primary.copy(alpha = a)))
                        Txt("Loading full-resolution result...", size = 13.sp)
                    }
                }
            }
            // BEFORE / AFTER labels
            if (state.pos >= 12f) CompareLabel("BEFORE", Color.Black.copy(alpha = 0.6f), Modifier.align(Alignment.TopStart).padding(12.dp))
            if (state.pos <= 88f) CompareLabel("AFTER", C.Primary.copy(alpha = 0.85f), Modifier.align(Alignment.TopEnd).padding(12.dp))
            // divider and handle
            val lineW = with(density) { 2.dp.toPx() }
            Box(
                Modifier.offset { IntOffset((wPx * state.pos / 100f - lineW * 1.5f).roundToInt(), 0) }.width(2.dp).fillMaxHeight()
                    .background(Color.White).border(1.dp, Color.Black.copy(alpha = 0.18f)),
            )
            val handle = with(density) { 40.dp.toPx() }
            Box(
                Modifier.offset { IntOffset((wPx * state.pos / 100f - handle / 2).roundToInt(), (hPx / 2 - handle / 2).roundToInt()) }
                    .size(40.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.5f)).border(2.dp, Color.White, CircleShape),
                contentAlignment = Alignment.Center,
            ) { LIcon("chevrons-left-right", Color.White, 20.dp) }
            Box(Modifier.fillMaxSize().border(1.dp, C.Border, shape))
        }
    }
}

private data class ZoomKey(val zoom: Float, val offX: Float, val offY: Float, val boxW: Float, val boxH: Float)

/** A piece decoded from the file, drawn where it belongs in the zoomed picture. */
private fun DrawScope.drawDetail(d: Detail, state: CompareState, bw: Float, bh: Float) {
    val z = state.zoom
    val x = state.offX + d.u0 * bw * z
    val y = state.offY + d.v0 * bh * z
    val w = (d.u1 - d.u0) * bw * z
    val h = (d.v1 - d.v0) * bh * z
    drawImage(
        d.image, IntOffset.Zero, IntSize(d.image.width, d.image.height),
        IntOffset(x.roundToInt(), y.roundToInt()), IntSize(max(1, w.roundToInt()), max(1, h.roundToInt())),
        filterQuality = FilterQuality.High,
    )
}

@Composable
private fun CompareLabel(text: String, bg: Color, modifier: Modifier) {
    Box(modifier.clip(RoundedCornerShape(6.dp)).background(bg).padding(horizontal = 8.dp, vertical = 3.dp)) {
        Txt(text, size = 11.sp, weight = FontWeight.Bold, color = Color.White, letterSpacing = 1.1.sp)
    }
}

/** −, zoom %, +, Fit and 1:1 under the comparison. */
@Composable
fun CompareToolbar(state: CompareState) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        BxButton("", { state.zoomCenter(1f / 1.5f) }, variant = Btn.Outline, size = BtnSize.Sm, icon = "minus", enabled = state.zoom > 1.001f)
        Txt("${state.percent()}%", size = 12.sp, color = C.MutedFg, mono = true, align = TextAlign.Center, modifier = Modifier.width(58.dp))
        BxButton("", { state.zoomCenter(1.5f) }, variant = Btn.Outline, size = BtnSize.Sm, icon = "plus", enabled = state.zoom < state.maxZoom())
        Box(Modifier.width(10.dp))
        BxButton("Fit", { state.fit() }, variant = Btn.Outline, size = BtnSize.Sm, icon = "maximize", weight = FontWeight.SemiBold)
        Box(Modifier.width(6.dp))
        BxButton("1:1", { state.actualPixels() }, variant = Btn.Outline, size = BtnSize.Sm, icon = "scan-search", weight = FontWeight.SemiBold)
    }
}
