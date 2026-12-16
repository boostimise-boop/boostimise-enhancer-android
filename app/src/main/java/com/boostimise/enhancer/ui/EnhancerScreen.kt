package com.boostimise.enhancer.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.boostimise.enhancer.AnalysisState
import com.boostimise.enhancer.Graph
import com.boostimise.enhancer.ItemStatus
import com.boostimise.enhancer.QueueItem
import com.boostimise.enhancer.RegionSource
import com.boostimise.enhancer.ResultInfo
import com.boostimise.enhancer.SetupState
import com.boostimise.enhancer.ToastKind
import com.boostimise.enhancer.formatBytes
import com.boostimise.enhancer.isBusy
import com.boostimise.enhancer.isFinished
import com.boostimise.enhancer.isStartable
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

private val FEATURES = listOf(
    Triple("maximize-2", "AI Upscale 2× / 4×", "AI super-resolution with seamless tiling for big photos."),
    Triple("scan-face", "Face restoration", "AI face restoration for faces that need it - identity-preserving, never over-processed."),
    Triple("history", "Photo restoration", "Blur, noise, JPEG artifacts, faded colours and low resolution fixed automatically."),
    Triple("shield-check", "Private & local", "Photos are enhanced on your own phone and never leave it."),
)
private val STEPS = listOf(
    Triple("image-up", "Upload", "Pick JPG, PNG or WEBP photos from your gallery - several at once - or share them to this app."),
    Triple("sliders-horizontal", "Pick your settings", "AI analyzes each photo and recommends denoise, sharpen and face settings."),
    Triple("download", "Compare & download", "Drag the before/after slider, zoom to 1:1, then download PNG, JPG or all as ZIP."),
)
private val MODES = listOf(
    Triple("sparkles", "Auto", "Analyze the photo and choose the pipeline automatically"),
    Triple("scan-face", "Face Enhance", "Prioritise AI face restoration"),
    Triple("history", "Photo Restore", "Old, blurry, noisy, scanned or heavily compressed photos"),
    Triple("maximize-2", "Upscale", "Pure AI super-resolution"),
)

fun Modifier.dashedBorder(color: Color, radius: Dp, width: Dp = 2.dp): Modifier = this.drawBehind {
    val w = width.toPx()
    drawRoundRect(
        color, topLeft = Offset(w / 2, w / 2), size = Size(size.width - w, size.height - w), cornerRadius = CornerRadius(radius.toPx()),
        style = Stroke(w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(w * 4, w * 3))),
    )
}

@Composable
private fun rememberPhotoPicker(graph: Graph): () -> Unit {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        if (uris.isNotEmpty()) graph.scope.launch { graph.queue.addUris(uris) }
    }
    return { launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
}

@Composable
fun EnhancerScreen(graph: Graph) {
    val setup by graph.pack.state.collectAsStateWithLifecycle()
    val items by graph.queue.items.collectAsStateWithLifecycle()
    val pick = rememberPhotoPicker(graph)
    when {
        setup !is SetupState.Ready -> SetupScreen(graph, setup)
        items.isEmpty() -> Landing(graph, pick)
        else -> Workspace(graph, items, pick)
    }
}

// ------------------------------------------------------------------------------------------------- setup
private fun mb(n: Long): String = String.format(java.util.Locale.US, "%,d MB", Math.round(n / 1e6))

private fun eta(seconds: Double?): String = when {
    seconds == null || seconds.isNaN() || seconds.isInfinite() -> ""
    seconds < 60 -> " · less than a minute left"
    seconds < 3600 -> " · about ${(seconds / 60).roundToInt()} min left"
    else -> " · about ${String.format(java.util.Locale.US, "%.1f", seconds / 3600)} h left"
}

