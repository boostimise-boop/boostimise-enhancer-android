package com.boostimise.enhancer

import android.app.Application
import android.util.Log
import com.boostimise.enhancer.core.EnhanceApi
import com.boostimise.enhancer.core.HttpError
import com.boostimise.enhancer.core.Supabase
import com.boostimise.enhancer.core.str
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Whether the enhancement server answers. */
sealed interface ServerState {
    data object Checking : ServerState
    data object Ready : ServerState
    data class Unavailable(val message: String) : ServerState
}

/**
 * The connection to the enhancement server: photos wait while it is being looked for and fail with the reason while
 * it can't be reached; it keeps being looked for, so the next try works once it is back.
 */
class ServerLink(private val app: Application, private val supabase: Supabase, private val scope: CoroutineScope) {
    private val _state = MutableStateFlow<ServerState>(ServerState.Checking)
    val state: StateFlow<ServerState> = _state
    val api = EnhanceApi()

    @Volatile var base = EnhanceApi.DEFAULT_BASE
        private set
    private var job: Job? = null

    init {
        // versions before 1.2.0 enhanced on the phone and downloaded ~500 MB for it: free that space
        scope.launch(Dispatchers.IO) {
            app.filesDir.listFiles()?.filter { it.name == "engine" || it.name.startsWith("models-") || it.name == "chaquopy" }
                ?.forEach { it.deleteRecursively() }
        }
    }

    /** Looks for the server unless it is known to answer. Any thread. */
    fun check() {
        scope.launch {
            if (_state.value == ServerState.Ready || job?.isActive == true) return@launch
            job = scope.launch {
                while (true) {
                    val pause = try {
                        val health = withContext(Dispatchers.IO) {
                            base = EnhanceApi.baseFrom(supabase)
                            api.health(base)
                        }
                        when (health.str("status")) {
                            "ok" -> {
                                _state.value = ServerState.Ready
                                return@launch
                            }
                            "starting" -> 3_000L
                            else -> {
                                _state.value = ServerState.Unavailable("The enhancement server can't take photos right now. Please try again in a few minutes.")
                                15_000L
                            }
                        }
                    } catch (e: HttpError) {
                        Log.w("ServerLink", "${e.status} ${e.message}")
                        _state.value = ServerState.Unavailable("The enhancement server can't be reached. Check your internet connection and try again.")
                        15_000L
                    }
                    delay(pause)
                }
            }
        }
    }

    /** "Try again", or a request failed: find out again. Any thread. */
    fun retry() {
        scope.launch {
            job?.cancel()
            job = null
            _state.value = ServerState.Checking
            check()
        }
    }
}
