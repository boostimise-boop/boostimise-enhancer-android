package com.boostimise.enhancer.core

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URL
import java.security.MessageDigest
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/**
 * The necessary files of the enhancer ("the model pack"): one ZIP in the project's GitHub release, of which a
 * phone downloads only the parts it uses (about 475 MB of the 553 MB), by HTTP range requests. What is
 * downloaded is checked against the pack's manifest, and the manifest against a hash that is part of this app.
 */
object PackInfo {
    const val VERSION = 1
    const val URL = "https://github.com/boostimise-boop/boostimiseios/releases/download/engine-models-1/" +
        "boostimise-engine-models-1.zip"
    const val SIZE = 553_404_769L
    const val MANIFEST_SHA256 = "f6bde84f2bbee814ba47083b67939051368d8ad313b145d906f00a1682b28b02"
}

class PackError(message: String) : Exception(message)

class PackProgress(
    val phase: String,              // connecting | downloading | verifying | done
    val doneBytes: Long,
    val totalBytes: Long,
    val file: String,
    val bytesPerSecond: Double,
)

// ------------------------------------------------------------------------------------------ range sources
/** Bytes of a big file that can be read in parts. */
interface RangeSource {
    val length: Long

    /** Streams the bytes [from, to) to [sink]; throws IOException / HttpError when the connection fails. */
    fun stream(from: Long, to: Long, sink: (ByteArray, Int, Int) -> Unit)
}

fun RangeSource.read(from: Long, len: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream(len)
    stream(from, from + len) { b, off, n -> out.write(b, off, n) }
    val bytes = out.toByteArray()
    if (bytes.size != len) throw IOException("expected $len bytes, got ${bytes.size}")
    return bytes
}

class FileRangeSource(private val file: File) : RangeSource {
    override val length: Long = file.length()
    override fun stream(from: Long, to: Long, sink: (ByteArray, Int, Int) -> Unit) {
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(from)
            val buf = ByteArray(256 * 1024)
            var left = to - from
            while (left > 0) {
                val n = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n < 0) throw IOException("the file ends early")
                sink(buf, 0, n)
                left -= n
            }
        }
    }
}

/**
 * A file on a web server that supports ``Range`` requests. ``url`` may redirect (GitHub sends release assets to a
 * signed address that works for about an hour): the final address is looked up from ``url`` and looked up again
 * when it is old or refused.
 */
class HttpRangeSource private constructor(private val url: String, override val length: Long) : RangeSource {
    private var resolved: String? = null
    private var resolvedAt = 0L

    companion object {
        private const val REDIRECTS = 6
        private const val FRESH_MS = 40 * 60 * 1000L

        /** Finds out where ``url`` ends up and how long the file is (one request of one byte). */
        fun open(url: String, expectedLength: Long? = null): HttpRangeSource {
            val (final, length) = resolve(url)
            val src = HttpRangeSource(url, length)
            src.resolved = final
            src.resolvedAt = System.currentTimeMillis()
            if (expectedLength != null && length != expectedLength) {
                throw PackError("The necessary files on the server are not the expected ones (size $length, expected $expectedLength).")
            }
            return src
        }

        private fun resolve(url: String): Pair<String, Long> {
            var cur = url
            repeat(REDIRECTS) {
                Http.stream("GET", cur, mapOf("Range" to "bytes=0-0"), followRedirects = false).use { s ->
                    when (s.status) {
                        301, 302, 303, 307, 308 -> {
                            val loc = s.headers["location"] ?: throw HttpError(s.status, "redirect", "A redirect without an address")
                            cur = URL(URL(cur), loc).toString()
                        }
                        206 -> {
                            val total = s.headers["content-range"]?.substringAfterLast('/')?.trim()?.toLongOrNull()
                                ?: throw HttpError(206, "range", "The server did not say how big the file is")
                            return cur to total
                        }
                        200 -> throw HttpError(200, "range", "The server does not support downloading in parts")
                        else -> throw Http.errorFrom(s.status, runCatching { Http.readAll(s.input, 1 shl 16) }.getOrDefault(ByteArray(0)))
                    }
                }
            }
            throw HttpError(0, "redirect", "Too many redirects")
        }
    }