@Composable
private fun SetupScreen(graph: Graph, st: SetupState) {
    var spin = false
    var warn = false
    var bar: Float? = null
    var title = "Getting the enhancer ready…"
    var step = "Setting up this tool."
    var note = "One-time setup. Your photos stay on this phone."
    var button: String? = null
    var action: () -> Unit = {}
    var pause = false
    when (st) {
        is SetupState.Downloading -> if (st.verifying) {
            spin = true; title = "Checking the necessary files…"; step = "Almost done."
        } else {
            val pct = if (st.total > 0) (st.done * 100 / st.total).toInt() else 0
            val left = if (st.bytesPerSecond > 1) (st.total - st.done) / st.bytesPerSecond else null
            title = "Installing the necessary files"
            step = "$pct% · ${mb(st.done)} of ${mb(st.total)}${eta(left)}"
            bar = if (st.total > 0) st.done.toFloat() / st.total else 0f
            note += " Keep the internet on; it continues where it stopped if it is interrupted."
            pause = true
        }
        is SetupState.NeedsDownload -> {
            title = "Download the necessary files"
            step = "A one-time download of about ${mb(st.bytes)} makes the enhancer ready." +
                if (st.metered) " You are on mobile data - connect to Wi-Fi to save your data plan." else ""
            button = "Download"
            action = { graph.pack.start() }
        }
        is SetupState.Preparing -> {
            spin = true
            step = if (st.step == 0) "Starting the enhancer…" else "Preparing the necessary files for this tool (${st.step} of ${st.total})…"
        }
        is SetupState.Failed -> {
            warn = true; title = "The necessary files could not be installed"; step = st.message
            button = "Try again"; action = { graph.pack.start() }
        }
        else -> spin = true
    }
    val barValue = bar
    val buttonLabel = button
    val noteShown = !warn && button == null || bar != null
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), contentAlignment = Alignment.Center) {
        BxCard(Modifier.widthIn(max = 560.dp).fillMaxWidth(), radius = 22.dp, padding = 28.dp, spacing = 14.dp, shadow = true) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (spin) Spinner(30.dp, C.Primary) else LIcon(if (warn) "triangle-alert" else "download", if (warn) C.Amber600 else C.Primary, 34.dp)
                Txt(title, size = 20.sp, weight = FontWeight.Bold, align = TextAlign.Center)
                Txt(step, size = 13.sp, color = C.MutedFg, align = TextAlign.Center, lineHeight = 18.sp)
                if (barValue != null) BxBar(barValue, height = 8.dp)
                if (noteShown) Txt(note, size = 12.sp, color = C.MutedFg, align = TextAlign.Center, lineHeight = 16.sp)
                if (buttonLabel != null) BxButton(buttonLabel, action, size = BtnSize.Lg)
                if (pause) BxButton("Pause", { graph.pack.pause() }, variant = Btn.GhostMuted, size = BtnSize.Sm)
            }
        }
    }
}

// ----------------------------------------------------------------------------------------------- landing
@Composable
private fun EnginePanel(modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier.fillMaxWidth().clip(shape).background(C.Card).border(1.dp, C.Border, shape).padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top,
    ) {
        LIcon("zap", C.Emerald, 16.dp, Modifier.padding(top = 1.dp))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Txt("Enhancer ready", size = 13.sp, weight = FontWeight.SemiBold)
            Txt("photos stay on this phone", size = 12.sp, color = C.MutedFg)
        }
    }
}

@Composable
private fun FeatureCard(icon: String, title: String, text: String, modifier: Modifier = Modifier) {
    BxCard(modifier, padding = 18.dp, spacing = 6.dp) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(14.dp)).background(tint(C.Primary, 0.1f)), contentAlignment = Alignment.Center) {
            LIcon(icon, C.Primary, 20.dp)
        }
        Spacer(Modifier.height(4.dp))
        Txt(title, weight = FontWeight.Bold)
        Txt(text, color = C.MutedFg, lineHeight = 20.sp)
    }
}

