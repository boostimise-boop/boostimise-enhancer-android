package com.boostimise.enhancer.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.boostimise.enhancer.Analysis
import com.boostimise.enhancer.AnalysisState
import com.boostimise.enhancer.ItemStatus
import com.boostimise.enhancer.QueueItem
import com.boostimise.enhancer.ResultInfo
import com.boostimise.enhancer.core.doubleOrNull
import com.boostimise.enhancer.core.intOrNull
import com.boostimise.enhancer.core.str
import com.boostimise.enhancer.fmt1
import com.boostimise.enhancer.fmt2
import com.boostimise.enhancer.plural
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

// ------------------------------------------------------------------------------------------ checkerboard
private fun makeChecker(cell: Int): ShaderBrush {
    val bmp = Bitmap.createBitmap(cell * 2, cell * 2, Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(bmp)
    val p = android.graphics.Paint()
    p.color = 0xFFFFFFFF.toInt()
    c.drawRect(0f, 0f, cell * 2f, cell * 2f, p)
    p.color = 0xFFEDF1F5.toInt()
    c.drawRect(0f, 0f, cell.toFloat(), cell.toFloat(), p)
    c.drawRect(cell.toFloat(), cell.toFloat(), cell * 2f, cell * 2f, p)
    return ShaderBrush(ImageShader(bmp.asImageBitmap(), TileMode.Repeated, TileMode.Repeated))
}

private val checkerBrush by lazy { makeChecker(20) }

fun Modifier.checkerboard(): Modifier = this.drawBehind { drawRect(checkerBrush, size = Size(size.width, size.height)) }

// ------------------------------------------------------------------------------------------ processing
val PROCESS_STEPS = listOf(
    "analyzing" to "Analyzing image...", "detecting_faces" to "Detecting faces...", "restoring" to "Restoring image...",
    "upscaling" to "Upscaling...", "finalizing" to "Finalizing...",
)
private val ORDER = mapOf(
    "waiting" to -3, "uploading" to -2, "queued" to -1, "analyzing" to 0, "detecting_faces" to 1, "restoring" to 2,
    "upscaling" to 3, "finalizing" to 4, "saving" to 4, "done" to 5,
)

/** Photos that must finish before ``it`` starts (for the "waiting" message). */
fun aheadOf(items: List<QueueItem>, it: QueueItem): Int {
    val idx = items.indexOfFirst { x -> x.id == it.id }
    return items.withIndex().count { (i, x) -> (i < idx && x.status == ItemStatus.WAITING) || x.status.isActiveRun() }
}

private fun ItemStatus.isActiveRun() = this == ItemStatus.UPLOADING || this == ItemStatus.QUEUED || this == ItemStatus.PROCESSING

@Composable
private fun StepDot(state: Int) {   // 0 todo, 1 active, 2 done
    Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
        when (state) {
            2 -> Box(Modifier.size(24.dp).clip(CircleShape).background(C.Primary), contentAlignment = Alignment.Center) { LIcon("check", Color.White, 14.dp, strokeWidth = 2.5f) }
            1 -> Box(Modifier.size(24.dp).clip(CircleShape).border(1.dp, C.Primary, CircleShape), contentAlignment = Alignment.Center) { Spinner(14.dp, C.Primary) }
            else -> Box(Modifier.size(24.dp).clip(CircleShape).border(1.dp, C.Border, CircleShape), contentAlignment = Alignment.Center) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(C.MutedFg.copy(alpha = 0.5f)))
            }
        }
    }
}

@Composable
fun ProcessingCard(item: QueueItem, ahead: Int, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    val stage = item.stage
    val headline = when (stage) {
        "uploading" -> "Starting..."
        "queued" -> if ((item.queuePosition ?: 0) > 1) "Waiting in queue (#${item.queuePosition})..." else "Starting..."
        "waiting" -> if (ahead > 0) "Waiting for $ahead ${plural(ahead, "photo")} ahead..." else "Waiting..."
        "saving" -> "Finalizing..."
        else -> PROCESS_STEPS.firstOrNull { it.first == stage }?.second ?: "Working..."
    }
    val pct = item.progress
    val current = ORDER[stage] ?: -1
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(250)
            now = System.currentTimeMillis()
        }
    }
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier.fillMaxWidth().widthIn(max = 448.dp).shadow(18.dp, shape, ambientColor = C.Navy.copy(alpha = 0.10f), spotColor = C.Navy.copy(alpha = 0.16f))
            .clip(shape).background(Color.White.copy(alpha = 0.94f)).border(1.dp, C.Border, shape).padding(start = 22.dp, end = 22.dp, top = 22.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Txt(headline, size = 17.sp, weight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Txt("${pct.roundToInt()}%", size = 14.sp, color = C.MutedFg, mono = true)
            }
            BxBar((pct / 100.0).toFloat())
            Txt("${fmt1(maxOf(0.0, (now - item.startedAt) / 1000.0))}s elapsed", size = 12.sp, color = C.MutedFg, mono = true)
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            PROCESS_STEPS.forEachIndexed { i, (_, text) ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    StepDot(if (current > i) 2 else if (current == i) 1 else 0)
                    Txt(
                        text, size = 14.sp, weight = if (current == i) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (current > i) C.MutedFg else if (current == i) C.Fg else tint(C.MutedFg, 0.6f),
                    )
                }
            }
        }
        BxButton("Cancel", onCancel, full = true, variant = Btn.GhostMuted, size = BtnSize.Sm, icon = "x")
    }
}

