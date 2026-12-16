package com.boostimise.enhancer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.boostimise.enhancer.AccountState
import com.boostimise.enhancer.Graph

/** The whole app: the gate (loading, sign-in, mobile number, suspended) or the signed-in app. */
@Composable
fun BoostimiseApp(graph: Graph, openLink: (String) -> Unit) {
    val acc by graph.account.ui.collectAsStateWithLifecycle()
    val limit by graph.bus.limitDialog.collectAsStateWithLifecycle()
    val lock by graph.guard.lock.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxSize().background(C.Bg).systemBarsPadding().imePadding()) {
        val locked = lock
        if (locked != null) UpdateScreen(graph, locked, openLink)
        else when (acc.state) {
            AccountState.LOADING -> LoadingScreen()
            AccountState.SIGNED_OUT -> SignInScreen(graph, openLink)
            AccountState.ONBOARDING -> OnboardingScreen(graph)
            AccountState.BLOCKED -> BlockedScreen(graph)
            AccountState.READY -> Shell(graph, openLink)
        }
        ToastHost(graph.bus.toasts, Modifier.align(Alignment.TopCenter))
    }
    limit?.let { (code, message) -> LimitDialog(graph, code, message) }
}
