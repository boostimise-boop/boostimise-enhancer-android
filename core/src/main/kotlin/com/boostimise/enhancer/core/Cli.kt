package com.boostimise.enhancer.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.system.exitProcess

/**
 * PC checks of the core module (nothing here ships in the app):
 *
 *   gradlew :core:cli --args="ort-replay tools/.work/ortrec"      the model runner against recorded Python results
 *   gradlew :core:cli --args="zip-list <url>"                      the table of contents of the pack, by range requests
 *   gradlew :core:cli --args="pack-test <url> <dir> [model ...]"   download + check the pack files into <dir>
 *   gradlew :core:cli --args="supabase-public"                     read-only calls: limits, plans
 *   gradlew :core:cli --args="pkce"                                the PKCE challenge against RFC 7636's example
 *   gradlew :core:cli --args="auth-server"                         the sign-in callback server answers a request
 *   gradlew :core:cli --args="zoom-check tools/.work/zoom/oracle.txt"   the zoom arithmetic against Pillow (tools/zoom_oracle.py)
 */
fun main(args: Array<String>) {
    val ok = try {
        when (args.firstOrNull()) {
            "ort-replay" -> ortReplay(File(args.getOrElse(1) { "tools/.work/ortrec" }))
            "zip-list" -> zipList(args.getOrElse(1) { PackInfo.URL })
            "pack-test" -> packTest(args[1], File(args[2]), args.drop(3).ifEmpty { DEFAULT_KEYS })
            "supabase-public" -> supabasePublic()
            "pkce" -> pkceCheck()
            "auth-server" -> authServerCheck()
            "zoom-check" -> zoomCheck(File(args.getOrElse(1) { "tools/.work/zoom/oracle.txt" }))
            else -> {
                println("usage: ort-replay <dir> | zip-list <url> | pack-test <url> <dir> [models] | supabase-public | pkce | auth-server | zoom-check <oracle file>")
                false
            }
        }
    } catch (e: Throwable) {
        e.printStackTrace()
        false
    }
    exitProcess(if (ok) 0 else 1)
}

private val DEFAULT_KEYS = listOf("realesr-general-x4v3", "realesr-general-dni", "retinaface", "parsenet", "codeformer", "gfpgan")

internal fun report(name: String, ok: Boolean, detail: String = ""): Boolean {
    println("${if (ok) "PASS" else "FAIL"}  $name${if (detail.isNotEmpty()) "  - $detail" else ""}")
    return ok
}

// ---------------------------------------------------------------------------------------------- ort-replay
private fun ortReplay(dir: File): Boolean {
    val bridge = OrtBridge()
    val idMap = HashMap<Int, Int>()          // recorded session id -> this runner's id
    var all = true
    var runs = 0
    val outDir = File(dir, "replay-out").apply { deleteRecursively(); mkdirs() }
    for ((n, line) in File(dir, "session.jsonl").readLines().withIndex()) {
        val rec = JSONObject(line)
        when (rec.getString("op")) {
            "create" -> {
                val req = JSONObject(rec.getJSONObject("req").toString())
                req.put("model", File(req.getString("model")).path)
                req.optJSONObject("inits")?.let { it.put("file", File(dir, it.getString("file")).path) }
                val resp = JSONObject(bridge.create(req.toString()))
                val want = rec.getJSONObject("resp")
                val good = resp.optBoolean("ok") && sameMeta(resp.getJSONArray("inputs"), want.getJSONArray("inputs")) &&
                    sameMeta(resp.getJSONArray("outputs"), want.getJSONArray("outputs"))
                all = report("create #${rec.getInt("seq")} ${File(req.getString("model")).name}" +
                    (if (req.optJSONObject("inits") != null) " +blend" else ""), good,
                    if (good) "${resp.optInt("ms")} ms" else resp.optString("error", "inputs/outputs differ: ${resp.optJSONArray("inputs")} vs ${want.optJSONArray("inputs")}")) && all
                if (resp.optBoolean("ok")) idMap[want.getInt("id")] = resp.getInt("id")
            }
            "run" -> {
                val req = JSONObject(rec.getJSONObject("req").toString())
                req.put("id", idMap.getValue(req.getInt("id")))
                for (f in req.getJSONArray("feeds").objects()) f.put("file", File(dir, f.getString("file")).path)
                req.put("out_dir", outDir.path).put("tag", "r$n")
                val resp = JSONObject(bridge.run(req.toString()))
                val want = rec.getJSONObject("resp").getJSONArray("outputs").objects()
                val got = resp.optJSONArray("outputs")?.objects() ?: emptyList()
                var good = resp.optBoolean("ok") && got.size == want.size
                val notes = ArrayList<String>()
                if (good) for ((g, w) in got.zip(want)) {
                    val (okOut, note) = compareTensor(g, File(dir, w.getString("file")), w)
                    good = good && okOut
                    notes += "${w.getString("name")}: $note"
                }
                runs++
                all = report("run    #${rec.getInt("seq")}", good, if (good) "${resp.optInt("ms")} ms; ${notes.joinToString("; ")}"
                else resp.optString("error", notes.joinToString("; "))) && all
            }
            "close" -> {
                idMap[rec.getInt("id")]?.let { bridge.close(it) }
            }
        }
    }
    bridge.closeAll()
    println(if (all) "ort-replay: all $runs runs match" else "ort-replay: MISMATCHES")
    return all
}

