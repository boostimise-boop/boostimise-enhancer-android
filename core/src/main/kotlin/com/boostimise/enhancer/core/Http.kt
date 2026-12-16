package com.boostimise.enhancer.core

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** A request that failed: status 0 = no answer (offline, timeout), else the HTTP status. */
class HttpError(val status: Int, val code: String, override val message: String, val body: Any? = null) :
    Exception(message)

/** An upload, download or wait that was cancelled. */
class Cancelled : Exception("cancelled")

class Response(val status: Int, val headers: Map<String, String>, val data: ByteArray) {
    fun text(): String = String(data, Charsets.UTF_8)
    fun json(): Any? = parseJson(text())
}

/** An open response whose body is read by the caller (downloads). Always close it. */
class Stream(val status: Int, val headers: Map<String, String>, val input: InputStream, private val conn: HttpURLConnection) :
    AutoCloseable {
    override fun close() {
        try {
            input.close()
        } catch (_: IOException) {
        }
        conn.disconnect()
    }
}

/** HTTP over the platform's own connections (HttpURLConnection): the same code runs on a phone and on a PC. */
object Http {
    @Volatile
    var userAgent: String = "Boostimise-Android"
    private val UNREACHABLE = setOf(502, 503, 504, 520, 521, 522, 523, 524, 525, 526, 530)

    private fun open(
        method: String, url: String, headers: Map<String, String>, payload: ByteArray?, timeoutMs: Int,
        follow: Boolean,
    ): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = timeoutMs
        c.readTimeout = timeoutMs
        c.instanceFollowRedirects = follow
        c.useCaches = false
        c.setRequestProperty("User-Agent", userAgent)
        c.setRequestProperty("Accept-Encoding", "identity")      // exact sizes and byte ranges
        for ((k, v) in headers) c.setRequestProperty(k, v)
        if (payload != null) {
            c.doOutput = true
            c.setFixedLengthStreamingMode(payload.size)
            c.outputStream.use { it.write(payload) }
        }
        return c
    }

    private fun headersOf(c: HttpURLConnection): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for ((k, v) in c.headerFields) if (k != null && v.isNotEmpty()) out[k.lowercase()] = v.last()
        return out
    }

    /** One request; throws [HttpError] for a non-2xx answer or when there is no answer at all. */
    fun request(
        method: String, url: String, headers: Map<String, String> = emptyMap(), body: ByteArray? = null,
        json: Any? = null, timeoutMs: Int = 30_000, followRedirects: Boolean = true,
    ): Response {
        var hdrs = headers
        var payload = body
        if (json != null) {
            payload = json.toString().toByteArray(Charsets.UTF_8)
            hdrs = hdrs + ("Content-Type" to "application/json")
        }
        val c = try {
            open(method, url, hdrs, payload, timeoutMs, followRedirects)
        } catch (e: IOException) {
            throw HttpError(0, "network", e.message ?: e.javaClass.simpleName)
        }
        try {
            val status = try {
                c.responseCode
            } catch (e: IOException) {
                throw HttpError(0, "network", e.message ?: e.javaClass.simpleName)
            }
            val data = try {
                (if (status < 400) c.inputStream else c.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
            } catch (e: IOException) {
                throw HttpError(0, "network", e.message ?: e.javaClass.simpleName)
            }
            val resp = Response(status, headersOf(c), data)
            if (status !in 200..299 && !(!followRedirects && status in 300..399)) throw errorFrom(status, data)
            return resp
        } finally {
            c.disconnect()
        }
    }

    /** A request whose body is read by the caller. Non-2xx answers are returned, not thrown (the caller decides). */
    fun stream(
        method: String, url: String, headers: Map<String, String> = emptyMap(), timeoutMs: Int = 30_000,
        followRedirects: Boolean = false,
    ): Stream {
        val c = try {
            open(method, url, headers, null, timeoutMs, followRedirects)
        } catch (e: IOException) {
            throw HttpError(0, "network", e.message ?: e.javaClass.simpleName)
        }
        try {
            val status = c.responseCode
            val input = (if (status < 400) c.inputStream else c.errorStream) ?: ByteArray(0).inputStream()
            return Stream(status, headersOf(c), input, c)
        } catch (e: IOException) {
            c.disconnect()
            throw HttpError(0, "network", e.message ?: e.javaClass.simpleName)
        }
    }

    /** Reads the error out of the body: {"error": {"code", "message"}}, {"code", "message"} (Supabase REST),
     *  {"error", "error_description"} / {"msg"} (Supabase Auth). */
    fun errorFrom(status: Int, data: ByteArray): HttpError {
        val body = try {
            parseJson(String(data, Charsets.UTF_8))
        } catch (_: Exception) {
            null
        }
        var code = "http_error"
        var message = "Request failed ($status)"
        if (status in UNREACHABLE) {
            code = "unreachable"
            message = "The server can't be reached right now ($status)"
        }
        if (body is JSONObject) {
            val err = body.opt("error")
            if (err is JSONObject) {
                code = err.str("code") ?: code
                message = err.str("message") ?: message
            } else {
                val errText = if (err == null || err == JSONObject.NULL) null else err.toString()
                code = body.str("error_code") ?: body.str("code") ?: errText ?: code
                message = body.str("message") ?: body.str("msg") ?: body.str("error_description") ?: errText ?: message
            }
        }
        return HttpError(status, code, message, body)
    }

    fun readAll(input: InputStream, limit: Int = Int.MAX_VALUE): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > limit) throw IOException("the answer is too large")
        }
        return out.toByteArray()
    }
}