@Composable
fun FailedCard(text: String, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier.fillMaxWidth().widthIn(max = 448.dp).shadow(18.dp, shape, ambientColor = C.Navy.copy(alpha = 0.10f), spotColor = C.Navy.copy(alpha = 0.16f))
            .clip(shape).background(Color.White.copy(alpha = 0.95f)).border(1.dp, C.Border, shape).padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        LIcon("triangle-alert", C.Rose, 24.dp)
        Txt(text, size = 14.sp, weight = FontWeight.SemiBold, align = TextAlign.Center)
        BxButton("Try again", onRetry, icon = "refresh-cw", size = BtnSize.Sm)
    }
}

/**
 * The original photo on the checkerboard (dimmed while it is being enhanced) with the "not enhanced yet" pill,
 * the progress card or the failure card over it.
 */
@Composable
fun PhotoBox(
    original: ImageBitmap?,
    ratio: Float,
    mode: String,                 // idle | busy | failed | none
    item: QueueItem,
    ahead: Int,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
) {
    val busy = mode == "busy"
    val shape = RoundedCornerShape(18.dp)
    val boxMod = if (busy || mode == "failed") Modifier.fillMaxWidth().heightIn(min = if (busy) 470.dp else 300.dp)
    else Modifier.fillMaxWidth().aspectRatio(ratio.coerceIn(0.6f, 1.8f))
    Box(boxMod.clip(shape).checkerboard().border(1.dp, C.Border, shape), contentAlignment = Alignment.Center) {
        if (original != null) {
            androidx.compose.foundation.Image(
                original, null, Modifier.fillMaxSize().alpha(if (busy) 0.4f else 1f), contentScale = ContentScale.Fit,
            )
        }
        when (mode) {
            "idle" -> Row(
                Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp).height(26.dp).clip(RoundedCornerShape(13.dp)).background(Color.White.copy(alpha = 0.9f))
                    .border(1.dp, C.Border, RoundedCornerShape(13.dp)).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                LIcon("wand-2", C.MutedFg, 14.dp)
                Txt("Not enhanced yet - press Enhance photo", size = 12.sp, weight = FontWeight.SemiBold, color = C.MutedFg, maxLines = 1)
            }
            "busy" -> ProcessingCard(item, ahead, onCancel, Modifier.padding(16.dp))
            "failed" -> FailedCard(item.error ?: "This photo was not enhanced.", onRetry, Modifier.padding(16.dp))
        }
    }
}

// -------------------------------------------------------------------------------------- analysis & result
@Composable
private fun Panel(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) =
    BxCard(radius = 14.dp, padding = 16.dp, spacing = 14.dp, content = content)

