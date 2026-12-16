package com.boostimise.enhancer

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.boostimise.enhancer.core.Cancelled
import com.boostimise.enhancer.core.HttpError
import com.boostimise.enhancer.core.HttpRangeSource
import com.boostimise.enhancer.core.PackError
import com.boostimise.enhancer.core.PackFiles
import com.boostimise.enhancer.core.PackInfo
import com.boostimise.enhancer.core.PackInstaller
import com.boostimise.enhancer.core.str
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Where "getting the enhancer ready" stands (the setup page of the Enhancer tab). */
sealed interface SetupState {
    data object Checking : SetupState
    /** The necessary files are not on this phone yet; ``metered``: it is on mobile data. */
    data class NeedsDownload(val bytes: Long, val metered: Boolean) : SetupState
    data class Downloading(val done: Long, val total: Long, val file: String, val bytesPerSecond: Double, val verifying: Boolean) : SetupState
    data class Preparing(val step: Int, val total: Int) : SetupState
    data object Ready : SetupState
    data class Failed(val message: String) : SetupState
}

/**
 * Makes the enhancer ready: downloads the necessary files (the model pack, about 475 MB, in pieces that can be
 * resumed), starts the engine and checks every model once on this phone. Runs when the account is ready.
 */
class PackManager(
    private val app: Application,
    private val engine: EngineHost,
    private val prefs: Prefs,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<SetupState>(SetupState.Checking)
    val state: StateFlow<SetupState> = _state

    val modelsDir = File(app.filesDir, "models-${PackInfo.VERSION}")
    private val cfg = Device.engineConfig(app)
    private val keys = Device.modelKeys(cfg)
    private var job: Job? = null
    @Volatile private var cancel = false

    /** Download size shown before it starts (the parts of the pack this phone uses). */
    private val approxBytes = 475_000_000L

    fun isMetered(): Boolean {
        val cm = app.getSystemService(Application.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    /** Looks at what is on the phone; starts by itself unless that would use mobile data. */
    fun begin() {
        val busy = _state.value
        if (job?.isActive == true || busy is SetupState.Ready) return
        job = scope.launch {
            _state.value = SetupState.Checking
            val installed = withContext(Dispatchers.IO) { PackFiles.isInstalled(modelsDir, keys) }
            if (!installed && isMetered()) {
                _state.value = SetupState.NeedsDownload(approxBytes, true)
                return@launch
            }
            run(installed)
        }
    }

    /** The user pressed "Download" (or "Try again"). */
    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            val installed = withContext(Dispatchers.IO) { PackFiles.isInstalled(modelsDir, keys) }
            run(installed)
        }
    }

    fun pause() {
        cancel = true
    }

    private suspend fun run(installed: Boolean) {
        cancel = false
        try {
            if (!installed) {
                _state.value = SetupState.Downloading(0, approxBytes, "", 0.0, false)
                withContext(Dispatchers.IO) {
                    PackInstaller(modelsDir) { HttpRangeSource.open(PackInfo.URL, PackInfo.SIZE) }.install(keys, { p ->
                        _state.value = SetupState.Downloading(p.doneBytes, maxOf(p.totalBytes, p.doneBytes), p.file, p.bytesPerSecond, p.phase == "verifying")
                    }, { cancel })
                }
            }
            _state.value = SetupState.Preparing(0, keys.size - 1)
            val health = engine.start(modelsDir, cfg)
            if (health.str("status") != "ok") {
                _state.value = SetupState.Failed("The enhancer could not start: ${health.str("reason") ?: "unknown reason"}")
                return
            }
            val prepared = "${PackInfo.VERSION}:${cfg.optBoolean("parse_mask")}:${BuildConfig.VERSION_CODE}"
            if (prefs.getString("prepared") != prepared) {
                val total = keys.size - 1
                for (step in 0 until total) {
                    _state.value = SetupState.Preparing(step + 1, total)
                    val r = engine.prepare(step)
                    if (!r.optBoolean("ok")) {
                        _state.value = SetupState.Failed("The necessary files could not be prepared (${r.str("model") ?: "step ${step + 1}"}): ${r.str("error") ?: "unknown reason"}")
                        return
                    }
                }
                prefs.putString("prepared", prepared)
            }
            _state.value = SetupState.Ready
        } catch (_: Cancelled) {
            _state.value = SetupState.NeedsDownload(approxBytes, isMetered())
        } catch (e: HttpError) {
            _state.value = SetupState.Failed(
                if (e.status == 0) "The necessary files could not be downloaded. Check your internet connection and try again."
                else "The necessary files could not be downloaded (${e.message}).",
            )
        } catch (e: PackError) {
            _state.value = SetupState.Failed(e.message ?: "The necessary files are not complete.")
        } catch (e: IOException) {
            _state.value = SetupState.Failed("The necessary files could not be downloaded or saved: ${e.message}")
        } catch (e: Throwable) {
            _state.value = SetupState.Failed("The necessary files could not be set up: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /** Frees the models' memory (the app went to the background and nothing is running). */
    fun trimMemory() {
        scope.launch { engine.unload() }
    }
}
