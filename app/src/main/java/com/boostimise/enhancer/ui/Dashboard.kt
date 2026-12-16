package com.boostimise.enhancer.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.boostimise.enhancer.Graph
import com.boostimise.enhancer.MODE_LABEL
import com.boostimise.enhancer.Tab
import com.boostimise.enhancer.ToastKind
import com.boostimise.enhancer.core.doubleOrNull
import com.boostimise.enhancer.core.intOrNull
import com.boostimise.enhancer.core.jsonOf
import com.boostimise.enhancer.core.objOrNull
import com.boostimise.enhancer.core.objects
import com.boostimise.enhancer.core.str
import com.boostimise.enhancer.currentMonthName
import com.boostimise.enhancer.fmt1
import com.boostimise.enhancer.formatDate
import com.boostimise.enhancer.formatDay
import com.boostimise.enhancer.formatMonthYear
import com.boostimise.enhancer.formatShortDateTime
import com.boostimise.enhancer.parseIso
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

private class DashData(val stats: JSONObject, val recent: List<JSONObject>, val subs: List<JSONObject>, val profile: JSONObject?)

private suspend fun loadDashboard(graph: Graph, uid: String): DashData {
    val a = graph.account
    val stats = (a.rpc("my_enhancement_stats", jsonOf("p_days" to 30)) as? JSONObject) ?: JSONObject()
    val recent: JSONArray = a.select(
        "enhancements",
        "select=id,file_name,mode,scale,input_width,input_height,output_width,output_height,status,processing_seconds,created_at&order=created_at.desc&limit=12",
    )
    val subs: JSONArray = a.select("subscriptions", "select=id,plan_id,status,expires_at,plans(name)&order=created_at.desc&limit=5")
    val profile = a.select("profiles", "select=email,phone_e164,phone_country,created_at&id=eq.$uid").optJSONObject(0)
    return DashData(stats, recent.objects(), subs.objects(), profile)
}

private fun JSONObject.planName(): String? = objOrNull("plans")?.str("name")

private fun activeSub(subs: List<JSONObject>): JSONObject? {
    val now = System.currentTimeMillis()
    return subs.firstOrNull { s ->
        val exp = parseIso(s.str("expires_at"))
        s.str("status") == "active" && (s.str("expires_at") == null || (exp != null && exp > now))
    }
}