private fun sameMeta(a: JSONArray, b: JSONArray): Boolean {
    if (a.length() != b.length()) return false
    for (i in 0 until a.length()) {
        val x = a.getJSONObject(i)
        val y = b.getJSONObject(i)
        if (x.getString("name") != y.getString("name") || x.getString("type") != y.getString("type")) return false
        if (x.getJSONArray("shape").toString() != y.getJSONArray("shape").toString()) return false
    }
    return true
}

private fun compareTensor(got: JSONObject, wantFile: File, want: JSONObject): Pair<Boolean, String> {
    if (got.getString("dtype") != want.getString("dtype") || got.getJSONArray("shape").toString() != want.getJSONArray("shape").toString()) {
        return false to "type/shape ${got.getString("dtype")}${got.getJSONArray("shape")} vs ${want.getString("dtype")}${want.getJSONArray("shape")}"
    }
    val a = ByteBuffer.wrap(File(got.getString("file")).readBytes()).order(ByteOrder.LITTLE_ENDIAN)
    val b = ByteBuffer.wrap(wantFile.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
    if (a.capacity() != b.capacity()) return false to "size ${a.capacity()} vs ${b.capacity()}"
    return when (val dt = got.getString("dtype")) {
        "float32" -> {
            var max = 0.0
            var ref = 0.0
            for (i in 0 until a.capacity() / 4) {
                val x = a.getFloat(i * 4).toDouble()
                val y = b.getFloat(i * 4).toDouble()
                max = maxOf(max, Math.abs(x - y))
                ref = maxOf(ref, Math.abs(y))
            }
            (max <= 2e-3 * maxOf(1.0, ref)) to "max diff %.2e (of %.2f)".format(max, ref)
        }
        "int64" -> {
            var same = 0
            val n = a.capacity() / 8
            for (i in 0 until n) if (a.getLong(i * 8) == b.getLong(i * 8)) same++
            (same >= n * 0.98) to "$same/$n equal"
        }
        else -> {
            val n = a.capacity()
            var same = 0
            for (i in 0 until n) if (a.get(i) == b.get(i)) same++
            (same >= n * 0.99) to "$dt $same/$n equal"
        }
    }
}

// ------------------------------------------------------------------------------------------------ the pack
private fun zipList(url: String): Boolean {
    val src = HttpRangeSource.open(url)
    println("size: ${src.length} bytes")
    var ok = true
    for (e in ZipReader.entries(src)) {
        println("  %-42s method %d  %12d -> %12d  header at %d".format(e.name, e.method, e.compressedSize, e.size, e.localHeaderOffset))
    }
    if (url == PackInfo.URL) ok = report("pack size", src.length == PackInfo.SIZE, "${src.length}")
    return ok
}

private fun packTest(url: String, dir: File, keys: List<String>): Boolean {
    val started = System.currentTimeMillis()
    var last = ""
    val installer = PackInstaller(dir) { HttpRangeSource.open(url) }
    installer.install(keys, { p ->
        val line = "${p.phase} ${p.file} ${p.doneBytes / 1_000_000}/${p.totalBytes / 1_000_000} MB"
        if (line != last && (p.phase != "downloading" || p.doneBytes % 5 == 0L)) {
            last = line
            println("  $line  (${"%.1f".format(p.bytesPerSecond / 1e6)} MB/s)")
        }
    })
    val installed = PackFiles.isInstalled(dir, keys)
    val manifest = PackFiles.readManifest(dir)
    var allSha = manifest != null
    if (manifest != null) {
        for (name in PackFiles.filesFor(manifest, keys)) {
            val want = manifest.getJSONObject("files").getJSONObject(name).getString("sha256")
            val have = PackFiles.sha256(File(dir, name))
            if (want != have) allSha = false
        }
    }
    println("took ${(System.currentTimeMillis() - started) / 1000.0} s")
    return report("pack installed", installed && allSha, "${File(dir, "manifest.json").length()} byte manifest")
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
