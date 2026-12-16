package com.boostimise.enhancer

import android.app.Application
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.max

class ImportError(message: String) : Exception(message)

/** The photo's EXIF orientation (1 = upright). */
internal fun readOrientation(f: File): Int = try {
    ExifInterface(f.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
} catch (_: Exception) {
    ExifInterface.ORIENTATION_NORMAL
}

/** The turn / mirror that makes a photo stored with this EXIF orientation upright; null when it already is. */
internal fun orientationMatrix(orientation: Int): Matrix? {
    val m = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.setScale(-1f, 1f)
        ExifInterface.ORIENTATION_ROTATE_180 -> m.setRotate(180f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> { m.setRotate(180f); m.postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_TRANSPOSE -> { m.setRotate(90f); m.postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_90 -> m.setRotate(90f)
        ExifInterface.ORIENTATION_TRANSVERSE -> { m.setRotate(-90f); m.postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_270 -> m.setRotate(-90f)
        else -> return null
    }
    return m
}

/** The user's photos in and out: copies of picked photos, thumbnails, the viewer's bitmaps, saving and sharing results. */
class Photos(private val app: Application) {
    val dir = File(app.filesDir, "photos").apply { mkdirs() }
    private val resolver get() = app.contentResolver

    data class Imported(val file: File, val name: String, val size: Long, val width: Int, val height: Int)

    /** Leftovers of an earlier run (the queue starts empty). */
    fun clearOld() {
        dir.listFiles()?.forEach { it.delete() }
        File(app.cacheDir, "share").deleteRecursively()
    }

    // ------------------------------------------------------------------------------------------ import
    private fun displayName(uri: Uri): String {
        try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() }?.let { return it }
            }
        } catch (_: Exception) {
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "photo"
    }

    private fun sniff(f: File): String? {
        val b = ByteArray(12)
        val n = try { f.inputStream().use { it.read(b) } } catch (_: IOException) { -1 }
        if (n < 12) return null
        fun at(i: Int) = b[i].toInt() and 0xFF
        return when {
            at(0) == 0xFF && at(1) == 0xD8 && at(2) == 0xFF -> "jpg"
            at(0) == 0x89 && at(1) == 0x50 && at(2) == 0x4E && at(3) == 0x47 -> "png"
            at(0) == 'R'.code && at(1) == 'I'.code && at(2) == 'F'.code && at(3) == 'F'.code &&
                at(8) == 'W'.code && at(9) == 'E'.code && at(10) == 'B'.code && at(11) == 'P'.code -> "webp"
            else -> null
        }
    }

    /** Copies a picked photo into the app (JPG / PNG / WEBP as they are, other formats converted to JPG). */
    suspend fun import(uri: Uri): Imported = withContext(Dispatchers.IO) {
        val name = displayName(uri)
        try {
            importNamed(uri, name)
        } catch (e: ImportError) {
            throw ImportError("$name: ${e.message}")
        }
    }

    private fun importNamed(uri: Uri, name: String): Imported {
        val part = File(dir, "${UUID.randomUUID()}.part")
        var size = 0L
        try {
            val input = resolver.openInputStream(uri) ?: throw ImportError("The file can't be read.")
            input.use { src ->
                part.outputStream().use { out ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val n = src.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        size += n
                        if (size > MAX_UPLOAD_MB * 1024 * 1024) throw ImportError("File is too large (max ${MAX_UPLOAD_MB.toInt()} MB).")
                    }
                }
            }
        } catch (e: ImportError) {
            part.delete()
            throw e
        } catch (e: Exception) {
            part.delete()
            throw ImportError("The file can't be read.")
        }
        if (size == 0L) {
            part.delete()
            throw ImportError("The file is empty.")
        }
        var kind = sniff(part)
        var outName = name
        var file: File
        if (kind == null) {                                    // HEIC, AVIF, GIF, BMP ...: converted to JPG
            val bmp = decodeAny(part) ?: run {
                part.delete()
                throw ImportError("Unsupported file type. Please use JPG, JPEG, PNG or WEBP.")
            }
            file = File(dir, "${UUID.randomUUID()}.jpg")
            file.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            bmp.recycle()
            part.delete()
            size = file.length()
            outName = name.substringBeforeLast('.', name) + ".jpg"
            kind = "jpg"
        } else {
            file = File(dir, "${UUID.randomUUID()}.$kind")
            if (!part.renameTo(file)) throw ImportError("The file can't be read.")
        }
        val (w, h) = displaySize(file) ?: run {
            file.delete()
            throw ImportError("The file can't be read.")
        }
        return Imported(file, outName, size, w, h)
    }

    private fun decodeAny(f: File): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= 28) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(f)) { d, _, _ -> d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE }
        } else {
            BitmapFactory.decodeFile(f.path)
        }
    } catch (_: Throwable) {
        null
    }

    private fun orientation(f: File): Int = readOrientation(f)

    /** The photo's size as it is shown (EXIF orientation applied, like a browser's naturalWidth / naturalHeight). */
    fun displaySize(f: File): Pair<Int, Int>? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        val o8 = orientation(f)
        val swap = o8 == ExifInterface.ORIENTATION_ROTATE_90 || o8 == ExifInterface.ORIENTATION_ROTATE_270 ||
            o8 == ExifInterface.ORIENTATION_TRANSPOSE || o8 == ExifInterface.ORIENTATION_TRANSVERSE
        return if (swap) o.outHeight to o.outWidth else o.outWidth to o.outHeight
    }

    // ----------------------------------------------------------------------------------------- bitmaps
    private fun matrixFor(orientation: Int): Matrix? = orientationMatrix(orientation)

    /** A bitmap of at most ``maxSide`` px on its long side, EXIF orientation applied. Worker thread. */
    fun decode(file: File, maxSide: Int): Bitmap? {
        try {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, o)
            if (o.outWidth <= 0 || o.outHeight <= 0) return null
            var sample = 1
            while (max(o.outWidth, o.outHeight) / (sample * 2) >= maxSide) sample *= 2
            val raw = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }) ?: return null
            val m = matrixFor(orientation(file)) ?: Matrix()
            val k = maxSide.toFloat() / max(raw.width, raw.height)
            if (k < 1f) m.postScale(k, k)
            if (m.isIdentity) return raw
            val out = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
            if (out !== raw) raw.recycle()
            return out
        } catch (_: OutOfMemoryError) {
            return null
        } catch (_: Exception) {
            return null
        }
    }

    suspend fun thumbnail(file: File, px: Int = 240): ImageBitmap? = withContext(Dispatchers.IO) { decode(file, px)?.asImageBitmap() }

    suspend fun display(file: File, maxSide: Int = 2048): ImageBitmap? = withContext(Dispatchers.IO) { decode(file, maxSide)?.asImageBitmap() }

    // ---------------------------------------------------------------------------------------- saving
    /** Saves a result in the phone's Pictures/Boostimise folder (shown in the gallery). Returns where. */
    suspend fun saveImage(src: File, displayName: String, mime: String): Uri = withContext(Dispatchers.IO) {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Boostimise")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: throw IOException("The photo could not be saved.")
        try {
            resolver.openOutputStream(uri)?.use { out -> src.inputStream().use { it.copyTo(out, 256 * 1024) } }
                ?: throw IOException("The photo could not be saved.")
            val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        uri
    }

    /** All results in one ZIP, in the phone's Downloads folder. */
    suspend fun saveZip(entries: List<Pair<String, File>>, displayName: String): Uri = withContext(Dispatchers.IO) {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, displayName)
            put(MediaStore.Downloads.MIME_TYPE, "application/zip")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IOException("The ZIP could not be saved.")
        try {
            resolver.openOutputStream(uri)?.use { writeZip(entries, it) } ?: throw IOException("The ZIP could not be saved.")
            val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        uri
    }

    private fun writeZip(entries: List<Pair<String, File>>, out: OutputStream) {
        val used = HashSet<String>()
        ZipOutputStream(out.buffered(256 * 1024)).use { z ->
            z.setLevel(Deflater.BEST_SPEED)                      // photos are compressed already
            for ((name, file) in entries) {
                val stem = name.substringBeforeLast('.', name)
                val ext = if (name.contains('.')) "." + name.substringAfterLast('.') else ""
                var entry = stem + ext
                var n = 2
                while (!used.add(entry.lowercase())) entry = "${stem}_${n++}$ext"
                z.putNextEntry(ZipEntry(entry))
                file.inputStream().use { it.copyTo(z, 256 * 1024) }
                z.closeEntry()
            }
        }
    }

    /** A content address other apps can read, for the share sheet. */
    suspend fun shareUri(src: File, displayName: String): Uri = withContext(Dispatchers.IO) {
        val folder = File(app.cacheDir, "share").apply { mkdirs() }
        folder.listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 3_600_000) it.delete() }
        val copy = File(folder, displayName.replace(Regex("[^\\w .()-]"), "_"))
        src.copyTo(copy, overwrite = true)
        FileProvider.getUriForFile(app, "${app.packageName}.files", copy)
    }
}