private fun intText(v: Int): String = String.format(Locale.US, "%,d", v)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DashboardScreen(graph: Graph) {
    val acc by graph.account.ui.collectAsStateWithLifecycle()
    val avatar by graph.account.avatar.collectAsStateWithLifecycle()
    var data by remember { mutableStateOf<DashData?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var editPhone by remember { mutableStateOf(false) }
    val uid = acc.user?.id

    // loads when the page opens, after an enhancement (the day's count changes) and when the plan changes
    LaunchedEffect(uid, acc.quota?.used, acc.plan?.id, reload) {
        if (uid == null || acc.offline) return@LaunchedEffect
        try {
            data = loadDashboard(graph, uid)
        } catch (e: Exception) {
            val status = (e as? com.boostimise.enhancer.core.HttpError)?.status ?: 1
            if (status != 0) graph.bus.toast(ToastKind.ERROR, "Dashboard: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    val user = acc.displayUser
    val d = data
    val active = d?.let { activeSub(it.subs) }
    val pending = d?.subs?.firstOrNull { it.str("status") == "pending" }
    val limit = acc.quota?.limit ?: acc.limits.user
    val stats = d?.stats

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        // greeting
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Avatar(avatar, initialsOf(user?.name, user?.email), 56.dp)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Txt("Hi, ${user?.firstName?.ifEmpty { null } ?: "there"}", size = 22.sp, weight = FontWeight.Bold, maxLines = 1)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val planName = active?.let { it.planName() ?: it.str("plan_id") } ?: acc.plan?.name
                    if (planName != null) BxBadge(planName, BadgeKind.Default, icon = "crown") else BxBadge("Free account")
                    if (limit == null) BxBadge("Unlimited daily enhancements", BadgeKind.Outline, icon = "infinity")
                    BxBadge(if (acc.offline) "Offline" else "Online", BadgeKind.Outline, icon = if (acc.offline) "wifi-off" else "radio")
                }
            }
        }
        BxButton("Enhance photos", { graph.bus.tab.value = Tab.ENHANCER }, full = true, variant = Btn.Brand, size = BtnSize.Lg, icon = "sparkles")

        // tiles
        val q = acc.quota
        val todayHint = when {
            q?.renew == true -> "Renew your subscription"
            q?.period == "subscription" -> "${q.remaining} of ${q.limit} left in your plan"
            limit == null -> "No daily limit"
            else -> "${q?.remaining ?: limit} of $limit left"
        }
        val tiles = listOf(
            Triple("Total enhanced", "image", stats?.intOrNull("total")) to "All time",
            Triple("Today", "sun", stats?.intOrNull("today")) to todayHint,
            Triple("This week", "calendar-range", stats?.intOrNull("week")) to "Since Monday",
            Triple("This month", "calendar-days", stats?.intOrNull("month")) to currentMonthName(),
        )
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (row in tiles.chunked(2)) {
                Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    for ((t, hint) in row) {
                        val (label, icon, value) = t
                        BxCard(Modifier.weight(1f).fillMaxHeight(), padding = 14.dp, spacing = 6.dp) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Txt(label, size = 14.sp, weight = FontWeight.SemiBold, color = C.MutedFg, modifier = Modifier.weight(1f), maxLines = 1)
                                LIcon(icon, C.MutedFg, 16.dp)
                            }
                            Txt(if (value == null) "—" else intText(value), size = 28.sp, weight = FontWeight.Bold)
                            Txt(hint, size = 12.sp, color = C.MutedFg)
                        }
                    }
                }
            }
        }

        // chart
        val daily = stats?.optJSONArray("daily")?.objects().orEmpty().map { (it.str("day") ?: "") to (it.intOrNull("count") ?: 0) }
        val best = daily.maxOfOrNull { it.second } ?: 0
        val empty = (stats?.intOrNull("total") ?: 0) == 0
        BxCard(padding = 16.dp, spacing = 12.dp) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Txt("Photos enhanced per day", size = 16.sp, weight = FontWeight.SemiBold)
                Txt("Last 30 days" + if (best > 0) " · best day $best" else "", color = C.MutedFg)
            }
            if (empty) {
                val shape = RoundedCornerShape(10.dp)
                Column(
                    Modifier.fillMaxWidth().height(224.dp).clip(shape).dashedBorder(C.Border, 10.dp, 1.dp).padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                ) {
                    LIcon("image", C.MutedFg, 24.dp)
                    Spacer(Modifier.height(8.dp))
                    Txt("No enhanced photos yet.", color = C.MutedFg, align = TextAlign.Center)
                    BxButton("Enhance your first photo", { graph.bus.tab.value = Tab.ENHANCER }, variant = Btn.Link, size = BtnSize.Sm)
                }
            } else {
                UsageChart(daily)
            }
        }

        // account
        BxCard(padding = 16.dp, spacing = 12.dp) {
            Txt("Account", size = 16.sp, weight = FontWeight.SemiBold)
            val prof = d?.profile
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LIcon("mail", C.MutedFg, 16.dp)
                Txt(prof?.str("email") ?: user?.email.orEmpty(), modifier = Modifier.weight(1f), maxLines = 1)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LIcon("phone", C.MutedFg, 16.dp)
                Txt(prof?.str("phone_e164") ?: "—", mono = true, modifier = Modifier.weight(1f), maxLines = 1)
                IconBtn("pencil", { editPhone = true }, size = 32.dp, iconSize = 15.dp)
            }
            val since = formatMonthYear(prof?.str("created_at"))
            if (since.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    LIcon("calendar-days", C.MutedFg, 16.dp)
                    Txt("Member since $since", color = C.MutedFg)
                }
            }
        }

        // plan
        BxCard(padding = 16.dp, spacing = 12.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Txt("Plan", size = 16.sp, weight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                BxButton(if (active != null) "Change" else "View plans", { graph.bus.tab.value = Tab.PLANS }, variant = Btn.Outline, size = BtnSize.Sm)
            }
            Txt(if (active != null) (active.planName() ?: active.str("plan_id") ?: "Plan") else "Free account", weight = FontWeight.SemiBold)
            val until = active?.str("expires_at")?.let { " Active until ${formatDate(it)}." } ?: ""
            Txt((if (limit == null) "Unlimited enhancements every day." else "$limit enhancements per day.") + until, color = C.MutedFg)
            if (pending != null) {
                val shape = RoundedCornerShape(10.dp)
                Row(
                    Modifier.fillMaxWidth().clip(shape).background(tint(C.Amber, 0.1f)).border(1.dp, tint(C.Amber, 0.3f), shape).padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LIcon("clock", C.Fg, 14.dp)
                    Txt("${pending.planName() ?: pending.str("plan_id")} requested - waiting for approval", size = 12.sp, modifier = Modifier.weight(1f))
                    BxButton("Withdraw", {
                        val id = pending.str("id") ?: return@BxButton
                        graph.scope.launch {
                            try {
                                graph.account.rpc("cancel_my_subscription_request", jsonOf("p_id" to id))
                                graph.bus.toast(ToastKind.INFO, "Request withdrawn")
                                reload++
                            } catch (e: Exception) {
                                graph.bus.toast(ToastKind.ERROR, "Could not cancel the request")
                            }
                        }
                    }, variant = Btn.Ghost, size = BtnSize.Sm)
                }
            }
        }

        // history
        BxCard(padding = 16.dp, spacing = 12.dp) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Txt("Recent enhancements", size = 16.sp, weight = FontWeight.SemiBold)
                Txt("Your latest ${d?.recent?.size ?: 0} photos", color = C.MutedFg)
            }
            val recent = d?.recent.orEmpty()
            if (recent.isEmpty()) {
                Txt("Nothing here yet.", color = C.MutedFg, align = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(vertical = 22.dp))
            } else {
                recent.forEachIndexed { i, e ->
                    if (i > 0) Separator()
                    RecentRow(e)
                }
            }
        }
    }

    if (editPhone) {
        EditPhoneDialog(graph, d?.profile?.str("phone_e164"), d?.profile?.str("phone_country"), onDismiss = { editPhone = false; reload++ })
    }
}

