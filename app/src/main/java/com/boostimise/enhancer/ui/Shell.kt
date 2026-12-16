package com.boostimise.enhancer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.boostimise.enhancer.Graph
import com.boostimise.enhancer.ItemStatus
import com.boostimise.enhancer.Quota
import com.boostimise.enhancer.R
import com.boostimise.enhancer.Tab
import com.boostimise.enhancer.ToastKind
import com.boostimise.enhancer.isBusy

fun initialsOf(name: String?, email: String?): String {
    val parts = (name ?: "").trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    return when {
        parts.size >= 2 -> "${parts.first().first()}${parts.last().first()}"
        parts.size == 1 -> parts[0].take(2)
        !email.isNullOrEmpty() -> email.take(1)
        else -> "?"
    }
}

/** "Unlimited" for unlimited accounts, "3 of 20 left today" otherwise; nothing without a quota. */
@Composable
fun QuotaPill(q: Quota?, modifier: Modifier = Modifier) {
    if (q == null) return
    val unlimited = q.remaining == null
    val empty = q.remaining == 0
    val text = when {
        unlimited -> "Unlimited"
        q.renew -> "Renew subscription"
        q.kind == "guest" -> "${q.remaining} of ${q.limit} free left today"
        else -> "${q.remaining} of ${q.limit} ${q.leftLabel}"
    }
    val bg: Color
    val border: Color
    val fg: Color
    when {
        unlimited -> { bg = tint(C.Primary, 0.1f); border = tint(C.Primary, 0.3f); fg = C.Primary }
        empty -> { bg = tint(C.Destructive, 0.1f); border = tint(C.Destructive, 0.3f); fg = C.Destructive }
        else -> { bg = C.Card; border = C.Border; fg = C.Fg }
    }
    val shape = RoundedCornerShape(13.dp)
    Row(
        modifier.height(26.dp).clip(shape).background(bg).border(1.dp, border, shape).padding(start = 9.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LIcon(if (unlimited) "infinity" else "zap", fg, 14.dp)
        Spacer(Modifier.width(6.dp))
        Txt(text, size = 12.sp, weight = FontWeight.SemiBold, color = fg, maxLines = 1)
    }
}

@Composable
fun Shell(graph: Graph, openLink: (String) -> Unit) {
    val tab by graph.bus.tab.collectAsStateWithLifecycle()
    val details by graph.bus.details.collectAsStateWithLifecycle()
    val work by graph.work.collectAsStateWithLifecycle()
    val items by graph.queue.items.collectAsStateWithLifecycle()
    var askSignOut by remember { mutableStateOf(false) }

    BackHandler(enabled = details) { graph.bus.details.value = false }
    BackHandler(enabled = !details && tab != Tab.ENHANCER) { graph.bus.tab.value = Tab.ENHANCER }

    val signOut = {
        if (items.any { it.status.isBusy }) {
            askSignOut = true
        } else {
            graph.account.signOut()
            graph.bus.toast(ToastKind.INFO, "Signed out")
        }
    }

    val newer by graph.guard.newer.collectAsStateWithLifecycle()

    Column(Modifier.fillMaxSize()) {
        TopBar(graph, signOut)
        Separator()
        newer?.let { n ->
            Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                UpdateButton(graph, n.url, openLink, "Version ${n.version} is available - update now")
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (tab) {
                Tab.ENHANCER -> EnhancerScreen(graph)
                Tab.DASHBOARD -> DashboardScreen(graph)
                Tab.PLANS -> PlansScreen(graph)
            }
            if (details) DetailsScreen(graph)
        }
        BottomNav(tab, work.active && items.any { it.status != ItemStatus.IDLE && it.status.isBusy }) {
            graph.bus.details.value = false
            graph.bus.tab.value = it
        }
    }

    if (askSignOut) {
        BxDialog({ askSignOut = false }, "Sign out", "Photo Enhancer is still working.\n\nStop and sign out anyway?") {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BxButton("Cancel", { askSignOut = false }, Modifier.weight(1f), variant = Btn.Outline)
                BxButton("Stop and sign out", {
                    askSignOut = false
                    graph.account.signOut()
                    graph.bus.toast(ToastKind.INFO, "Signed out")
                }, Modifier.weight(1f), variant = Btn.Destructive)
            }
        }
    }
}

