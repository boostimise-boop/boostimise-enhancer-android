package com.boostimise.enhancer

import android.app.Application
import android.os.Build
import android.provider.Settings
import com.boostimise.enhancer.core.HttpError
import com.boostimise.enhancer.core.Supabase
import com.boostimise.enhancer.core.boolOr
import com.boostimise.enhancer.core.intOrNull
import com.boostimise.enhancer.core.jsonOf
import com.boostimise.enhancer.core.str
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale
import java.util.TimeZone

/** Why this copy may not run: update_required | version_blocked | disabled | device_blocked | offline. */
data class AppLock(val reason: String, val message: String, val url: String?)

/** A newer version than this one is out. */
data class NewVersion(val version: String, val url: String)

private const val PLATFORM = "enhancer-android"
private const val KEY_LOCK = "guard_lock"
private const val KEY_OK_AT = "guard_ok_at"
private const val KEY_GRACE = "guard_grace_h"
private const val CLOCK_SLACK_MS = 5 * 60 * 1000L

/**
 * May this copy of the enhancer run? Asked of the server on start, when the app comes to the front and every few
 * minutes (mobile_check_in; answered from the admin panel's "Releases & access" page, tab "Enhancer (APK)"). Each
 * check also records this phone, so the panel can list who is on which version. The same rules as the Windows
 * app's core/guard.py: a "no" holds offline, a "yes" lasts the offline grace time.
 */
class AppGuard(
    private val app: Application,
    private val sb: Supabase,
    private val account: AccountRepo,
    private val prefs: Prefs,
    private val scope: CoroutineScope,
) {
    private val _lock = MutableStateFlow(savedLock())
    val lock: StateFlow<AppLock?> = _lock

    private val _newer = MutableStateFlow<NewVersion?>(null)
    val newer: StateFlow<NewVersion?> = _newer

    private var checking = false
    private var launchSent = false
    private var lastTry = 0L
    private var intervalMin = 30

    fun start() {
        scope.launch {
            while (true) {
                check(force = true)
                delay(if (_lock.value?.reason == "offline") 60_000L else intervalMin * 60_000L)
            }
        }
    }

    /** Asks the server now (at most once a minute unless ``force``). */
    fun check(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (checking || (!force && now - lastTry < 60_000L)) return
        checking = true
        lastTry = now
        val launch = !launchSent
        scope.launch {
            try {
                val verdict = withContext(Dispatchers.IO) { ask(launch) }
                if (verdict != null && verdict.has("allowed")) {
                    launchSent = true
                    onAnswer(verdict)
                } else {
                    onFailed()
                }
            } catch (e: HttpError) {
                // a database without the latest schema.sql (unknown function / platform): don't lock anyone out
                if (e.status == 404 || e.code == "22023") _lock.value = null else onFailed()
            } catch (_: Exception) {
                onFailed()
            } finally {
                checking = false
            }
        }
    }

    private fun ask(launch: Boolean): JSONObject? {
        val params = jsonOf(
            "p_platform" to PLATFORM, "p_device_id" to deviceId(), "p_version" to BuildConfig.VERSION_NAME,
            "p_info" to info(), "p_launch" to launch,
        )
        val token = runCatching { account.token() }.getOrNull()
        return try {
            sb.rpc("mobile_check_in", params, token) as? JSONObject
        } catch (e: HttpError) {
            if (token != null && (e.status == 401 || e.status == 403)) sb.rpc("mobile_check_in", params) as? JSONObject else throw e
        }
    }

    private fun onAnswer(v: JSONObject) {
        intervalMin = (v.intOrNull("check_interval_minutes") ?: 30).coerceAtLeast(5)
        val latest = v.str("latest_version")
        val link = v.str("download_url")
        _newer.value = if (v.boolOr("update_available", false) && latest != null && link != null) NewVersion(latest, link) else null
        if (v.boolOr("allowed", true)) {
            prefs.putString(KEY_LOCK, null)
            prefs.putString(KEY_OK_AT, System.currentTimeMillis().toString())
            prefs.putString(KEY_GRACE, (v.intOrNull("offline_grace_hours") ?: 72).toString())
            _lock.value = null
        } else {
            val lock = AppLock(v.str("reason") ?: "disabled", v.str("message") ?: "This version can no longer be used.",
                v.str("download_url"))
            prefs.putString(KEY_LOCK, jsonOf("reason" to lock.reason, "message" to lock.message, "url" to lock.url,
                "version" to BuildConfig.VERSION_NAME).toString())
            _lock.value = lock
        }
    }

    private fun onFailed() {
        savedLock()?.let { _lock.value = it; return }
        val okAt = prefs.getString(KEY_OK_AT)?.toLongOrNull() ?: return     // never checked yet: the server decides later
        val grace = (prefs.getString(KEY_GRACE)?.toIntOrNull() ?: 72) * 3600_000L
        val age = System.currentTimeMillis() - okAt
        if (age > grace || age < -CLOCK_SLACK_MS) {
            _lock.value = AppLock("offline", "Boostimise needs to check for updates. Connect this phone to the internet and try again.", null)
        }
    }

    /** The last "no" the server gave this version. */
    private fun savedLock(): AppLock? {
        val o = runCatching { JSONObject(prefs.getString(KEY_LOCK) ?: return null) }.getOrNull() ?: return null
        if (o.str("version") != BuildConfig.VERSION_NAME) return null
        return AppLock(o.str("reason") ?: return null, o.str("message") ?: "", o.str("url"))
    }

    // ------------------------------------------------------------------------------------------ this phone
    /** sha256 of the Android ID (never the id itself). */
    private fun deviceId(): String {
        val id = Settings.Secure.getString(app.contentResolver, Settings.Secure.ANDROID_ID) ?: prefs.guestId
        return MessageDigest.getInstance("SHA-256").digest("boostimise-phone:$id".toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    private fun info(): JSONObject {
        val dm = app.resources.displayMetrics
        val source = runCatching {
            if (Build.VERSION.SDK_INT >= 30) app.packageManager.getInstallSourceInfo(app.packageName).installingPackageName else null
        }.getOrNull()
        return jsonOf(
            "app_build" to BuildConfig.VERSION_CODE.toString(),
            "install_source" to if (source == "com.android.vending") "play_store" else "sideload",
            "manufacturer" to Build.MANUFACTURER,
            "model" to Build.MODEL,
            "device_name" to Settings.Global.getString(app.contentResolver, "device_name"),
            "os_version" to "Android ${Build.VERSION.RELEASE}",
            "os_build" to Build.DISPLAY,
            "arch" to Build.SUPPORTED_ABIS.firstOrNull(),
            "cpu" to Build.HARDWARE,
            "cpu_cores" to Runtime.getRuntime().availableProcessors(),
            "ram_mb" to Device.totalRamMb(app),
            "screen" to "${dm.widthPixels}x${dm.heightPixels}",
            "locale" to Locale.getDefault().toString(),
            "timezone" to TimeZone.getDefault().id,
        )
    }
}