    private fun address(force: Boolean): String {
        val now = System.currentTimeMillis()
        val have = resolved
        if (!force && have != null && now - resolvedAt < FRESH_MS) return have
        val (final, _) = resolve(url)
        resolved = final
        resolvedAt = now
        return final
    }

    override fun stream(from: Long, to: Long, sink: (ByteArray, Int, Int) -> Unit) {
        require(from in 0 until to && to <= length) { "bad range $from-$to of $length" }
        var refreshed = false
        while (true) {
            val addr = address(force = refreshed)
            var again = false
            Http.stream("GET", addr, mapOf("Range" to "bytes=$from-${to - 1}"), timeoutMs = 30_000, followRedirects = false).use { s ->
                when (s.status) {
                    206 -> {}
                    200 -> if (from != 0L) throw HttpError(200, "range", "The server does not support downloading in parts")
                    301, 302, 303, 307, 308, 400, 401, 403 -> {     // the address went stale: look it up again, once
                        if (refreshed) throw HttpError(s.status, "refused", "The download address was refused (${s.status})")
                        refreshed = true
                        again = true
                    }
                    else -> throw Http.errorFrom(s.status, runCatching { Http.readAll(s.input, 1 shl 16) }.getOrDefault(ByteArray(0)))
                }
                if (!again) {
                    val buf = ByteArray(128 * 1024)
                    var left = to - from
                    while (left > 0) {
                        val n = s.input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                        if (n < 0) throw IOException("the connection ended early")
                        sink(buf, 0, n)
                        left -= n
                    }
                }
            }
            if (!again) return
        }
    }
}

// ------------------------------------------------------------------------------------------------- zip
class ZipItem(
    val name: String, val method: Int, val compressedSize: Long, val size: Long, val localHeaderOffset: Long,
) {
    val baseName: String get() = name.substringAfterLast('/')
}

/** Reads the table of contents (the "central directory") of a ZIP from its last bytes, so only that is downloaded. */
object ZipReader {
    private fun u16(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    private fun u32(b: ByteArray, o: Int) = u16(b, o).toLong() or (u16(b, o + 2).toLong() shl 16)
    private fun u64(b: ByteArray, o: Int) = u32(b, o) or (u32(b, o + 4) shl 32)

    fun entries(src: RangeSource): List<ZipItem> {
        val total = src.length
        val tailLen = minOf(total, 70_000L).toInt()
        val tail = src.read(total - tailLen, tailLen)
        var e = tail.size - 22
        while (e >= 0 && u32(tail, e) != 0x06054b50L) e--
        if (e < 0) throw PackError("This is not a ZIP file.")
        var entries = u16(tail, e + 10).toLong()
        var cdSize = u32(tail, e + 12)
        var cdOffset = u32(tail, e + 16)
        if (cdOffset == 0xFFFFFFFFL || cdSize == 0xFFFFFFFFL || entries == 0xFFFFL) {       // ZIP64
            val loc = e - 20
            if (loc < 0 || u32(tail, loc) != 0x07064b50L) throw PackError("The ZIP's table of contents could not be read.")
            val rec = src.read(u64(tail, loc + 8), 56)
            if (u32(rec, 0) != 0x06064b50L) throw PackError("The ZIP's table of contents could not be read.")
            entries = u64(rec, 32)
            cdSize = u64(rec, 40)
            cdOffset = u64(rec, 48)
        }
        if (cdSize > 16 * 1024 * 1024) throw PackError("The ZIP's table of contents is too large.")
        val cd = src.read(cdOffset, cdSize.toInt())
        val out = ArrayList<ZipItem>()
        var p = 0
        while (p + 46 <= cd.size && u32(cd, p) == 0x02014b50L) {
            val method = u16(cd, p + 10)
            var csize = u32(cd, p + 20)
            var usize = u32(cd, p + 24)
            val nameLen = u16(cd, p + 28)
            val extraLen = u16(cd, p + 30)
            val commentLen = u16(cd, p + 32)
            var offset = u32(cd, p + 42)
            val name = String(cd, p + 46, nameLen, Charsets.UTF_8)
            var x = p + 46 + nameLen
            val xEnd = x + extraLen
            while (x + 4 <= xEnd) {                                                     // the ZIP64 extra field
                val id = u16(cd, x)
                val len = u16(cd, x + 2)
                if (id == 1) {
                    var q = x + 4
                    if (usize == 0xFFFFFFFFL) { usize = u64(cd, q); q += 8 }
                    if (csize == 0xFFFFFFFFL) { csize = u64(cd, q); q += 8 }
                    if (offset == 0xFFFFFFFFL) { offset = u64(cd, q) }
                }
                x += 4 + len
            }
            if (!name.endsWith("/")) out += ZipItem(name, method, csize, usize, offset)
            p += 46 + nameLen + extraLen + commentLen
        }
        return out
    }

    /** Where the (compressed) data of ``item`` starts: after its local header, whose lengths can differ from the table's. */
    fun dataStart(src: RangeSource, item: ZipItem): Long {
        val h = src.read(item.localHeaderOffset, 30)
        if (u32(h, 0) != 0x04034b50L) throw PackError("The ZIP is damaged (${item.name}).")
        return item.localHeaderOffset + 30 + u16(h, 26) + u16(h, 28)
    }

    /** A small entry in memory. */
    fun readAll(src: RangeSource, item: ZipItem): ByteArray {
        require(item.compressedSize < 64 * 1024 * 1024) { "too large for memory" }
        val raw = src.read(dataStart(src, item), item.compressedSize.toInt())
        return when (item.method) {
            0 -> raw
            8 -> InflaterInputStream(raw.inputStream(), Inflater(true)).use { it.readBytes() }
            else -> throw PackError("The ZIP uses a compression method that is not supported (${item.method}).")
        }
    }
}

// ----------------------------------------------------------------------------------------------- files
object PackFiles {
    fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun readManifest(dir: File): JSONObject? = try {
        val f = File(dir, "manifest.json")
        if (f.isFile && sha256(f) == PackInfo.MANIFEST_SHA256) JSONObject(f.readText()) else null
    } catch (_: Exception) {
        null
    }