@Composable
private fun <T> Grid(cols: Int, data: List<T>, item: @Composable (T, Modifier) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        for (row in data.chunked(cols)) {
            Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                for (d in row) item(d, Modifier.weight(1f).fillMaxHeight())
                repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun Landing(graph: Graph, pick: () -> Unit) {
    val acc by graph.account.ui.collectAsStateWithLifecycle()
    val cols = if (LocalConfiguration.current.screenWidthDp >= 600) 2 else 1
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 36.dp)) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Txt("AI PHOTO ENHANCER", size = 32.sp, weight = FontWeight.ExtraBold, align = TextAlign.Center, letterSpacing = (-0.6).sp, lineHeight = 38.sp)
            Spacer(Modifier.height(12.dp))
            Txt("Enhance and upscale your photos with AI", size = 17.sp, color = C.MutedFg, align = TextAlign.Center)
            Spacer(Modifier.height(26.dp))
            val shape = RoundedCornerShape(22.dp)
            Box(Modifier.widthIn(max = 672.dp).fillMaxWidth().clip(shape).background(tint(C.Card, 0.4f)).border(1.dp, C.Border, shape).padding(12.dp)) {
                Dropzone(graph, pick)
            }
            Spacer(Modifier.height(14.dp))
            EnginePanel(Modifier.widthIn(max = 672.dp))
            Spacer(Modifier.height(18.dp))
            val user = acc.displayUser
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                LIcon("check", C.Emerald, 16.dp)
                Txt("Signed in as ${user?.name ?: user?.email.orEmpty()}", size = 14.sp, color = C.MutedFg, maxLines = 1, modifier = Modifier.weight(1f, fill = false))
            }
            Spacer(Modifier.height(8.dp))
            QuotaPill(acc.quota)
        }
        Spacer(Modifier.height(48.dp))
        Column(Modifier.padding(horizontal = 16.dp)) {
            Grid(cols, FEATURES) { (icon, title, text), m -> FeatureCard(icon, title, text, m) }
        }
        Spacer(Modifier.height(48.dp))
        Column(
            Modifier.fillMaxWidth().background(tint(C.Muted, 0.3f)).padding(vertical = 40.dp, horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Txt("How it works", size = 24.sp, weight = FontWeight.Bold, align = TextAlign.Center)
            Txt("Pick your settings, then press Enhance photo. Change them and press it again to re-run.", size = 15.sp, color = C.MutedFg, align = TextAlign.Center)
            Spacer(Modifier.height(16.dp))
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                STEPS.forEachIndexed { i, (icon, title, text) ->
                    BxCard(Modifier.widthIn(max = 520.dp).fillMaxWidth(), padding = 20.dp, spacing = 6.dp, bg = C.Bg) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            LIcon(icon, C.Primary, 24.dp)
                            Spacer(Modifier.weight(1f))
                            Txt("0${i + 1}", size = 12.sp, color = C.MutedFg, mono = true)
                        }
                        Spacer(Modifier.height(4.dp))
                        Txt(title, size = 16.sp, weight = FontWeight.Bold)
                        Txt(text, color = C.MutedFg, lineHeight = 20.sp)
                    }
                }
            }
        }
        Spacer(Modifier.height(44.dp))
        Column(Modifier.padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Txt("Four ways to enhance", size = 24.sp, weight = FontWeight.Bold, align = TextAlign.Center)
            Txt("Every mode can be fine-tuned: strength, denoise, sharpen, face model and fidelity, colour.", size = 15.sp, color = C.MutedFg, align = TextAlign.Center)
            Spacer(Modifier.height(16.dp))
            Grid(cols, MODES) { (icon, title, text), m ->
                BxCard(m, padding = 18.dp, spacing = 0.dp, bg = C.Bg) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                        LIcon(icon, C.Primary, 20.dp, Modifier.padding(top = 1.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Txt(title, weight = FontWeight.Bold)
                            Txt(text, color = C.MutedFg, lineHeight = 20.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Dropzone(graph: Graph, pick: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(C.Card).dashedBorder(C.Border, 18.dp).clickable(onClick = pick).padding(horizontal = 20.dp, vertical = 44.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(Modifier.size(64.dp).clip(RoundedCornerShape(18.dp)).background(tint(C.Primary, 0.1f)), contentAlignment = Alignment.Center) {
            LIcon("image-up", C.Primary, 32.dp)
        }
        Txt("Add your photos", size = 18.sp, weight = FontWeight.Bold, align = TextAlign.Center)
        BxButton("Upload Images", pick, icon = "upload", size = BtnSize.Lg)
        Txt(
            "Supported: JPG / JPEG / PNG / WEBP · up to ${com.boostimise.enhancer.MAX_UPLOAD_MB.toInt()} MB each · select several at once · or share photos to this app",
            size = 12.sp, color = C.MutedFg, align = TextAlign.Center, lineHeight = 16.sp,
        )
    }
}

// ---------------------------------------------------------------------------------------------- strip
@Composable
private fun Thumb(item: QueueItem, bmp: ImageBitmap?, selected: Boolean, onSelect: () -> Unit, onRemove: () -> Unit) {
    val tile = RoundedCornerShape(10.dp)
    Box(Modifier.size(86.dp), contentAlignment = Alignment.Center) {
        if (selected) Box(Modifier.size(80.dp).border(2.dp, C.Primary, RoundedCornerShape(13.dp)))
        Box(Modifier.size(72.dp).clip(tile).background(C.Muted).clickable(onClick = onSelect)) {
            if (bmp != null) Image(bmp, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            when (item.status) {
                ItemStatus.WAITING -> Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)), contentAlignment = Alignment.Center) {
                    LIcon("clock", Color.White.copy(alpha = 0.85f), 20.dp)
                }
                ItemStatus.UPLOADING, ItemStatus.QUEUED, ItemStatus.PROCESSING -> {
                    val frac = if (item.status == ItemStatus.PROCESSING) (item.progress / 100.0).coerceIn(0.0, 1.0) else 0.02
                    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)), contentAlignment = Alignment.Center) {
                        Canvas(Modifier.size(32.dp)) {
                            val sw = 3.dp.toPx()
                            val inset = sw / 2
                            val s = Size(size.width - sw, size.height - sw)
                            drawArc(Color.White.copy(alpha = 0.25f), 0f, 360f, false, Offset(inset, inset), s, style = Stroke(sw))
                            drawArc(Color.White, -90f, 360f * maxOf(0.03, frac).toFloat(), false, Offset(inset, inset), s, style = Stroke(sw, cap = StrokeCap.Round))
                        }
                        Txt(if (item.status == ItemStatus.QUEUED) "..." else "${(frac * 100).roundToInt()}", size = 9.sp, weight = FontWeight.Bold, color = Color.White)
                    }
                }
                ItemStatus.FAILED, ItemStatus.CANCELLED -> Box(Modifier.fillMaxSize().background(Color(0x994D0218)), contentAlignment = Alignment.Center) {
                    LIcon("triangle-alert", Color(0xFFFFE4E6), 20.dp)
                }
                else -> {}
            }
            if (item.status == ItemStatus.DONE) {
                Box(Modifier.align(Alignment.BottomEnd).padding(4.dp).size(20.dp).clip(CircleShape).background(C.Emerald), contentAlignment = Alignment.Center) {
                    LIcon("check", Color.White, 12.dp, strokeWidth = 3f)
                }
            }
        }
        Box(
            Modifier.align(Alignment.TopEnd).size(24.dp).clip(CircleShape).background(Color.White).border(1.dp, C.Border, CircleShape).clickable(onClick = onRemove),
            contentAlignment = Alignment.Center,
        ) { LIcon("x", C.MutedFg, 12.dp) }
    }
}

