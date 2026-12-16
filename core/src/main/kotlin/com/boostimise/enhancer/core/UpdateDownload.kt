package com.boostimise.enhancer.core

import java.io.File
import java.io.IOException
import java.net.URI

/** The download of a newer APK. */
object UpdateDownload {
    /** An APK from our own GitHub releases or website, over HTTPS. */
    fun trusted(url: String): Boolean {
        val u = runCatching { URI(url) }.getOrNull() ?: return false
        val path = u.path ?: return false
        if (u.scheme != "https" || u.userInfo != null || u.port != -1 || !path.lowercase().endsWith(".apk") || ".." in path) return false
        return when (u.host) {
            "github.com" -> path.startsWith("/boostimise-boop/")
            "boostimise.com", "www.boostimise.com" -> true
            else -> false
        }
    }

    /** Saves it as ``target``, telling ``onPercent`` how far it is. Blocking. */
    fun fetch(url: String, target: File, onPercent: (Int) -> Unit): File {
        target.parentFile?.mkdirs()
        val part = File(target.path + ".part")
        Http.stream("GET", url, timeoutMs = 60_000, followRedirects = true).use { s ->
            if (s.status != 200) throw IOException("the download answered ${s.status}")
            val total = s.headers["content-length"]?.toLongOrNull() ?: 0L
            var done = 0L
            var shown = 0
            part.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = s.input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    val percent = if (total > 0) (done * 100 / total).toInt() else 0
                    if (percent != shown) {
                        shown = percent
                        onPercent(percent)
                    }
                }
            }
            if (total > 0 && done != total) throw IOException("the download was cut off")
        }
        target.delete()
        if (!part.renameTo(target)) throw IOException("the update could not be saved")
        return target
    }
}