    /** The files of the pack for these models (manifest keys), plus the self-test file. */
    fun filesFor(manifest: JSONObject, keys: List<String>): List<String> {
        val models = manifest.getJSONObject("models")
        val names = LinkedHashSet<String>()
        for (k in keys) names += models.getJSONObject(k).getString("file")
        manifest.str("selftest")?.let { names += it }
        return names.toList()
    }

    private fun verifiedFile(dir: File) = File(dir, "verified.json")

    private fun verified(dir: File): JSONObject = try {
        JSONObject(verifiedFile(dir).readText())
    } catch (_: Exception) {
        JSONObject()
    }

    private fun markVerified(dir: File, name: String, size: Long) {
        val v = verified(dir)
        v.put(name, size)
        val tmp = File(dir, "verified.json.tmp")
        tmp.writeText(v.toString())
        verifiedFile(dir).delete()
        tmp.renameTo(verifiedFile(dir))
    }

    /** Names of the files that were checked against the manifest when they were downloaded. */
    fun verifiedNames(dir: File): Set<String> = verified(dir).keys().asSequence().toSet()

    fun isInstalled(dir: File, keys: List<String>): Boolean {
        val manifest = readManifest(dir) ?: return false
        val v = verified(dir)
        return try {
            filesFor(manifest, keys).all { name ->
                val size = manifest.getJSONObject("files").getJSONObject(name).getLong("size")
                File(dir, name).let { it.isFile && it.length() == size } && v.optLong(name, -1) == size
            }
        } catch (_: Exception) {
            false
        }
    }

    internal fun mark(dir: File, name: String, size: Long) = markVerified(dir, name, size)
}

/** Downloads, checks and keeps the files of the pack. */
class PackInstaller(private val dir: File, private val open: () -> RangeSource) {
    private val chunkRetries = 8

