package com.boostimise.enhancer.core

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64 as JBase64

/** Supabase refused the saved sign-in (signed out elsewhere, user deleted, token reused). */
class AuthRejected(message: String) : Exception(message)

/**
 * A small Supabase client, the Kotlin twin of the desktop app's core/supabase.py: the REST API (tables and the
 * database functions) and Auth (Google sign-in with PKCE, refreshing and ending sessions). Blocking calls: run
 * them off the main thread. Every write goes through a database function that checks the caller, and row-level
 * security limits reads to the user's own rows, exactly as for the website.
 *
 * The key is the project's *publishable* key: public by design (the website ships it to every browser).
 */
class Supabase(
    private val url: String = DEFAULT_URL,
    private val key: String = DEFAULT_KEY,
    private val clientInfo: String,
) {
    companion object {
        const val DEFAULT_URL = "https://pfdpgttxobqcirfzgrjo.supabase.co"
        const val DEFAULT_KEY = "sb_publishable_2kuJo7V-RnyDYp6mNTDvdA_UH-R0bJT"
        const val AUTH_PORT = 53214
        const val AUTH_REDIRECT = "http://127.0.0.1:$AUTH_PORT/auth/callback"
        const val SITE_URL = "https://boostimise.com"
        const val TERMS_URL = "$SITE_URL/terms"
        const val PRIVACY_URL = "$SITE_URL/privacy"

        /** base64url without padding. */
        fun b64url(bytes: ByteArray): String = JBase64.getUrlEncoder().withoutPadding().encodeToString(bytes)

        /** PKCE (RFC 7636): a random verifier and its S256 challenge. */
        fun pkcePair(): Pair<String, String> {
            val raw = ByteArray(64)
            SecureRandom().nextBytes(raw)
            val verifier = b64url(raw).take(96)
            return verifier to challengeFor(verifier)
        }

        fun challengeFor(verifier: String): String =
            b64url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

        /** Readable message from a database function error (raise exception '...'), like the website. */
        fun dbMessage(e: Throwable, fallback: String): String {
            if (e is HttpError && e.status == 0) return "Network error. Please try again."
            val m = (e as? HttpError)?.message ?: ""
            val technical = Regex("permission denied|function .* does not exist|schema cache|JWT|Request failed", RegexOption.IGNORE_CASE)
            return if (m.isNotEmpty() && !technical.containsMatchIn(m)) m else fallback
        }
    }

    fun headers(token: String?): Map<String, String> {
        // A publishable key (sb_publishable_...) is not a JWT: it goes in `apikey` only; the Authorization header
        // carries the user's session when there is one.
        val h = linkedMapOf("apikey" to key, "X-Client-Info" to clientInfo)
        if (token != null) h["Authorization"] = "Bearer $token"
        else if (!key.startsWith("sb_")) h["Authorization"] = "Bearer $key"      // legacy anon JWT key
        return h
    }

    // ------------------------------------------------------------------------------------------- REST
    /** Calls a database function (POST /rest/v1/rpc/<fn>) and returns its result (JSONObject, JSONArray, ...). */
    fun rpc(fn: String, params: JSONObject? = null, token: String? = null, timeoutMs: Int = 20_000): Any? {
        val r = Http.request("POST", "$url/rest/v1/rpc/$fn", headers(token), json = params ?: JSONObject(), timeoutMs = timeoutMs)
        return if (r.data.isEmpty()) null else r.json().takeIf { it != JSONObject.NULL }
    }

    /** GET /rest/v1/<table>?<query> (PostgREST syntax, e.g. "select=id,name&order=created_at.desc"). */
    fun select(table: String, query: String, token: String? = null, timeoutMs: Int = 20_000): JSONArray {
        val r = Http.request("GET", "$url/rest/v1/$table?$query", headers(token), timeoutMs = timeoutMs)
        return (r.json() as? JSONArray) ?: JSONArray()
    }

    /** The daily limits shown before signing in (app_settings is readable without an account). */
    fun publicLimits(): JSONObject {
        val rows = select("app_settings", "select=guest_daily_limit,user_daily_limit,quota_timezone&id=eq.1")
        val row = rows.optJSONObject(0) ?: JSONObject()
        return JSONObject()
            .put("guest", if (row.isNull("guest_daily_limit")) 5 else row.optInt("guest_daily_limit", 5))
            .put("user", if (row.isNull("user_daily_limit")) JSONObject.NULL else row.optInt("user_daily_limit"))
            .put("timezone", row.str("quota_timezone") ?: "UTC")
    }

    // ------------------------------------------------------------------------------------------- Auth
    /** Where the browser goes to sign in with Google; Supabase sends it back to ``redirectTo`` with ?code=... (PKCE). */
    fun googleAuthorizeUrl(redirectTo: String, challenge: String): String {
        fun e(s: String) = URLEncoder.encode(s, "UTF-8")
        return "$url/auth/v1/authorize?provider=google&redirect_to=${e(redirectTo)}&code_challenge=${e(challenge)}" +
            "&code_challenge_method=s256&prompt=select_account"
    }

    private fun token(grant: String, body: JSONObject): JSONObject {
        try {
            return Http.request("POST", "$url/auth/v1/token?grant_type=$grant", headers(null), json = body, timeoutMs = 25_000)
                .json() as? JSONObject ?: throw HttpError(0, "empty", "Empty answer from sign-in")
        } catch (e: HttpError) {
            if (e.status in setOf(400, 401, 403, 404, 422)) throw AuthRejected(e.message)
            throw e
        }
    }

    /** PKCE: ?code=... from the redirect + our verifier -> session (access_token, refresh_token, user). */
    fun exchangeCode(code: String, verifier: String): JSONObject =
        token("pkce", JSONObject().put("auth_code", code).put("code_verifier", verifier))

    /** A new session for a refresh token (each refresh token works once: keep the new one). */
    fun refresh(refreshToken: String): JSONObject = token("refresh_token", JSONObject().put("refresh_token", refreshToken))

    fun user(accessToken: String): JSONObject =
        Http.request("GET", "$url/auth/v1/user", headers(accessToken)).json() as? JSONObject ?: JSONObject()

    /** Ends this session only (the website stays signed in). */
    fun logout(accessToken: String) {
        Http.request("POST", "$url/auth/v1/logout?scope=local", headers(accessToken), timeoutMs = 10_000)
    }
}
