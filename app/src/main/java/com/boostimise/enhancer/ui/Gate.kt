package com.boostimise.enhancer.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.boostimise.enhancer.AccountState
import com.boostimise.enhancer.Graph
import com.boostimise.enhancer.R
import com.boostimise.enhancer.ToastKind
import com.boostimise.enhancer.UpdateState
import com.boostimise.enhancer.core.Supabase

/** The page every screen of the gate sits on: scrolls, centred, narrow. */
@Composable
private fun GatePage(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 32.dp).widthIn(max = 384.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            content()
        }
    }
}

@Composable
fun LoadingScreen() {
    Centered {
        Image(painterResource(R.drawable.bx_mark), null, Modifier.height(64.dp), contentScale = ContentScale.Fit)
        Spacer(Modifier.height(20.dp))
        Spinner(22.dp, C.Primary)
    }
}

@Composable
private fun FullLogo() {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        Image(painterResource(R.drawable.bx_logo_full), null, Modifier.height(96.dp), contentScale = ContentScale.Fit)
    }
}

@Composable
private fun Alert(text: String) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape).background(tint(C.Destructive, 0.06f)).border(1.dp, tint(C.Destructive, 0.3f), shape).padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        LIcon("circle-alert", C.Destructive, 16.dp, Modifier.padding(top = 2.dp))
        Txt(text, size = 14.sp, color = C.Destructive, modifier = Modifier.weight(1f))
    }
}

@Composable
fun SignInScreen(graph: Graph, openLink: (String) -> Unit) {
    val acc by graph.account.ui.collectAsStateWithLifecycle()
    val waiting = acc.signIn == "waiting"
    val working = acc.signIn == "working"
    GatePage {
        FullLogo()
        BxCard(padding = 24.dp, spacing = 20.dp, shadow = true) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Txt("Sign in to Boostimise", size = 20.sp, weight = FontWeight.Bold, align = TextAlign.Center)
                Txt("Free account - no password to remember.", color = C.MutedFg, align = TextAlign.Center)
            }
            if (acc.signIn == "error" && acc.signInMessage.isNotEmpty()) Alert(acc.signInMessage)
            BxButton("Continue with Google", { graph.account.signIn(openLink) }, full = true, variant = Btn.Outline, size = BtnSize.Xl,
                weight = FontWeight.SemiBold, enabled = !waiting && !working, leading = { GoogleG(20.dp) })
            if (waiting || working) {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Txt(if (working) "Signing you in…" else "Finish signing in in your browser…", size = 13.sp, color = C.MutedFg, align = TextAlign.Center)
                    if (waiting) BxButton("Cancel", { graph.account.cancelSignIn("") }, variant = Btn.Link, size = BtnSize.Sm)
                }
            }
            val link = SpanStyle(color = C.MutedFg, textDecoration = TextDecoration.Underline)
            Txt2(
                buildAnnotatedString {
                    append("By continuing, you agree to our ")
                    withLink(LinkAnnotation.Clickable("terms", TextLinkStyles(link)) { openLink(Supabase.TERMS_URL) }) { append("Terms") }
                    append(" and ")
                    withLink(LinkAnnotation.Clickable("privacy", TextLinkStyles(link)) { openLink(Supabase.PRIVACY_URL) }) { append("Privacy Policy") }
                    append(".")
                },
            )
            Separator()
            val user = acc.limits.user
            FeatureRow("infinity", if (user == null) "Unlimited enhancements every day" else "$user enhancements every day")
            FeatureRow("chart-column", "Your daily, weekly & monthly stats")
            FeatureRow("shield-check", "Secure sign-in with your Google account")
        }
        Txt(
            "One Google sign-in unlocks every Boostimise tool: the AI Photo Enhancer, the WhatsApp tools and the photo tools.",
            size = 13.sp, color = C.MutedFg, align = TextAlign.Center,
        )
    }
}

@Composable
private fun Txt2(text: AnnotatedString) {
    androidx.compose.material3.Text(text, fontSize = 12.sp, color = C.MutedFg, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(), lineHeight = 18.sp)
}

@Composable
private fun FeatureRow(icon: String, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        LIcon(icon, C.Primary, 16.dp)
        Txt(text, color = C.MutedFg)
    }
}