    /**
     * Makes sure the files for ``keys`` are in [dir]. ``cancel`` is polled while downloading. Files that are
     * there and were checked before are kept; an interrupted download continues where it stopped.
     */
    fun install(keys: List<String>, onProgress: (PackProgress) -> Unit, cancel: () -> Boolean = { false }) {
        dir.mkdirs()
        onProgress(PackProgress("connecting", 0, 0, "", 0.0))
        val src = open()
        val items = ZipReader.entries(src).associateBy { it.baseName }
        val mItem = items["manifest.json"] ?: throw PackError("The necessary files are not in the download.")
        val mBytes = ZipReader.readAll(src, mItem)
        if (PackFiles.sha256(mBytes) != PackInfo.MANIFEST_SHA256) {
            throw PackError("The list of necessary files is not the one this app expects.")
        }
        val manifest = JSONObject(String(mBytes, Charsets.UTF_8))
        File(dir, "manifest.json").writeBytes(mBytes)
        val infos = manifest.getJSONObject("files")
        val verified = PackFiles.verifiedNames(dir)
        val todo = PackFiles.filesFor(manifest, keys).filter { name ->
            val size = infos.getJSONObject(name).getLong("size")
            !(File(dir, name).let { it.isFile && it.length() == size } && verified.contains(name))
        }
        val total = todo.sumOf { (items[it] ?: throw PackError("$it is not in the download.")).compressedSize }
        val needDisk = total + todo.sumOf { infos.getJSONObject(it).getLong("size") } / 4 + 64L * 1024 * 1024
        if (todo.isNotEmpty() && dir.usableSpace in 1 until needDisk) {
            throw PackError("This phone is low on storage: ${needDisk / 1_000_000} MB are needed.")
        }
        var done = 0L
        val started = System.currentTimeMillis()
        var lastReport = 0L
        fun report(phase: String, file: String, force: Boolean = false) {
            val now = System.currentTimeMillis()
            if (!force && now - lastReport < 250) return
            lastReport = now
            val secs = maxOf(0.001, (now - started) / 1000.0)
            onProgress(PackProgress(phase, done, total, file, done / secs))
        }
        for (name in todo) {
            val item = items.getValue(name)
            val info = infos.getJSONObject(name)
            fetch(src, item, name, info.getLong("size"), info.getString("sha256"), cancel,
                onBytes = { n -> done += n; report("downloading", name) },
                onVerify = { report("verifying", name, force = true) })
            PackFiles.mark(dir, name, info.getLong("size"))
        }
        report("done", "", force = true)
    }

    private fun fetch(
        src: RangeSource, item: ZipItem, name: String, size: Long, sha: String, cancel: () -> Boolean,
        onBytes: (Long) -> Unit, onVerify: () -> Unit,
    ) {
        val part = File(dir, "$name.part")
        val start = ZipReader.dataStart(src, item)
        val csize = item.compressedSize
        var have = if (part.isFile) part.length() else 0L
        if (have > csize) {
            part.delete()
            have = 0
        }
        if (have > 0) onBytes(have)
        RandomAccessFile(part, "rw").use { raf ->
            raf.seek(have)
            var attempt = 0
            while (have < csize) {
                if (cancel()) throw Cancelled()
                try {
                    src.stream(start + have, start + csize) { b, off, n ->
                        if (cancel()) throw Cancelled()
                        raf.write(b, off, n)
                        have += n
                        onBytes(n.toLong())
                    }
                } catch (e: Cancelled) {
                    throw e
                } catch (e: Exception) {
                    if (e !is IOException && e !is HttpError) throw e
                    if (e is HttpError && e.status in 400..499 && e.status !in setOf(408, 429)) throw e
                    attempt++
                    if (attempt > chunkRetries) throw e
                    var waited = 0L
                    val wait = minOf(30_000L, 1000L shl (attempt - 1))
                    while (waited < wait) {
                        if (cancel()) throw Cancelled()
                        Thread.sleep(200)
                        waited += 200
                    }
                }
            }
        }
        onVerify()
        val target = File(dir, name)
        val tmp = File(dir, "$name.tmp")
        when (item.method) {
            0 -> {
                if (part.length() != size || PackFiles.sha256(part) != sha) {
                    part.delete()
                    throw PackError("$name was not downloaded correctly. Please try again.")
                }
                target.delete()
                if (!part.renameTo(target)) throw PackError("$name could not be saved.")
            }
            8 -> {
                part.inputStream().use { raw ->
                    InflaterInputStream(raw, Inflater(true)).use { z -> tmp.outputStream().use { z.copyTo(it, 256 * 1024) } }
                }
                part.delete()
                if (tmp.length() != size || PackFiles.sha256(tmp) != sha) {
                    tmp.delete()
                    throw PackError("$name was not downloaded correctly. Please try again.")
                }
                target.delete()
                if (!tmp.renameTo(target)) throw PackError("$name could not be saved.")
            }
            else -> throw PackError("The download uses a compression method that is not supported.")
        }
    }
}
