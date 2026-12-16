package com.boostimise.enhancer.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.boostimise.enhancer.BuildConfig
import com.boostimise.enhancer.Device
import com.boostimise.enhancer.Graph
import com.boostimise.enhancer.ToastKind

/** What the app and the enhancer are doing (for support): versions, this phone, the enhancer's state and its log. */
private suspend fun buildDetails(graph: Graph, ctx: android.content.Context): String {
    val sb = StringBuilder()
    sb.append("Boostimise Enhancer ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n")
    sb.append("Phone: ${Device.label()} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Device.totalRamMb(ctx)} MB memory · ${Device.bigCores()} fast cores\n")
    sb.append("Setup: ${graph.pack.state.value}\n")
    val cfg = Device.engineConfig(ctx)
    sb.append("Settings: ${cfg}\n\n")
    val d = graph.engine.details()
    if (d.length() == 0) {
        sb.append("The enhancer is not running.\n")
    } else {
        for (k in d.keys()) sb.append("$k: ${d.opt(k)}\n")
    }
    val log = graph.engine.logTail(5000)
    if (log.isNotEmpty()) sb.append("\n--- log ---\n").append(log)
    return sb.toString()
}

@Composable
fun DetailsScreen(graph: Graph) {
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var text by remember { mutableStateOf("Loading…") }
    var tick by remember { mutableIntStateOf(0) }
    val setup by graph.pack.state.collectAsStateWithLifecycle()
    LaunchedEffect(tick, setup) {
        text = try { buildDetails(graph, ctx) } catch (e: Exception) { "Could not read the details: ${e.message}" }
    }
    Column(Modifier.fillMaxSize().background(C.Bg)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            IconBtn("arrow-left", { graph.bus.details.value = false }, tint = C.Fg)
            Txt("Details", size = 18.sp, weight = FontWeight.Bold, modifier = Modifier.weight(1f))
            BxButton("Refresh", { tick++ }, variant = Btn.Outline, size = BtnSize.Sm, icon = "refresh-cw")
            BxButton("Copy", {
                clipboard.setText(AnnotatedString(text))
                graph.bus.toast(ToastKind.INFO, "Details copied")
            }, variant = Btn.Outline, size = BtnSize.Sm, icon = "copy")
        }
        Separator()
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp)) {
            Txt(text, size = 12.sp, mono = true, lineHeight = 17.sp)
        }
    }
}
