package com.boostimise.enhancer.core

import org.json.JSONObject
import java.io.File
import kotlin.system.exitProcess

/**
 * PC checks of the core module (nothing here ships in the app):
 *
 *   gradlew :core:cli --args="server <photo>"                       one real enhancement on the server, with the app's client
 *   gradlew :core:cli --args="update <apk url>"                    the "Update now" download
 *   gradlew :core:cli --args="supabase-public"                     read-only calls: limits, plans
 *   gradlew :core:cli --args="pkce"                                the PKCE challenge against RFC 7636's example
 *   gradlew :core:cli --args="auth-server"                         the sign-in callback server answers a request
 *   gradlew :core:cli --args="zoom-check tools/.work/zoom/oracle.txt"   the zoom arithmetic against Pillow (tools/zoom_oracle.py)
 */
fun main(args: Array<String>) {
    val ok = try {
        when (args.firstOrNull()) {
            "server" -> serverCheck(File(args[1]))
            "update" -> updateCheck(args[1])
            "supabase-public" -> supabasePublic()
            "pkce" -> pkceCheck()
            "auth-server" -> authServerCheck()
            "zoom-check" -> zoomCheck(File(args.getOrElse(1) { "tools/.work/zoom/oracle.txt" }))
            else -> {
                println("usage: server <photo> | supabase-public | pkce | auth-server | zoom-check <oracle file>")
                false
            }
        }
    } catch (e: Throwable) {
        e.printStackTrace()
        false
    }
    exitProcess(if (ok) 0 else 1)
}

internal fun report(name: String, ok: Boolean, detail: String = ""): Boolean {
    println("${if (ok) "PASS" else "FAIL"}  $name${if (detail.isNotEmpty()) "  - $detail" else ""}")
    return ok
}

// ------------------------------------------------------------------------------------------------ the server
private fun serverCheck(photo: File): Boolean {
    val api = EnhanceApi()
    val base = EnhanceApi.baseFrom(Supabase(clientInfo = "boostimise-android-check/0"))
    var ok = report("health", api.health(base).str("status") == "ok", base)
    ok = report("analyze", api.analyze(base, photo, 2).has("recommended")) && ok
    val params = jsonOf("mode" to "auto", "scale" to 2, "strength" to 0.8, "face_enhance" to true, "face_model" to "auto", "color_enhance" to true, "quality" to 95)
    val id = api.submit(base, photo, photo.name, params).str("job_id") ?: return report("submit", false)
    var job: JSONObject? = null
    for (i in 0 until 180) {
        job = api.jobs(base, listOf(id)).getJSONArray("jobs").optJSONObject(0)
        if (job?.str("status") in setOf("completed", "failed", "cancelled")) break
        Thread.sleep(1000)
    }
    ok = report("enhance", job?.str("status") == "completed", "${job?.str("status")}") && ok
    val dir = File("tools/.work/server").apply { deleteRecursively() }
    for (kind in listOf("preview", "jpg", "png")) {
        val f = api.download(base, id, kind, File(dir, kind))
        ok = report("download $kind", f.length() > 0, "${f.length()} bytes") && ok
    }
    api.delete(base, id)
    return ok
}

// ------------------------------------------------------------------------------------------------ the rest
private fun supabasePublic(): Boolean {
    val sb = Supabase(clientInfo = "boostimise-android-check/0")
    val limits = sb.publicLimits()
    var ok = report("app_settings (public limits)", limits.has("guest"), limits.toString())
    val plans = sb.select("plans", "select=id,name,price_cents,currency,billing_interval,daily_limit&is_active=eq.true&order=sort_order")
    ok = report("plans", true, "${plans.length()} active plan(s): " + plans.objects().joinToString { "${it.str("name")} ${it.str("price_cents")} ${it.str("currency")}" }) && ok
    return ok
}

private fun pkceCheck(): Boolean {
    var ok = report("RFC 7636 example", Supabase.challengeFor("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk") ==
        "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM")
    val (v, c) = Supabase.pkcePair()
    ok = report("random pair", v.length in 43..128 && Supabase.challengeFor(v) == c && !v.contains('=') && !c.contains('='), "verifier ${v.length} chars") && ok
    val url = Supabase(clientInfo = "x").googleAuthorizeUrl(Supabase.AUTH_REDIRECT, c)
    ok = report("authorize url", url.startsWith("https://pfdpgttxobqcirfzgrjo.supabase.co/auth/v1/authorize?provider=google") &&
        url.contains("redirect_to=http%3A%2F%2F127.0.0.1%3A53214%2Fauth%2Fcallback") && url.contains("code_challenge_method=s256"), url) && ok
    return ok
}

private fun authServerCheck(): Boolean {
    var got: Map<String, String>? = null
    lateinit var server: AuthCallbackServer
    server = AuthCallbackServer(53214, "intent://done#Intent;scheme=boostimise;package=com.boostimise.enhancer;end") { q ->
        got = q
        Thread { Thread.sleep(200); server.finish(true) }.start()
    }
    server.start()
    try {
        val first = Http.request("GET", "http://127.0.0.1:53214/auth/callback", timeoutMs = 5000)
        var ok = report("first visit (no params) -> hash script page", first.text().contains("location.hash"))
        val r = Http.request("GET", "http://127.0.0.1:53214/auth/callback?code=abc123&state=x%20y", timeoutMs = 10000)
        ok = report("callback with code", got?.get("code") == "abc123" && got?.get("state") == "x y" && r.text().contains("You're signed in"),
            "delivered=$got") && ok
        val again = Http.request("GET", "http://127.0.0.1:53214/auth/callback?code=zzz", timeoutMs = 5000)
        ok = report("a second code is refused", again.text().contains("already used")) && ok
        val nf = try { Http.request("GET", "http://127.0.0.1:53214/other", timeoutMs = 5000); false } catch (e: HttpError) { e.status == 404 }
        return report("other paths are 404", nf) && ok
    } finally {
        server.stop()
    }
}

private fun updateCheck(url: String): Boolean {
    var ok = report("release link is trusted", UpdateDownload.trusted(url))
    val bad = listOf("http://github.com/boostimise-boop/a.apk", "https://github.com/other/a.apk", "https://example.com/a.apk",
        "https://github.com.example.com/boostimise-boop/a.apk", "https://github.com/boostimise-boop/../x/a.apk")
    ok = report("other links are refused", bad.none { UpdateDownload.trusted(it) }) && ok
    var last = 0
    val f = UpdateDownload.fetch(url, File("tools/.work/update/update.apk")) { last = it }
    return report("download", last == 100 && f.length() > 1_000_000, "${f.length()} bytes") && ok
}
