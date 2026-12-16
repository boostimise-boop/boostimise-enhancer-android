package com.boostimise.enhancer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.boostimise.enhancer.Graph
import com.boostimise.enhancer.ToastKind
import com.boostimise.enhancer.core.Supabase
import com.boostimise.enhancer.core.arrOrNull
import com.boostimise.enhancer.core.intOrNull
import com.boostimise.enhancer.core.jsonOf
import com.boostimise.enhancer.core.objects
import com.boostimise.enhancer.core.str
import com.boostimise.enhancer.core.strings
import com.boostimise.enhancer.formatPrice
import com.boostimise.enhancer.parseIso
import kotlinx.coroutines.launch
import org.json.JSONObject

private val INTERVAL = mapOf("month" to "/ month", "year" to "/ year", "lifetime" to "one-time")

@Composable
private fun Feature(text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
        LIcon("check", C.Primary, 16.dp, Modifier.padding(top = 2.dp))
        Txt(text, modifier = Modifier.weight(1f), lineHeight = 20.sp)
    }
}

/** A plan card; the badge sits on the card's top border. */
@Composable
private fun PlanCard(badge: String?, highlight: Boolean, icon: String, title: String, sub: String, price: String, interval: String, features: List<String>, button: @Composable () -> Unit) {
    Box(Modifier.widthIn(max = 460.dp).fillMaxWidth()) {
        BxCard(Modifier.padding(top = 10.dp), padding = 22.dp, spacing = 10.dp, border = if (highlight) tint(C.Primary, 0.5f) else C.Border) {
            Spacer(Modifier.height(6.dp))
            LIcon(icon, C.Primary, 20.dp)
            Txt(title, size = 16.sp, weight = FontWeight.Bold)
            if (sub.isNotEmpty()) Txt(sub, color = C.MutedFg, lineHeight = 20.sp)
            Row(Modifier.padding(top = 8.dp, bottom = 6.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Txt(price, size = 34.sp, weight = FontWeight.Bold)
                if (interval.isNotEmpty()) Txt(interval, color = C.MutedFg, modifier = Modifier.padding(bottom = 6.dp))
            }
            for (f in features) Feature(f)
            Spacer(Modifier.height(10.dp))
            button()
        }
        if (badge != null) BxBadge(badge, BadgeKind.Default, modifier = Modifier.padding(start = 22.dp))
    }
}

@Composable
fun PlansScreen(graph: Graph) {
    val acc by graph.account.ui.collectAsStateWithLifecycle()
    var plans by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var subs by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var reload by remember { mutableIntStateOf(0) }
    var request by remember { mutableStateOf<Pair<JSONObject, String>?>(null) }
    val uid = acc.user?.id

    LaunchedEffect(uid, acc.plan?.id, reload) {
        if (uid == null || acc.offline) return@LaunchedEffect
        try {
            plans = graph.account.select(
                "plans", "select=id,name,description,price_cents,currency,billing_interval,daily_limit,features&is_active=eq.true&order=sort_order",
            ).objects()
            subs = graph.account.select("subscriptions", "select=plan_id,status,expires_at&status=in.(active,pending)").objects()
        } catch (_: Exception) {
        }
    }

    val limits = acc.limits
    val userLimit = limits.user
    val now = System.currentTimeMillis()
    fun isActive(s: JSONObject): Boolean {
        val exp = s.str("expires_at")
        val ok = exp == null || (parseIso(exp)?.let { it > now } ?: true)
        return s.str("status") == "active" && ok
    }
    val activePlan = subs.firstOrNull { isActive(it) }?.str("plan_id")
    val pendingPlan = subs.firstOrNull { it.str("status") == "pending" }?.str("plan_id")

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 32.dp, bottom = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Txt("Simple pricing", size = 34.sp, weight = FontWeight.Bold, align = TextAlign.Center)
        Txt(
            "Every Boostimise account is free with Google sign-in. Enhance " + if (userLimit == null) "without a daily limit." else "more every day with a paid plan.",
            size = 16.sp, color = C.MutedFg, align = TextAlign.Center, lineHeight = 22.sp,
        )
        Spacer(Modifier.height(6.dp))

        // the free account
        PlanCard(
            if (plans.isEmpty()) "Recommended" else null, plans.isEmpty(), "user", "Free account", "Sign in with Google", "Free", "",
            listOf(
                if (userLimit == null) "Unlimited photos every day" else "$userLimit photos per day",
                "AI Upscale 2× / 4×", "Face & photo restoration", "Daily, weekly & monthly stats", "Enhancement history",
            ),
        ) { BxButton(if (activePlan != null) "Included" else "Current plan", {}, full = true, variant = Btn.Secondary, enabled = false) }

        // paid plans (managed in the admin panel)
        plans.forEachIndexed { i, p ->
            val id = p.str("id") ?: return@forEachIndexed
            val name = p.str("name") ?: "Plan"
            val price = formatPrice(p.intOrNull("price_cents") ?: 0, p.str("currency") ?: "USD")
            val interval = INTERVAL[p.str("billing_interval")] ?: ""
            val daily = p.intOrNull("daily_limit")
            val features = buildList {
                add(if (daily == null) "Unlimited photos every day" else "$daily photos per day")
                p.arrOrNull("features")?.strings()?.let { addAll(it) }
            }
            val state = when {
                activePlan == id -> "current"
                pendingPlan == id -> "pending"
                pendingPlan != null -> "other-pending"
                else -> "available"
            }
            PlanCard(if (i == 0) "Most popular" else null, i == 0, "crown", name, p.str("description") ?: "", price, interval, features) {
                when (state) {
                    "current" -> BxButton("Current plan", {}, full = true, variant = Btn.Secondary, enabled = false)
                    "pending" -> BxButton("Requested - awaiting approval", {}, full = true, variant = Btn.Secondary, enabled = false)
                    else -> BxButton("Get $name", { request = p to "$price $interval".trim() }, full = true, enabled = state == "available")
                }
            }
        }

        Txt(
            "Daily enhancements reset every day at midnight (${limits.timezone})." +
                if (plans.isNotEmpty()) " Paid plans are activated by our team once your payment is confirmed." else "",
            size = 12.sp, color = C.MutedFg, align = TextAlign.Center, lineHeight = 16.sp,
        )
    }

    request?.let { (plan, price) ->
        RequestPlanDialog(graph, plan, price, onDismiss = { request = null }, onSent = { request = null; reload++ })
    }
}