@Composable
private fun RecentRow(e: JSONObject) {
    val status = e.str("status") ?: ""
    var size = "-"
    val iw = e.intOrNull("input_width")
    val ih = e.intOrNull("input_height")
    val ow = e.intOrNull("output_width")
    val oh = e.intOrNull("output_height")
    if (iw != null && ih != null && iw > 0 && ih > 0) size = "$iw×$ih"
    if (ow != null && oh != null && ow > 0 && oh > 0) size += " → $ow×$oh"
    val secs = e.doubleOrNull("processing_seconds")
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Txt(e.str("file_name") ?: "Photo", weight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1)
            when (status) {
                "completed" -> BxBadge("Enhanced", BadgeKind.Success, icon = "circle-check")
                "reserved" -> BxBadge("Processing", BadgeKind.Secondary, icon = "clock")
                else -> BxBadge(if (status == "failed") "Failed" else "Cancelled", BadgeKind.Secondary, icon = "circle-x")
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Txt("${MODE_LABEL[e.str("mode") ?: ""] ?: "-"} · ${e.intOrNull("scale") ?: "-"}×", size = 13.sp)
            Txt(if (secs != null && secs > 0) "${fmt1(secs)}s" else "-", size = 12.sp, mono = true, modifier = Modifier.padding(top = 1.dp))
            Spacer(Modifier.weight(1f))
            Txt(formatShortDateTime(e.str("created_at")), size = 13.sp, color = C.MutedFg)
        }
        Txt(size, size = 12.sp, color = C.MutedFg, mono = true)
    }
}