// --------------------------------------------------------------------------------------------- top bar
@Composable
private fun TopBar(graph: Graph, onSignOut: () -> Unit) {
    val acc by graph.account.ui.collectAsStateWithLifecycle()
    val avatar by graph.account.avatar.collectAsStateWithLifecycle()
    var menu by remember { mutableStateOf(false) }
    val user = acc.displayUser

    BoxWithConstraints(Modifier.fillMaxWidth().height(56.dp)) {
        val showName = maxWidth >= 400.dp
        Row(Modifier.fillMaxSize().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(R.drawable.bx_mark), null, Modifier.height(30.dp), contentScale = ContentScale.Fit)
            if (showName) {
                Spacer(Modifier.width(8.dp))
                Wordmark(20.sp)
            }
            Spacer(Modifier.weight(1f))
            if (acc.offline) {
                LIcon("wifi-off", C.MutedFg, 16.dp)
                Spacer(Modifier.width(8.dp))
            }
            QuotaPill(acc.quota)
            Spacer(Modifier.width(10.dp))
            Box {
                Avatar(avatar, initialsOf(user?.name, user?.email), 34.dp, Modifier.clickable { menu = true })
                DropdownMenu(menu, { menu = false }, modifier = Modifier.background(Color.White).widthIn(min = 244.dp)) {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Txt(user?.name ?: "Your account", size = 14.sp, weight = FontWeight.SemiBold, maxLines = 1)
                        Txt(user?.email.orEmpty(), size = 12.sp, color = C.MutedFg, maxLines = 1)
                        Spacer(Modifier.height(4.dp))
                        val plan = acc.plan
                        if (plan?.name != null) BxBadge(plan.name, BadgeKind.Default, icon = "crown") else BxBadge("Free account")
                    }
                    Separator(Modifier.padding(vertical = 4.dp))
                    MenuRow("sparkles", "Enhance photos") { menu = false; graph.bus.details.value = false; graph.bus.tab.value = Tab.ENHANCER }
                    MenuRow("layout-dashboard", "Dashboard") { menu = false; graph.bus.details.value = false; graph.bus.tab.value = Tab.DASHBOARD }
                    MenuRow("crown", "Plans") { menu = false; graph.bus.details.value = false; graph.bus.tab.value = Tab.PLANS }
                    MenuRow("terminal", "Details") { menu = false; graph.bus.details.value = true }
                    Separator(Modifier.padding(vertical = 4.dp))
                    MenuRow("log-out", "Sign out", destructive = true) { menu = false; onSignOut() }
                }
            }
        }
    }
}

@Composable
private fun MenuRow(icon: String, text: String, destructive: Boolean = false, onClick: () -> Unit) {
    val color = if (destructive) C.Destructive else C.Fg
    DropdownMenuItem(
        text = { Txt(text, size = 14.sp, color = color) },
        onClick = onClick,
        leadingIcon = { LIcon(icon, color, 16.dp) },
    )
}

// ------------------------------------------------------------------------------------------- bottom nav
@Composable
private fun BottomNav(tab: Tab, busy: Boolean, onTab: (Tab) -> Unit) {
    Column(Modifier.background(Color.White)) {
        Separator()
        Row(Modifier.fillMaxWidth().height(62.dp)) {
            NavItem("sparkles", "Enhancer", tab == Tab.ENHANCER, busy, Modifier.weight(1f)) { onTab(Tab.ENHANCER) }
            NavItem("layout-dashboard", "Dashboard", tab == Tab.DASHBOARD, false, Modifier.weight(1f)) { onTab(Tab.DASHBOARD) }
            NavItem("crown", "Plans", tab == Tab.PLANS, false, Modifier.weight(1f)) { onTab(Tab.PLANS) }
        }
    }
}

@Composable
private fun NavItem(icon: String, label: String, selected: Boolean, busy: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val color = if (selected) C.Primary else C.MutedFg
    Column(
        modifier.fillMaxHeight().clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier.width(56.dp).height(30.dp).clip(RoundedCornerShape(15.dp)).background(if (selected) tint(C.Primary, 0.1f) else Color.Transparent),
            contentAlignment = Alignment.Center,
        ) {
            LIcon(icon, color, 20.dp)
            if (busy) Box(Modifier.align(Alignment.TopEnd).padding(top = 3.dp, end = 12.dp).size(8.dp).clip(CircleShape).background(C.Emerald).border(1.5.dp, Color.White, CircleShape))
        }
        Spacer(Modifier.height(2.dp))
        Txt(label, size = 11.sp, weight = if (selected) FontWeight.Bold else FontWeight.Medium, color = color, maxLines = 1)
    }
}
