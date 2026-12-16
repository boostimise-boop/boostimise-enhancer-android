package com.boostimise.enhancer.core

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.util.UUID

/**
 * The Boostimise enhancement server (boostimise-backend), the same API the website and the Windows app use. Every
 * photo is enhanced there. Blocking calls that throw [HttpError].
 */
class EnhanceApi {
    companion object {
        const val DEFAULT_BASE = "https://bmapi.boostimise.com"

        /** app_settings.api_base (changed there, every app follows), else [DEFAULT_BASE]. Photos only go over HTTPS. */
        fun baseFrom(supabase: Supabase): String {
            val url = try {
                supabase.select("app_settings", "select=api_base&id=eq.1", timeoutMs = 10_000)
                    .optJSONObject(0)?.str("api_base")?.trim()?.trimEnd('/')
            } catch (_: Exception) {
                null
            }
            return if (url != null && url.startsWith("https://")) url else DEFAULT_BASE
        }

        private val TYPES = mapOf("jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "webp" to "image/webp")
    }

    private fun obj(r: Response): JSONObject =
        r.json() as? JSONObject ?: throw HttpError(r.status, "bad_answer", "The server gave an unreadable answer.")

    fun health(base: String): JSONObject = obj(Http.request("GET", "$base/api/health", timeoutMs = 10_000))

    private fun upload(url: String, fields: List<Pair<String, String>>, file: File, name: String): Response {
        val boundary = "----boostimise${UUID.randomUUID().toString().replace("-", "")}"
        val out = ByteArrayOutputStream(file.length().toInt() + 2048)
        fun text(s: String) = out.write(s.toByteArray(Charsets.UTF_8))
        for ((k, v) in fields) text("--$boundary\r\nContent-Disposition: form-data; name=\"$k\"\r\n\r\n$v\r\n")
        val safe = name.replace(Regex("[\"\\r\\n]"), "_")
        val type = TYPES[safe.substringAfterLast('.', "").lowercase()] ?: "application/octet-stream"
        text("--$boundary\r\nContent-Disposition: form-data; name=\"image\"; filename=\"$safe\"\r\nContent-Type: $type\r\n\r\n")
        file.inputStream().use { it.copyTo(out) }
        text("\r\n--$boundary--\r\n")
        return Http.request("POST", url, mapOf("Content-Type" to "multipart/form-data; boundary=$boundary"),
            body = out.toByteArray(), timeoutMs = 120_000)
    }

    /** Analysis and recommended settings for one photo. */
    fun analyze(base: String, file: File, scale: Int): JSONObject =
        obj(upload("$base/api/analyze", listOf("scale" to scale.toString()), file, file.name))

    /** Uploads the photo with its settings (left out = automatic); the answer has the job_id. */
    fun submit(base: String, file: File, name: String, params: JSONObject): JSONObject {
        val fields = params.keys().asSequence().map { it to params.get(it).toString() }.toList()
        return obj(upload("$base/api/enhance", fields, file, name))
    }

    /** {"jobs": [...], "missing": [...]} */
    fun jobs(base: String, ids: List<String>): JSONObject =
        obj(Http.request("GET", "$base/api/jobs?ids=${URLEncoder.encode(ids.joinToString(","), "UTF-8")}", timeoutMs = 15_000))

    fun delete(base: String, id: String) {
        Http.request("DELETE", "$base/api/job/$id", timeoutMs = 15_000)
    }

    /** Saves a finished job's "jpg", "png" or "preview" picture as ``target``. */
    fun download(base: String, id: String, kind: String, target: File): File {
        val path = if (kind == "preview") "preview" else "download?format=$kind"
        target.parentFile?.mkdirs()
        val part = File(target.path + ".part")
        Http.stream("GET", "$base/api/job/$id/$path", timeoutMs = 240_000).use { s ->
            if (s.status != 200) throw Http.errorFrom(s.status, Http.readAll(s.input, 100_000))
            part.outputStream().use { s.input.copyTo(it) }
            val size = s.headers["content-length"]?.toLongOrNull()
            if (size != null && part.length() != size) {
                part.delete()
                throw IOException("the download was cut off")
            }
        }
        if (!part.renameTo(target)) throw IOException("the photo could not be saved")
        return target
    }
}
