package com.boostimise.enhancer.core

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The tiny web server that signing in comes back to (http://127.0.0.1:53214/auth/callback, the address the
 * project's sign-in already allows). It only runs while signing in, only answers this device, and hands the
 * redirect's query (?code=... or ?error=...) to ``onResult`` once. The browser page tells the truth: it waits
 * until the app has turned the code into a session (``finish``).
 */
class AuthCallbackServer(
    private val port: Int,
    /** the page's link back into the app, e.g. "intent://done#Intent;scheme=boostimise;package=...;end" */
    private val returnLink: String,
    private val onResult: (Map<String, String>) -> Unit,
) {
    private val server = ServerSocket(port, 8, InetAddress.getByName("127.0.0.1"))
    @Volatile private var delivered = false
    @Volatile private var stopped = false
    private val done = CountDownLatch(1)
    @Volatile private var outcome: Pair<Boolean, String> = false to "Sign-in was cancelled."

    fun start() {
        thread(name = "auth-callback", isDaemon = true) {
            while (!stopped) {
                val s = try {
                    server.accept()
                } catch (_: Exception) {
                    break
                }
                thread(name = "auth-callback-conn", isDaemon = true) { handle(s) }
            }
        }
    }

    /** The app is done with this sign-in: ``ok`` false carries what went wrong (shown on the page). */
    fun finish(ok: Boolean, message: String = "") {
        outcome = ok to message
        done.countDown()
    }

    /** Stops listening (a request that is being answered is still answered). */
    fun stop() {
        stopped = true
        thread(isDaemon = true) {
            Thread.sleep(2500)
            runCatching { server.close() }
        }
        runCatching { server.close() }
        done.countDown()
    }

    private fun handle(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 10_000
            val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.ISO_8859_1))
            val line = reader.readLine() ?: return
            while (true) {                                    // the headers are not needed
                val h = reader.readLine() ?: break
                if (h.isEmpty()) break
            }
            val parts = line.split(' ')
            val target = if (parts.size >= 2 && parts[0] == "GET") parts[1] else ""
            val path = target.substringBefore('?')
            if (path != "/auth/callback") {
                respond(s, 404, "text/plain; charset=utf-8", "Not found")
                return
            }
            val query = parseQuery(target.substringAfter('?', ""))
            val error = query["error_description"] ?: query["error"]
            when {
                query["code"].isNullOrEmpty() && query["refresh_token"].isNullOrEmpty() && error == null ->
                    respond(s, 200, "text/html; charset=utf-8", page("Signing you in…", "One moment…", "", HASH_SCRIPT))
                error != null -> {
                    deliver(query, wait = false)
                    respond(s, 200, "text/html; charset=utf-8",
                        page("Sign-in failed", esc(error) + "<br><br>Go back to Boostimise and try again.", ERR_ICON, returnScript()))
                }
                else -> {
                    val (ok, message) = deliver(query, wait = true)
                    if (ok) {
                        respond(s, 200, "text/html; charset=utf-8",
                            page("You're signed in", "You can close this window and continue in Boostimise.", OK_ICON, returnScript()))
                    } else {
                        respond(s, 200, "text/html; charset=utf-8",
                            page("Sign-in failed", esc(message) + "<br><br>Go back to Boostimise and try again.", ERR_ICON, returnScript()))
                    }
                }
            }
        }
    }

    private fun deliver(query: Map<String, String>, wait: Boolean): Pair<Boolean, String> {
        if (delivered) return false to "This sign-in link was already used."
        delivered = true
        onResult(query)
        if (wait && !done.await(30, TimeUnit.SECONDS)) return true to ""      // still working: the app shows the result
        return outcome
    }

    private fun returnScript(): String =
        "<script>setTimeout(function(){window.close()},1500);" +
            "setTimeout(function(){location.href='${returnLink.replace("'", "%27")}'},700)</script>"

    private fun respond(s: Socket, status: Int, type: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 $status ${if (status == 200) "OK" else "Not Found"}\r\nContent-Type: $type\r\n" +
            "Content-Length: ${bytes.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
        s.getOutputStream().apply {
            write(head.toByteArray(Charsets.ISO_8859_1))
            write(bytes)
            flush()
        }
    }

    private fun page(title: String, text: String, icon: String, script: String): String {
        val button = if (returnLink.isNotEmpty())
            """<p style="margin-top:20px"><a href="${returnLink.replace("&", "&amp;").replace("\"", "&quot;")}" style="display:inline-block;background:#0062e9;color:#fff;text-decoration:none;font-weight:600;font-size:15px;padding:12px 22px;border-radius:10px">Return to Boostimise</a></p>"""
        else ""
        return """<!doctype html><html lang="en"><head><meta charset="utf-8"><title>$title - Boostimise</title>
<meta name="viewport" content="width=device-width, initial-scale=1"><style>
body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;font-family:system-ui,sans-serif;
background:#fff;color:#0b1730}
main{text-align:center;padding:24px;max-width:360px}h1{font-size:20px;font-weight:600;margin:16px 0 8px}
p{font-size:14px;color:#62748e;line-height:1.5;margin:0}.b{font-weight:700}.b span{color:#0062e9}</style></head>
<body><main>$icon<h1>$title</h1><p>$text</p>$button<p style="margin-top:24px" class="b">Boost<span>imise</span></p></main>$script</body></html>"""
    }

    companion object {
        private const val OK_ICON = """<svg width="40" height="40" viewBox="0 0 24 24" fill="none" stroke="#00bc7d" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="10"/><path d="m9 12 2 2 4-4"/></svg>"""
        private const val ERR_ICON = """<svg width="40" height="40" viewBox="0 0 24 24" fill="none" stroke="#e7000b" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="10"/><path d="M12 8v4"/><path d="M12 16h.01"/></svg>"""
        // Supabase normally answers with ?code= (PKCE); if it ever sends the tokens in the #fragment instead, the
        // page hands them to the app as a query string (fragments never reach a server).
        private const val HASH_SCRIPT = "<script>if(location.hash.length>1&&!location.search){location.replace(location.pathname+'?'+location.hash.slice(1))}</script>"

        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

        fun parseQuery(q: String): Map<String, String> {
            val out = LinkedHashMap<String, String>()
            for (pair in q.split('&')) {
                if (pair.isEmpty()) continue
                val k = URLDecoder.decode(pair.substringBefore('='), "UTF-8")
                val v = URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8")
                if (k !in out) out[k] = v
            }
            return out
        }
    }
}