@Composable
private fun Meter(label: String, value: Double, modifier: Modifier = Modifier) {
    val v = value.coerceIn(0.0, 1.0)
    val color = if (v > 0.6) C.Rose else if (v > 0.3) C.Amber else C.Emerald
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row {
            Txt(label, size = 12.sp, color = C.MutedFg, modifier = Modifier.weight(1f), maxLines = 1)
            Txt("${(v * 100).roundToInt()}", size = 12.sp, mono = true)
        }
        BxBar(v.toFloat(), color = color, height = 6.dp, minimum = 0.04f)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AnalysisPanel(state: AnalysisState?) {
    when (state) {
        AnalysisState.Loading -> BxCard(radius = 14.dp, padding = 16.dp, spacing = 0.dp) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Spinner(16.dp, C.MutedFg)
                Txt("AI is analyzing your photo...", color = C.MutedFg)
            }
        }
        is AnalysisState.Done -> {
            val a = state.analysis
            Panel {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LIcon("brain", C.Primary, 16.dp)
                    Txt("AI analysis", size = 14.sp, weight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    BxBadge("quality ${a.quality}/100", BadgeKind.Outline, mono = true)
                }
                val texts = buildList {
                    add(a.type)
                    add("${a.width}×${a.height} · ${fmt1(a.megapixels)} MP")
                    add("${a.faces} ${plural(a.faces, "face")}")
                    a.jpegQuality?.let { add("JPEG q≈$it") }
                    if (a.grayscale) add("B&W")
                    if (a.sepia) add("Sepia")
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (t in texts) BxBadge(t, BadgeKind.Secondary)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Meter("Blur", a.blur)
                        Meter("Compression", a.compression)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Meter("Noise", a.noise)
                        Meter("Low resolution", a.lowResolution)
                    }
                }
                if (SHOW_ANALYSIS_NOTES && a.reasons.isNotEmpty()) {
                    Separator()
                    for (r in a.reasons) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                            LIcon("circle-check", C.Primary, 14.dp, Modifier.padding(top = 2.dp))
                            Txt(r, size = 12.sp, color = C.MutedFg, lineHeight = 16.sp)
                        }
                    }
                }
            }
        }
        else -> {}
    }
}

/** The lines under the analysis meters that explain what was chosen. Hidden; true shows them again. */
private const val SHOW_ANALYSIS_NOTES = false

private val STAGE_LABELS = mapOf(
    "analysis" to "Analysis", "face_detection" to "Face detection", "face_restoration" to "Face restoration",
    "upscaling" to "Upscaling", "finalizing" to "Color / sharpen", "saving" to "Saving",
)

@Composable
fun ResultDetails(info: ResultInfo) {
    val b = info.bench
    val detected = b.intOrNull("faces_detected") ?: 0
    val restored = b.intOrNull("faces_restored") ?: 0
    val faces = if (detected > 0) "$restored of $detected restored" + (b.str("face_model")?.takeIf { it.isNotEmpty() }?.let { " ($it)" } ?: "") else "none detected"
    val rows = listOf(
        Triple("gauge", "Resolution", "${b.str("input") ?: "-"} → ${b.str("output") ?: "-"}"),
        Triple("scan-face", "Faces", faces),
        Triple("timer", "Time", "${fmt1(info.seconds)} s"),
        Triple("cloud", "Where", "Boostimise server"),
    )
    Panel {
        for ((icon, key, value) in rows) {
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LIcon(icon, C.MutedFg, 16.dp, Modifier.padding(top = 2.dp))
                Txt(key, color = C.MutedFg, modifier = Modifier.width(80.dp))
                Txt(value, weight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            }
        }
        val total = if (info.seconds > 0) info.seconds else 1.0
        val secs = b.optJSONObject("seconds")
        val stages = buildList {
            if (secs != null) for (k in secs.keys()) {
                val s = secs.optDouble(k, 0.0)
                if (s > 0.01) add(k to s)
            }
        }
        if (stages.isNotEmpty()) {
            Separator()
            for ((k, s) in stages) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Txt(STAGE_LABELS[k] ?: k, size = 12.sp, color = C.MutedFg, modifier = Modifier.width(112.dp), maxLines = 1)
                    BxBar(minOf(1.0, s / total).toFloat(), Modifier.weight(1f), color = tint(C.Primary, 0.7f), height = 6.dp)
                    Txt("${fmt1(s)}s", size = 12.sp, color = C.MutedFg, mono = true, modifier = Modifier.width(48.dp), align = TextAlign.End)
                }
            }
        }
        if (info.faceRestoration.isNotEmpty()) {
            Separator()
            for (f in info.faceRestoration) {
                val fid = f.doubleOrNull("fidelity")?.let { ", fidelity ${fmt2(it)}" } ?: ""
                val blend = ((f.doubleOrNull("blend") ?: 0.0) * 100).roundToInt()
                Txt("Face ${(f.intOrNull("index") ?: 0) + 1}: ${f.str("model") ?: "-"}$fid, blend $blend%", size = 12.sp, color = C.MutedFg)
            }
        }
        if (info.warnings.isNotEmpty()) {
            Separator()
            for (w in info.warnings) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                    LIcon("triangle-alert", C.Amber600, 14.dp, Modifier.padding(top = 2.dp))
                    Txt(w, size = 12.sp, color = C.Amber600, lineHeight = 16.sp)
                }
            }
        }
        if (info.downscaled) {
            Separator()
            Txt("The comparison view is downscaled for the screen - downloads are full resolution.", size = 12.sp, color = C.MutedFg, lineHeight = 16.sp)
        }
    }
}
