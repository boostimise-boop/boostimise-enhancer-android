package com.boostimise.enhancer

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import com.boostimise.enhancer.core.UpdateDownload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

sealed interface UpdateState {
    data object Idle : UpdateState
    data class Downloading(val percent: Int) : UpdateState
    /** Downloaded: the next tap opens Android's installer. */
    data class Ready(val file: File) : UpdateState
}

/**
 * One-tap update: downloads the newer APK and hands it to Android's installer, which asks the user to confirm and
 * only accepts an APK signed like this one. The link comes from the admin panel; one that is not an APK from
 * Boostimise's own releases or website opens in the browser instead.
 */
class Updater(private val app: Application, private val bus: UiBus, private val scope: CoroutineScope) {
    private val folder = File(app.cacheDir, "update")
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state

    init {
        folder.deleteRecursively()      // the update that was installed, or one left half done
    }

    /** "Update now" (or "Install") was tapped. */
    fun start(url: String, openLink: (String) -> Unit) {
        when (val s = _state.value) {
            is UpdateState.Downloading -> return
            is UpdateState.Ready -> if (s.file.isFile) return install(s.file)
            UpdateState.Idle -> {}
        }
        if (!UpdateDownload.trusted(url)) return openLink(url)
        _state.value = UpdateState.Downloading(0)
        scope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    UpdateDownload.fetch(url, File(folder, "Boostimise-update.apk")) { _state.value = UpdateState.Downloading(it) }
                }
                _state.value = UpdateState.Ready(file)
                install(file)
            } catch (e: Exception) {
                Log.w("Updater", "download failed", e)
                _state.value = UpdateState.Idle
                bus.toast(ToastKind.ERROR, "The update could not be downloaded. Check your internet connection and try again.")
            }
        }
    }

    private fun install(file: File) {
        try {
            if (!app.packageManager.canRequestPackageInstalls()) {
                bus.toast(ToastKind.INFO, "Allow Boostimise to install updates, then come back and tap Install.")
                app.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            }
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", file)
            app.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (e: Exception) {
            Log.w("Updater", "install failed", e)
            bus.toast(ToastKind.ERROR, "The installer could not be opened.")
        }
    }
}