@Composable
private fun AddTile(onClick: () -> Unit) {
    Box(Modifier.size(86.dp), contentAlignment = Alignment.Center) {
        Column(
            Modifier.size(72.dp).clip(RoundedCornerShape(10.dp)).dashedBorder(C.Border, 10.dp).clickable(onClick = onClick),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
        ) {
            LIcon("plus", C.MutedFg, 20.dp)
            Txt("Add", size = 12.sp, weight = FontWeight.SemiBold, color = C.MutedFg)
        }
    }
}

// ------------------------------------------------------------------------------------------- workspace
/** The enhanced photo's picture for the comparison (at most 2048 px) and the file it was made from. */
private class Preview(val loaded: Boolean, val image: ImageBitmap?, val file: File?)

private fun downloadName(original: String, ext: String): String = "${original.substringBeforeLast('.', original)}_enhanced.$ext"

private suspend fun saveResult(graph: Graph, item: QueueItem, kind: String): String {
    val jobId = item.jobId ?: throw IOException("The enhanced photo is not available any more.")
    if (kind == "png") graph.engine.waitPng(jobId)
    val path = graph.engine.resultFile(jobId, kind)
    if (path.isEmpty()) throw IOException("The ${kind.uppercase()} file is not ready yet.")
    val name = downloadName(item.name, kind)
    graph.photos.saveImage(File(path), name, if (kind == "png") "image/png" else "image/jpeg")
    return name
}

private suspend fun saveZip(graph: Graph, done: List<QueueItem>, fmt: String): String {
    val entries = mutableListOf<Pair<String, File>>()
    for (it in done) {
        val jobId = it.jobId ?: continue
        if (fmt == "png") graph.engine.waitPng(jobId)
        val path = graph.engine.resultFile(jobId, fmt)
        if (path.isNotEmpty()) entries += downloadName(it.name, fmt) to File(path)
    }
    if (entries.isEmpty()) throw IOException("The enhanced photos are not available any more.")
    val name = "enhanced_photos_${entries.size}_$fmt.zip"
    graph.photos.saveZip(entries, name)
    return name
}