@Composable
private fun RequestPlanDialog(graph: Graph, plan: JSONObject, price: String, onDismiss: () -> Unit, onSent: () -> Unit) {
    var note by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    BxDialog(
        onDismiss, "Request ${plan.str("name")}",
        "$price. Our team activates your plan as soon as your payment is confirmed - you'll see it on your dashboard.",
        dismissable = !busy,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Txt("Payment reference or message (optional)", weight = FontWeight.SemiBold)
            BxField(note, { if (it.length <= 500) note = it }, Modifier.fillMaxWidth(), placeholder = "e.g. transaction ID", singleLine = false, minLines = 3, enabled = !busy)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BxButton("Cancel", onDismiss, Modifier.weight(1f), variant = Btn.Outline, enabled = !busy)
            BxButton("Send request", {
                busy = true
                graph.scope.launch {
                    try {
                        graph.account.rpc("request_my_subscription", jsonOf("p_plan_id" to plan.str("id"), "p_note" to note.trim().take(500).ifEmpty { null }))
                        graph.bus.toast(ToastKind.SUCCESS, "Request sent - we'll activate your plan once payment is confirmed.")
                        onSent()
                    } catch (e: Exception) {
                        busy = false
                        graph.bus.toast(ToastKind.ERROR, Supabase.dbMessage(e, "Could not send your request"))
                    }
                }
            }, Modifier.weight(1f), loading = busy)
        }
    }
}
