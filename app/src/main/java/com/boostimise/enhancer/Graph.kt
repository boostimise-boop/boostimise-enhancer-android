package com.boostimise.enhancer

import android.app.Application
import android.content.Intent
import androidx.core.content.ContextCompat
import com.boostimise.enhancer.core.Http
import com.boostimise.enhancer.core.Supabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class ToastKind { INFO, SUCCESS, WARNING, ERROR }
data class ToastMsg(val kind: ToastKind, val text: String, val id: Long = System.nanoTime())
enum class Tab { ENHANCER, DASHBOARD, PLANS }

/** What the screens share: toasts, the "daily limit reached" dialog and the selected tab. */
class UiBus {
    val toasts = MutableSharedFlow<ToastMsg>(extraBufferCapacity = 16)
    /** "limit" | "blocked" with the message, or null */
    val limitDialog = MutableStateFlow<Pair<String, String>?>(null)
    val tab = MutableStateFlow(Tab.ENHANCER)
    val details = MutableStateFlow(false)

    fun toast(kind: ToastKind, text: String) {
        toasts.tryEmit(ToastMsg(kind, text))
    }

    fun showLimit(code: String, message: String = "") {
        limitDialog.value = code to message
    }
}

/** What the foreground notification says while the enhancer works. */
data class WorkInfo(val active: Boolean = false, val title: String = "", val text: String = "", val progress: Int = -1)

/** The app's long-lived parts (they outlive the screen, so photos go on being enhanced while the app is in the background). */
class Graph(val app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val prefs = Prefs(app)
    val bus = UiBus()
    val supabase = Supabase(clientInfo = "boostimise-enhancer-android/${BuildConfig.VERSION_NAME}")
    val engine = EngineHost(app)
    val photos = Photos(app)
    val pack = PackManager(app, engine, prefs, scope)
    val account = AccountRepo(app, supabase, SessionStore(app), prefs, scope)
    val queue = EnhanceQueue(engine, account, photos, pack, bus, scope)
    val guard = AppGuard(app, supabase, account, prefs, scope)

    val work: StateFlow<WorkInfo> = combine(queue.items, pack.state) { items, setup ->
        val busy = items.filter { it.status.isBusy }
        when {
            busy.isNotEmpty() -> {
                val total = items.count { it.status != ItemStatus.IDLE }
                val done = items.count { it.status.isFinished && it.status != ItemStatus.IDLE }
                val cur = items.firstOrNull { it.status == ItemStatus.PROCESSING }
                WorkInfo(true, "Enhancing ${plural(busy.size, "photo")}", "${done} of $total finished" + (cur?.let { " · ${it.name}" } ?: ""),
                    if (cur != null) cur.progress.toInt().coerceIn(0, 100) else -1)
            }
            setup is SetupState.Downloading -> WorkInfo(true, "Getting the enhancer ready",
                "Downloading the necessary files… ${setup.done / 1_000_000} of ${setup.total / 1_000_000} MB",
                if (setup.total > 0) (setup.done * 100 / setup.total).toInt().coerceIn(0, 100) else -1)
            setup is SetupState.Preparing -> WorkInfo(true, "Getting the enhancer ready", "Preparing the necessary files…", -1)
            else -> WorkInfo()
        }
    }.stateIn(scope, SharingStarted.Eagerly, WorkInfo())

    init {
        Http.userAgent = "Boostimise-Android/${BuildConfig.VERSION_NAME}"
        photos.clearOld()
        account.onSignedOut = { queue.clear() }
        account.onCallbackArrived = { bringToFront() }
        account.onSignedIn = { bus.toast(ToastKind.SUCCESS, "Signed in") }
        // the enhancer is made ready once the account is
        scope.launch {
            account.ui.map { it.state }.distinctUntilChanged().collect { if (it == AccountState.READY) pack.begin() }
        }
        // a foreground service keeps the process alive while photos are enhanced or files downloaded
        scope.launch {
            work.map { it.active }.distinctUntilChanged().collect { on ->
                try {
                    if (on) ContextCompat.startForegroundService(app, Intent(app, WorkService::class.java))
                    else app.stopService(Intent(app, WorkService::class.java))
                } catch (_: Exception) {
                }
            }
        }
        account.start()
        guard.start()
        // once signed in, check again so the admin panel knows who uses this phone
        scope.launch {
            account.ui.map { it.user?.id }.distinctUntilChanged().collect { if (it != null) guard.check(force = true) }
        }
    }

    /** After signing in in the browser: back to the app. */
    fun bringToFront() {
        try {
            app.startActivity(Intent(app, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        } catch (_: Exception) {
        }
    }
}