@Composable
private fun Workspace(graph: Graph, items: List<QueueItem>, pick: () -> Unit) {
    val ctx = LocalContext.current
    val selectedId by graph.queue.selectedId.collectAsStateWithLifecycle()
    val thumbs by graph.queue.thumbs.collectAsStateWithLifecycle()
    val analyses by graph.queue.analyses.collectAsStateWithLifecycle()
    val settings by graph.queue.settings.collectAsStateWithLifecycle()
    val applyAll by graph.queue.applyAll.collectAsStateWithLifecycle()
    val sel = items.firstOrNull { it.id == selectedId } ?: items.first()

    LaunchedEffect(sel.id, settings.scale, sel.status.isFinished) {
        if (!sel.status.isFinished) graph.queue.ensureAnalysis(sel, settings.scale)
    }
    val aKey = "${sel.id}:${settings.scale}"
    val aState = analyses[aKey]
    val analysis = (aState as? AnalysisState.Done)?.analysis

    val original by produceState<ImageBitmap?>(null, sel.id) {
        value = null
        value = graph.photos.display(File(sel.file))
    }
    val doneJob = if (sel.status == ItemStatus.DONE && sel.job?.has("result") == true) sel.job else null
    val jobId = doneJob?.optString("job_id")
    val preview by produceState(Preview(false, null, null), jobId) {
        value = Preview(false, null, null)
        if (jobId != null) {
            val p = graph.engine.resultFile(jobId, "preview")
            val f = if (p.isNotEmpty()) File(p) else null
            value = Preview(true, f?.let { graph.photos.display(it) }, f)
        }
    }
    LaunchedEffect(preview.loaded, preview.image, jobId) {
        if (jobId != null && preview.loaded && preview.image == null) graph.bus.toast(ToastKind.ERROR, "The enhanced photo could not be loaded")
    }
    // zooming in reads the part on screen from the files at full detail
    val beforeSource = remember(sel.file) { RegionSource(File(sel.file)) }
    DisposableEffect(beforeSource) { onDispose { beforeSource.close() } }
    val afterSource = remember(preview.file) { preview.file?.let { RegionSource(it) } }
    DisposableEffect(afterSource) { onDispose { afterSource?.close() } }

    // downloads
    var busyKey by remember { mutableStateOf<String?>(null) }
    fun save(key: String, work: suspend () -> String) {
        if (busyKey != null) return
        busyKey = key
        graph.scope.launch {
            try {
                val name = work()
                graph.bus.toast(ToastKind.SUCCESS, "Saved $name")
            } catch (e: Exception) {
                graph.bus.toast(ToastKind.ERROR, "Download failed: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                busyKey = null
            }
        }
    }
    fun share() {
        if (busyKey != null) return
        busyKey = "share"
        graph.scope.launch {
            try {
                val id = sel.jobId ?: throw IOException("The enhanced photo is not available any more.")
                val path = graph.engine.resultFile(id, "jpg")
                if (path.isEmpty()) throw IOException("The photo is not ready yet.")
                val uri = graph.photos.shareUri(File(path), downloadName(sel.name, "jpg"))
                val send = Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                ctx.startActivity(Intent.createChooser(send, "Share enhanced photo").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Exception) {
                graph.bus.toast(ToastKind.ERROR, "Could not share: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                busyKey = null
            }
        }
    }

    // enhancing
    fun doEnhance(ids: Set<String>?) {
        val acc = graph.account.ui.value
        val p = acc.profile
        if (acc.user != null && p != null && !p.onboarded) { graph.account.refresh(); return }           // the mobile-number step comes first
        if (p?.blocked == true) { graph.bus.showLimit("blocked"); return }
        if (acc.quota?.remaining == 0) { graph.bus.showLimit("limit"); return }
        graph.queue.enhance(settings, ids ?: if (applyAll) null else setOf(sel.id))
    }
    var pendingEnhance by remember { mutableStateOf<Set<String>?>(null) }
    var hasPending by remember { mutableStateOf(false) }
    val notif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
        hasPending = false
        doEnhance(pendingEnhance)
    }
    fun enhance(ids: Set<String>?) {
        val need = Build.VERSION.SDK_INT >= 33 && !graph.prefs.getBoolean("asked_notifications") &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (need) {
            graph.prefs.putBoolean("asked_notifications", true)     // so progress can show in the notification while the app is in the background
            pendingEnhance = ids
            hasPending = true
            notif.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            doEnhance(ids)
        }
    }

    val startable = items.count { it.status.isStartable }
    val multi = items.size > 1
    val selBusy = sel.status.isBusy
    val doneCount = items.count { it.status == ItemStatus.DONE }
    val failedCount = items.count { it.status == ItemStatus.FAILED }
    val allDone = items.filter { it.status == ItemStatus.DONE && it.jobId != null }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // header
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BxButton(if (multi) "Clear all" else "New image", { graph.queue.clear() }, variant = Btn.Ghost, size = BtnSize.Sm, icon = "arrow-left")
            Spacer(Modifier.weight(1f))
            if (multi) Txt("$doneCount of ${items.size} enhanced" + if (failedCount > 0) " · $failedCount failed" else "", size = 12.sp, color = C.MutedFg, maxLines = 1)
        }
        if (multi && allDone.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (fmt in listOf("jpg", "png")) {
                    BxButton(
                        if (busyKey == "zip-$fmt") "Saving…" else "All as ${fmt.uppercase()} (.zip)", { save("zip-$fmt") { saveZip(graph, allDone, fmt) } },
                        Modifier.weight(1f), variant = Btn.Outline, size = BtnSize.Sm, icon = "file-archive", loading = busyKey == "zip-$fmt", enabled = busyKey == null,
                    )
                }
            }
        }
        // photos
        LazyRow(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            items(items, key = { it.id }) { it ->
                Thumb(it, thumbs[it.id], it.id == sel.id, { graph.queue.select(it.id) }, { graph.queue.remove(it.id) })
            }
            item { AddTile(pick) }
        }
        val dims = if (sel.width > 0) "${sel.width}×${sel.height} · " else ""
        Txt("${sel.name} · $dims${formatBytes(sel.size)}", size = 12.sp, color = C.MutedFg, mono = true, maxLines = 1)

        // the picture
        if (doneJob != null) {
            val info = remember(jobId) { ResultInfo(doneJob) }
            val state = remember(jobId) { CompareState(maxOf(1, info.width), maxOf(1, info.height)) }
            val after = preview.image ?: if (preview.loaded) original else null
            CompareView(state, original, after, beforeSource = beforeSource, afterSource = afterSource)
            CompareToolbar(state)
            val sizes = info.result.optJSONObject("file_sizes")
            val pngPending = doneJob.has("png_ready") && !doneJob.optBoolean("png_ready")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (kind in listOf("png", "jpg")) {
                    val size = sizes?.optLong(kind, 0L)?.takeIf { it > 0 }
                    val label = if (busyKey == kind) "Saving…" else "Download ${kind.uppercase()}" + (size?.let { "  (${formatBytes(it)})" } ?: "")
                    BxButton(
                        label, { save(kind) { saveResult(graph, sel, kind) } }, Modifier.weight(1f),
                        variant = if (kind == "png") Btn.Default else Btn.Outline, size = BtnSize.Xl, icon = "download",
                        loading = busyKey == kind || (kind == "png" && pngPending), enabled = busyKey == null,
                    )
                }
            }
            BxButton("Share", { share() }, full = true, variant = Btn.Outline, size = BtnSize.Md, icon = "share-2", loading = busyKey == "share", enabled = busyKey == null)
            Txt("Saves to Pictures/Boostimise", size = 12.sp, color = C.MutedFg, align = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            ResultDetails(info)
        } else {
            val mode = when {
                selBusy -> "busy"
                sel.status == ItemStatus.FAILED || sel.status == ItemStatus.CANCELLED -> "failed"
                sel.status == ItemStatus.IDLE -> "idle"
                else -> "none"
            }
            PhotoBox(
                original, if (sel.height > 0) sel.width.toFloat() / sel.height else 1f, mode, sel, aheadOf(items, sel),
                onCancel = { graph.queue.remove(sel.id) }, onRetry = { enhance(setOf(sel.id)) },
            )
            AnalysisPanel(aState)
        }

        EnginePanel()
        BxCard(padding = 18.dp, spacing = 0.dp) {
            EnhancementControls(
                s = settings, analysis = analysis, inputSize = if (sel.width > 0) sel.width to sel.height else null,
                maxScale = analysis?.maxScale ?: 4, disabled = false,
                busy = hasPending || (if (applyAll) startable == 0 else selBusy), applyAll = applyAll, photoCount = items.size,
                enhanceCount = if (applyAll) startable else 1,
                onSettings = { graph.queue.setSettings(it) }, onApplyAll = { graph.queue.setApplyAll(it) }, onEnhance = { enhance(null) },
            )
        }
        Txt(
            "Pick your settings, then press Enhance photo. You can change them and press it again to re-run.",
            size = 12.sp, color = C.MutedFg, lineHeight = 16.sp,
        )
    }
}
