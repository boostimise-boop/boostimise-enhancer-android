package com.boostimise.enhancer

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.boostimise.enhancer.core.AuthCallbackServer
import com.boostimise.enhancer.core.AuthRejected
import com.boostimise.enhancer.core.Http
import com.boostimise.enhancer.core.HttpError
import com.boostimise.enhancer.core.Supabase
import com.boostimise.enhancer.core.jsonOf
import com.boostimise.enhancer.core.objOrNull
import com.boostimise.enhancer.core.str
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

private const val REFRESH_MARGIN_S = 300.0
private const val SIGN_IN_TIMEOUT_MS = 10 * 60 * 1000L
private const val STATUS_POLL_MS = 30_000L
const val RETURN_LINK = "intent://callback#Intent;scheme=boostimise;package=com.boostimise.enhancer;end"

/**
 * The account: Google sign-in (PKCE, back through the local callback), the saved session, the status (daily
 * quota, plan, profile) and the database calls the screens make. The same rules as the Windows app's
 * core/account.py; the live updates come by polling the status every 30 seconds while the app is open.
 */
class AccountRepo(
    private val app: Application,
    private val sb: Supabase,
    private val store: SessionStore,
    private val prefs: Prefs,
    private val scope: CoroutineScope,
) {
    private val _ui = MutableStateFlow(AccountUi())
    val ui: StateFlow<AccountUi> = _ui
    private val _avatar = MutableStateFlow<Bitmap?>(null)
    val avatar: StateFlow<Bitmap?> = _avatar

    private val lock = Any()
    private var session: JSONObject? = null            // access_token, refresh_token, expires_at (s), user, status
    private var server: AuthCallbackServer? = null
    private var pendingServer: AuthCallbackServer? = null
    private var verifier: String? = null
    private var signInTimeout: Job? = null
    private var refreshJob: Job? = null
    private var retryJob: Job? = null
    private var reloadJob: Job? = null
    private var pollJob: Job? = null
    private var avatarUrl: String? = null
    private var foreground = false

    /** Called when the browser sent the user back: the app brings itself to the front. */
    var onCallbackArrived: () -> Unit = {}
    /** Called after the user signed out or the session ended. */
    var onSignedOut: (reason: String) -> Unit = {}
    /** Called after a sign-in in the browser worked. */
    var onSignedIn: () -> Unit = {}

    val guestId: String get() = prefs.guestId

    private fun now(): Double = System.currentTimeMillis() / 1000.0

    private fun setUi(f: (AccountUi) -> AccountUi) = _ui.update { f(it).copy(tick = it.tick + 1) }

    // --------------------------------------------------------------------------------------- startup
    fun start() {
        scope.launch { loadPublicLimits() }
        val saved = store.load()
        if (saved == null) {
            setUi { it.copy(state = AccountState.SIGNED_OUT) }
            return
        }
        session = saved
        setUi { it.copy(state = AccountState.LOADING, user = saved.objOrNull("user").toUser()) }
        scope.launch {
            try {
                val status = withContext(Dispatchers.IO) {
                    refreshSession(force = true)
                    fetchStatus()
                }
                setUi { it.copy(offline = false) }
                applyStatus(status)
                afterSignIn()
            } catch (e: AuthRejected) {
                endSession("Your session has ended. Please sign in again.")
            } catch (e: Exception) {
                // offline (or the server is down): carry on with the account as it was last time
                setUi { it.copy(offline = true) }
                val cached = session?.objOrNull("status")
                applyStatus(cached?.let { JSONObject(it.toString()).toStatus() })
                afterSignIn()
                scheduleRetry()
            }
        }
    }

    private suspend fun loadPublicLimits() {
        try {
            val l = withContext(Dispatchers.IO) { sb.publicLimits() }.toLimits()
            if (l != null) setUi { it.copy(publicLimits = l) }
        } catch (_: Exception) {
        }
    }

    // ---------------------------------------------------------------------------------------- sign in
    /** Opens Google's sign-in in the browser (``open``); the answer comes back to the local callback. */
    fun signIn(open: (String) -> Unit) {
        cancelSignIn(null)
        val (v, challenge) = Supabase.pkcePair()
        val srv = try {
            AuthCallbackServer(Supabase.AUTH_PORT, RETURN_LINK) { q -> scope.launch { onCallback(q) } }.also { it.start() }
        } catch (e: IOException) {
            setUi {
                it.copy(signIn = "error", signInMessage = "Another app is using port ${Supabase.AUTH_PORT}, which sign-in needs. " +
                    "Close it (or restart the phone) and try again.")
            }
            return
        }
        server = srv
        verifier = v
        signInTimeout = scope.launch {
            delay(SIGN_IN_TIMEOUT_MS)
            cancelSignIn("Sign-in timed out. Please try again.")
        }
        setUi { it.copy(signIn = "waiting", signInMessage = "") }
        open(sb.googleAuthorizeUrl(Supabase.AUTH_REDIRECT, challenge))
    }

    fun cancelSignIn(message: String?) {
        signInTimeout?.cancel()
        signInTimeout = null
        server?.stop()
        server = null
        verifier = null
        if (message != null) setUi { it.copy(signIn = if (message.isEmpty()) "idle" else "error", signInMessage = message) }
    }

    private suspend fun onCallback(q: Map<String, String>) {
        val v = verifier
        val srv = server
        server = null                       // it keeps answering this one request, then stops
        cancelSignIn(null)
        srv?.stop()
        onCallbackArrived()
        val error = q["error_description"] ?: q["error"]
        if (error != null) {
            setUi { it.copy(signIn = "error", signInMessage = error) }
            return
        }
        pendingServer = srv
        setUi { it.copy(signIn = "working", signInMessage = "") }
        try {
            val status = withContext(Dispatchers.IO) {
                if (!q["refresh_token"].isNullOrEmpty()) {            // implicit flow fallback: the tokens themselves
                    val s = JSONObject().put("access_token", q["access_token"] ?: "").put("refresh_token", q["refresh_token"])
                        .put("expires_in", q["expires_in"]?.toIntOrNull() ?: 3600)
                    adoptAndFetch(s, needUser = true)
                } else {
                    adoptAndFetch(sb.exchangeCode(q["code"] ?: "", v ?: ""), needUser = false)
                }
            }
            finishPage(true)
            setUi { it.copy(offline = false, signIn = "idle", signInMessage = "") }
            applyStatus(status)
            afterSignIn()
            onSignedIn()
        } catch (e: Throwable) {
            val msg = when (e) {
                is AuthRejected -> e.message ?: "Sign-in was refused."
                is HttpError -> if (e.status != 0) e.message else "Could not reach Boostimise. Check your internet connection and try again."
                else -> "Could not sign you in (${e.message}). Please try again."
            }
            synchronized(lock) { session = null }
            store.clear()
            finishPage(false, msg)
            setUi { it.copy(signIn = "error", signInMessage = msg) }
        }
    }

    private fun finishPage(ok: Boolean, message: String = "") {
        val s = pendingServer
        pendingServer = null
        s?.finish(ok, message)
    }

    private fun adoptAndFetch(s: JSONObject, needUser: Boolean): AccountStatus {
        if (needUser) s.put("user", sb.user(s.getString("access_token")))
        synchronized(lock) { storeSession(s) }
        return fetchStatus()
    }

    private fun afterSignIn() {
        scheduleRefresh()
        loadAvatar()
        restartPolling()
    }

    // ---------------------------------------------------------------------------------------- sign out
    fun signOut() {
        val token = session?.optString("access_token").orEmpty()
        if (token.isNotEmpty()) scope.launch(Dispatchers.IO) { runCatching { sb.logout(token) } }
        endSession("")
    }

    private fun endSession(reason: String) {
        refreshJob?.cancel()
        retryJob?.cancel()
        pollJob?.cancel()
        synchronized(lock) { session = null }
        store.clear()
        avatarUrl = null
        _avatar.value = null
        setUi {
            AccountUi(state = AccountState.SIGNED_OUT, publicLimits = it.publicLimits, tick = it.tick,
                signIn = if (reason.isEmpty()) "idle" else "error", signInMessage = reason)
        }
        onSignedOut(reason)
        scope.launch { loadPublicLimits() }
    }

    // ----------------------------------------------------------------------------------------- session
    /** Keeps a new session (call with the lock held). */
    private fun storeSession(s: JSONObject) {
        val expiresIn = s.optInt("expires_in", 3600)
        val user = s.optJSONObject("user") ?: session?.optJSONObject("user")
        val ns = JSONObject()
            .put("access_token", s.getString("access_token")).put("refresh_token", s.getString("refresh_token"))
            .put("expires_at", now() + expiresIn).put("user", user ?: JSONObject.NULL)
            .put("status", session?.opt("status") ?: JSONObject.NULL)
        session = ns
        store.save(ns)
        val u = user.toUser()
        _ui.update { it.copy(user = u) }
    }

    /** A new access token when it runs out within a minute (or right now). Any thread. */
    private fun refreshSession(force: Boolean = false) {
        var refreshed = false
        synchronized(lock) {
            val s = session ?: throw AuthRejected("Not signed in")
            if (!force && s.optDouble("expires_at", 0.0) - now() > 60) return
            storeSession(sb.refresh(s.getString("refresh_token")))
            refreshed = true
        }
        if (refreshed) scope.launch { scheduleRefresh() }
    }

    private fun tokenNow(): String? = synchronized(lock) { session?.optString("access_token")?.takeIf { it.isNotEmpty() } }

    /** A valid access token (refreshing it first when needed). Blocking: call from a background thread. */
    fun token(): String {
        refreshSession()
        return tokenNow() ?: throw AuthRejected("Not signed in")
    }

    private fun scheduleRefresh() {
        val s = session ?: return
        val delayS = maxOf(30.0, s.optDouble("expires_at", 0.0) - now() - REFRESH_MARGIN_S).coerceAtMost(3600.0)
        refreshJob?.cancel()
        refreshJob = scope.launch {
            delay((delayS * 1000).toLong())
            while (true) {
                try {
                    withContext(Dispatchers.IO) { refreshSession(force = true) }
                    return@launch
                } catch (e: AuthRejected) {
                    endSession("Your session has ended. Please sign in again.")
                    return@launch
                } catch (e: Exception) {
                    delay(30_000)
                }
            }
        }
    }

    // ------------------------------------------------------------------------------------------ status
    private fun fetchStatus(): AccountStatus {
        val params = jsonOf("p_guest_id" to guestId)
        val data = try {
            sb.rpc("get_my_status", params, token())
        } catch (e: HttpError) {
            if (e.status in setOf(401, 403) && e.message.contains("JWT")) {
                refreshSession(force = true)
                sb.rpc("get_my_status", params, token())
            } else if (e.status != 0 && e.status !in setOf(401, 403)) {
                // the account database isn't set up: use the app without it
                return AccountStatus(null, null, null, null, null, JSONObject().put("_unconfigured", true))
            } else {
                throw e
            }
        }
        return (data as? JSONObject).toStatus()
    }

    /** Reloads the status (quota, plan, profile). */
    fun refresh() {
        if (session == null) return
        scope.launch {
            try {
                val st = withContext(Dispatchers.IO) { fetchStatus() }
                if (_ui.value.offline) setUi { it.copy(offline = false) }
                applyStatus(st)
            } catch (e: AuthRejected) {
                endSession("Your session has ended. Please sign in again.")
            } catch (e: HttpError) {
                if (e.status == 0) {
                    setUi { it.copy(offline = true) }
                    scheduleRetry()
                }
            } catch (_: Exception) {
            }
        }
    }

    /** refresh() soon, once, however many calls ask for it. */
    fun refreshSoon() {
        reloadJob?.cancel()
        reloadJob = scope.launch {
            delay(400)
            refresh()
        }
    }

    private fun scheduleRetry() {
        retryJob?.cancel()
        retryJob = scope.launch {
            delay(30_000)
            refresh()
        }
    }

    private fun applyStatus(status: AccountStatus?) {
        if (session == null) return
        val configured = status != null && status.raw?.has("_unconfigured") != true
        if (configured) {
            synchronized(lock) {
                session?.let { s ->
                    s.put("status", status!!.raw ?: JSONObject.NULL)
                    store.save(s)
                }
            }
        }
        val p = if (configured) status!!.profile else null
        val state = when {
            p != null && p.blocked -> AccountState.BLOCKED
            p != null && !p.onboarded -> AccountState.ONBOARDING
            else -> AccountState.READY                 // signed in (or the account database isn't reachable / set up)
        }
        setUi { it.copy(state = state, status = if (configured) status else null, configured = configured) }
        loadAvatar()
    }

    /** The quota after a reservation, without a round trip. */
    fun setQuota(q: Quota?) {
        if (q == null) return
        setUi { cur -> cur.status?.let { cur.copy(status = it.copy(quota = q)) } ?: cur }
    }

    // ----------------------------------------------------------------------------------------- avatar
    private fun loadAvatar() {
        val url = _ui.value.displayUser?.avatar
        if (url.isNullOrEmpty() || url == avatarUrl) return
        avatarUrl = url
        scope.launch {
            try {
                val bmp = withContext(Dispatchers.IO) {
                    val data = Http.request("GET", url, timeoutMs = 20_000).data
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
                    val sample = maxOf(1, minOf(bounds.outWidth, bounds.outHeight) / 160)
                    BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sample })
                }
                if (bmp != null && url == avatarUrl) _avatar.value = bmp
            } catch (_: Exception) {
            }
        }
    }

    // --------------------------------------------------------------------------------------- polling
    /** The app came to the front / went to the background: the status is checked every 30 seconds while it is open. */
    fun setForeground(on: Boolean) {
        foreground = on
        if (on && session != null) refresh()
        restartPolling()
    }

    private fun restartPolling() {
        pollJob?.cancel()
        if (!foreground || session == null) return
        pollJob = scope.launch {
            while (true) {
                delay(STATUS_POLL_MS)
                refresh()
            }
        }
    }

    // ---------------------------------------------------------------------------- database calls
    suspend fun rpc(fn: String, params: JSONObject? = null): Any? = withContext(Dispatchers.IO) { sb.rpc(fn, params, token()) }

    suspend fun select(table: String, query: String): JSONArray = withContext(Dispatchers.IO) { sb.select(table, query, token()) }

    /** Public tables (plans): readable without an account, but the user's token is sent when there is one. */
    suspend fun selectPublic(table: String, query: String): JSONArray = withContext(Dispatchers.IO) {
        sb.select(table, query, runCatching { token() }.getOrNull())
    }

    /**
     * Takes one enhancement from today's quota. Network / database problems never block the user (the enhancement
     * just isn't recorded); only an explicit "no" from the database does.
     */
    suspend fun reserve(fileName: String, fileSize: Long, mode: String, scale: Int, width: Int?, height: Int?): Reservation =
        withContext(Dispatchers.IO) {
            val answer = try {
                sb.rpc("reserve_my_enhancement", jsonOf(
                    "p_guest_id" to guestId, "p_file_name" to fileName.take(255), "p_file_size" to fileSize, "p_mode" to mode,
                    "p_scale" to scale, "p_input_width" to width, "p_input_height" to height, "p_device_type" to "android"), token())
            } catch (e: Exception) {
                // offline: only accounts with no limit go on - a limit, a block or an ended subscription can't be
                // checked without the server
                return@withContext if (mayEnhanceOffline()) Reservation(true, null)
                else Reservation(false, null, "offline", "Connect this phone to the internet to enhance photos.")
            }
            val data = answer as? JSONObject ?: JSONObject()
            val quota = data.toQuota()
            if (data.optBoolean("allowed")) return@withContext Reservation(true, data.str("id"), quota = quota)
            val reason = data.str("reason")
            val code = if (reason == "blocked" || reason == "onboarding" || reason == "update_required") reason else "limit"
            val message = when {
                code == "update_required" -> data.str("message") ?: "Please update Boostimise."
                code == "blocked" -> data.str("message") ?: "Your account has been suspended."
                data.optBoolean("renew") && data.str("message") != null -> data.str("message")!!
                code == "onboarding" -> "Add your mobile number to continue."
                data.str("kind") == "user" -> "You've reached today's limit for your plan."
                else -> "You've used all ${data.str("limit") ?: ""} free enhancements for today."
            }
            Reservation(false, null, code, message, quota)
        }

    private fun mayEnhanceOffline(): Boolean {
        val st = _ui.value.status ?: return true                      // the account database isn't set up
        val q = st.quota ?: return true
        if (q.remaining != null || q.renew) return false
        val ends = st.plan?.expiresAt ?: return true
        return runCatching { java.time.OffsetDateTime.parse(ends).toInstant().isAfter(java.time.Instant.now()) }.getOrDefault(true)
    }

    /** Reports how a run ended (failed / cancelled ones are refunded to the quota). Fire and forget. */
    fun finish(recordId: String?, status: String? = null, jobId: String? = null, outWidth: Int? = null, outHeight: Int? = null,
               seconds: Double? = null, error: String? = null) {
        if (recordId == null) return
        scope.launch(Dispatchers.IO) {
            try {
                sb.rpc("finish_my_enhancement", jsonOf(
                    "p_id" to recordId, "p_guest_id" to guestId, "p_status" to status, "p_job_id" to jobId,
                    "p_output_width" to outWidth, "p_output_height" to outHeight, "p_seconds" to seconds, "p_error" to error), token())
            } catch (_: Exception) {
            }
            refreshSoon()
        }
    }
}