// ------------------------------------------------------------------------------------------------ chart
@Composable
private fun UsageChart(data: List<Pair<String, Int>>) {
    var hover by remember(data) { mutableIntStateOf(-1) }
    val measurer = rememberTextMeasurer()
    val label = TextStyle(color = C.MutedFg, fontSize = 11.sp)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Txt(
            if (hover in data.indices) "${formatDay(data[hover].first)}  ·  Photos enhanced ${data[hover].second}" else "Tap a bar for the day's count",
            size = 12.sp, color = if (hover in data.indices) C.Fg else C.MutedFg, weight = if (hover in data.indices) FontWeight.SemiBold else FontWeight.Normal,
        )
        Canvas(
            Modifier.fillMaxWidth().height(224.dp).pointerInput(data) {
                detectTapGestures { o ->
                    val left = 36.dp.toPx()
                    val w = size.width - left - 4.dp.toPx()
                    val n = data.size
                    hover = if (n > 0 && o.x >= left && o.x <= left + w) ((o.x - left) / (w / n)).toInt().coerceIn(0, n - 1) else -1
                }
            },
        ) {
            val left = 36.dp.toPx()
            val plot = Size(size.width - left - 4.dp.toPx(), size.height - 8.dp.toPx() - 28.dp.toPx())
            val top0 = 8.dp.toPx()
            val topCount = max(1, data.maxOfOrNull { it.second } ?: 1)
            val step = max(1, ceil(topCount / 4.0).toInt())
            val nice = listOf(1, 2, 5, 10, 20, 25, 50, 100, 200, 250, 500, 1000, 1_000_000_000).first { it >= step }
            val ticks = (0..(ceil(topCount.toDouble() / nice).toInt() * nice) step nice).toList()
            val top = max(1, ticks.last())
            for (t in ticks) {
                val y = top0 + plot.height - plot.height * t / top
                drawLine(
                    if (t > 0) tint(C.Border, 0.5f) else C.Border, Offset(left, y), Offset(left + plot.width, y), 1.dp.toPx(),
                    pathEffect = if (t > 0) PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx())) else null,
                )
                val m = measurer.measure(t.toString(), label)
                drawText(m, topLeft = Offset(left - 6.dp.toPx() - m.size.width, y - m.size.height / 2f))
            }
            val n = data.size
            if (n == 0) return@Canvas
            val slotW = plot.width / n
            val barW = max(2.dp.toPx(), min(28.dp.toPx(), slotW - 2.dp.toPx()))
            data.forEachIndexed { i, (_, v) ->
                val cx = left + slotW * i + slotW / 2
                if (i == hover) drawRect(C.Muted.copy(alpha = 0.5f), Offset(left + slotW * i, top0), Size(slotW, plot.height))
                if (v > 0) {
                    val h = plot.height * v / top
                    val r = min(4.dp.toPx(), min(barW / 2, h))
                    val x0 = cx - barW / 2
                    val y0 = top0 + plot.height - h
                    val path = Path().apply {
                        moveTo(x0, y0 + h)
                        lineTo(x0, y0 + r)
                        quadraticTo(x0, y0, x0 + r, y0)
                        lineTo(x0 + barW - r, y0)
                        quadraticTo(x0 + barW, y0, x0 + barW, y0 + r)
                        lineTo(x0 + barW, y0 + h)
                        close()
                    }
                    drawPath(path, if (i == hover) tint(Color.White, 0.15f, C.Primary) else C.Primary)
                }
            }
            val sample = measurer.measure("Sep 30", label)
            val every = max(1, ceil((sample.size.width + 24.dp.toPx()) / slotW).toInt())
            var i = 0
            while (i < n) {
                val m = measurer.measure(formatDay(data[i].first), label)
                drawText(m, topLeft = Offset(left + slotW * i + slotW / 2 - m.size.width / 2f, top0 + plot.height + 8.dp.toPx()))
                i += every
            }
        }
    }
}