// ------------------------------------------------------------------------------------------ onboarding
@Composable
fun OnboardingScreen(graph: Graph) {
    val acc by graph.account.ui.collectAsStateWithLifecycle()
    val user = acc.displayUser
    GatePage {
        FullLogo()
        BxCard(padding = 24.dp, spacing = 18.dp, shadow = true) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Txt("STEP 2 OF 2", size = 12.sp, weight = FontWeight.Bold, color = C.Primary, letterSpacing = 0.8.sp)
                Txt("Add your mobile number", size = 20.sp, weight = FontWeight.Bold, align = TextAlign.Center)
                val first = user?.firstName.orEmpty()
                Txt(
                    "Welcome${if (first.isNotEmpty()) ", $first" else ""}! Your mobile number finishes your account - you only do this once.",
                    color = C.MutedFg, align = TextAlign.Center,
                )
            }
            PhoneForm(
                graph = graph, defaultCountry = acc.status?.country, defaultPhone = acc.profile?.phone, defaultName = user?.name,
                askName = true, submitLabel = "Finish",
            ) {
                graph.bus.toast(ToastKind.SUCCESS, "Welcome to Boostimise!")
                graph.account.refresh()
            }
            Separator()
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (!user?.email.isNullOrEmpty()) Txt("Signed in as ${user?.email}", size = 13.sp, color = C.MutedFg, align = TextAlign.Center)
                BxButton("Use a different account", { graph.account.signOut() }, variant = Btn.Link, size = BtnSize.Sm)
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------- blocked
@Composable
fun BlockedScreen(graph: Graph) {
    GatePage {
        FullLogo()
        BxCard(padding = 24.dp, spacing = 16.dp, shadow = true) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                LIcon("ban", C.Destructive, 32.dp)
                Txt("Account suspended", size = 20.sp, weight = FontWeight.Bold, align = TextAlign.Center)
                Txt(
                    "Your account can't enhance photos right now. Please contact support if you think this is a mistake.",
                    color = C.MutedFg, align = TextAlign.Center,
                )
            }
            BxButton("Sign out", { graph.account.signOut() }, full = true, variant = Btn.Outline, icon = "log-out")
        }
    }
}

// ------------------------------------------------------------------------------ update / switched off
@Composable
fun UpdateScreen(graph: Graph, lock: com.boostimise.enhancer.AppLock, openLink: (String) -> Unit) {
    val update = lock.reason == "update_required" || lock.reason == "version_blocked"
    GatePage {
        FullLogo()
        BxCard(padding = 24.dp, spacing = 16.dp, shadow = true) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                LIcon(if (update) "download" else if (lock.reason == "offline") "wifi-off" else "ban", C.Primary, 32.dp)
                Txt(
                    if (update) "Update required" else if (lock.reason == "offline") "No connection" else "Not available",
                    size = 20.sp, weight = FontWeight.Bold, align = TextAlign.Center,
                )
                Txt(lock.message, color = C.MutedFg, align = TextAlign.Center)
                Txt("You have version ${com.boostimise.enhancer.BuildConfig.VERSION_NAME}.", size = 13.sp, color = C.MutedFg, align = TextAlign.Center)
            }
            val url = lock.url
            if (update && url != null) UpdateButton(graph, url, openLink)
            BxButton("Check again", { graph.guard.check(force = true) }, full = true, variant = Btn.Outline, icon = "refresh-cw")
        }
    }
}

// ------------------------------------------------------------------------------------- daily limit dialog
@Composable
fun LimitDialog(graph: Graph, code: String, message: String) {
    val acc by graph.account.ui.collectAsStateWithLifecycle()
    val close = { graph.bus.limitDialog.value = null }
    val blocked = code == "blocked" || acc.state == AccountState.BLOCKED
    if (blocked) {
        BxDialog(close, "Account suspended", "Your account can't enhance photos right now. Please contact support if you think this is a mistake.") {
            BxButton("Close", close, full = true, variant = Btn.Outline)
        }
    } else {
        val q = acc.quota
        val used = q?.used ?: 0
        BxDialog(
            close, if (q?.renew == true) "Subscription needed" else "Daily limit reached",
            if (q?.renew == true) "Choose a plan, or renew yours, to keep enhancing photos."
            else "You've enhanced $used ${if (used == 1) "photo" else "photos"} today - your limit resets in ${com.boostimise.enhancer.formatResetIn(q?.resetsAt)}. " +
                "Upgrade for unlimited enhancements.",
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BxButton("Later", close, Modifier.weight(1f), variant = Btn.Outline)
                BxButton("See plans", { close(); graph.bus.tab.value = com.boostimise.enhancer.Tab.PLANS }, Modifier.weight(1f))
            }
        }
    }
}

/** "Update now": downloads and installs the newer version; shows how far the download is. */
@Composable
fun UpdateButton(graph: Graph, url: String, openLink: (String) -> Unit, label: String = "Update now") {
    val state by graph.updater.state.collectAsStateWithLifecycle()
    val downloading = state as? UpdateState.Downloading
    val text = when {
        downloading != null -> "Downloading update… ${downloading.percent}%"
        state is UpdateState.Ready -> "Install update"
        else -> label
    }
    BxButton(text, { graph.updater.start(url, openLink) }, full = true, icon = "download", enabled = downloading == null)
}
