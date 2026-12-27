package app.darkslide.io

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Process
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlin.coroutines.cancellation.CancellationException

val FOLDER = "${Environment.DIRECTORY_PICTURES}/Darkslide"

/** A decoded photo; [reduced] when it is smaller than the file, which is [w] × [h] upright. */
class Photo(val bitmap: Bitmap, val reduced: Boolean, val w: Int, val h: Int)

/** A file that is not opened, and why: "type", "broken", "heavy" or "big". [name]: its type, "TIFF". */
class Refused(val why: String, val name: String? = null, cause: Throwable? = null) : IOException("refused: $why $name", cause)

/** The photo for the screen, checked against [MAX_BYTES] and [MAX_PIXELS]; throws [Refused]. Blocking. */
fun openPhoto(resolver: ContentResolver, uri: Uri): Photo {
    var file: String? = uri.lastPathSegment
    var bytes = -1L
    runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst()) { it.getString(0)?.let { n -> file = n }; if (!it.isNull(1)) bytes = it.getLong(1) }
        }
    }
    if (bytes < 0) resolver.openAssetFileDescriptor(uri, "r")?.use { bytes = it.length }
    val mime = resolver.getType(uri) ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(file?.substringAfterLast('.', "")?.lowercase())
    if (bytes > MAX_BYTES) throw Refused("heavy", typeName(mime, file))
    return try {
        decode(resolver, uri, maxEdge = PREVIEW_EDGE) { type, w, h ->
            if (!isTaken(type)) throw Refused("type", typeName(type, file))
            if (w.toLong() * h > MAX_PIXELS) throw Refused("big", typeName(type, file))
        }
    } catch (e: ImageDecoder.DecodeException) {
        // a format the platform does not know fails in the same way as a damaged file of one it does
        throw Refused(if (isTaken(mime)) "broken" else "type", typeName(mime, file), e)
    }
}

/**
 * Decodes upright (ImageDecoder applies the EXIF orientation) into sRGB, on white where the file is transparent. The brightness
 * layer of an HDR photo comes with the bitmap, turned and scaled as the picture is (Bitmap.getGainmap). [check] may throw. Blocking.
 */
fun decode(
    resolver: ContentResolver,
    uri: Uri,
    maxEdge: Int = Int.MAX_VALUE,
    maxPixels: Long = Long.MAX_VALUE,
    check: (mime: String?, w: Int, h: Int) -> Unit = { _, _, _ -> },
): Photo {
    var reduced = false
    var full = Dim(0, 0)
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
        full = Dim(info.size.width, info.size.height)
        check(info.mimeType, full.w, full.h)
        val size = fit(full.w, full.h, maxEdge, maxPixels)
        reduced = size != full
        if (reduced) decoder.setTargetSize(size.w, size.h)
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        // the look is made for an opaque picture; a JPEG always is one
        if (info.mimeType != "image/jpeg") decoder.setPostProcessor { it.drawColor(Color.WHITE, PorterDuff.Mode.DST_OVER); PixelFormat.OPAQUE }
    }
    if (bitmap.config == Bitmap.Config.ARGB_8888) return Photo(bitmap, reduced, full.w, full.h)
    // 16-bit files decode to half floats; the engine takes eight bits
    val plain = bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: throw IOException("no memory for the photo")
    if (bitmap.hasGainmap() && !plain.hasGainmap()) plain.gainmap = bitmap.gainmap       // the brightness layer goes with the picture (Hdr.kt)
    bitmap.recycle()
    return Photo(plain, reduced, full.w, full.h)
}

/** Lets a long write be left: throws as soon as [off] says so. */
private class Leaving(private val out: OutputStream, private val off: () -> Boolean) : OutputStream() {
    /** What the file refused first. Bitmap.compress keeps it to itself and only says false. */
    var refused: IOException? = null
        private set
    override fun write(b: Int) { check(); tried { out.write(b) } }
    override fun write(b: ByteArray, from: Int, n: Int) { check(); tried { out.write(b, from, n) } }
    override fun flush() = tried { out.flush() }
    override fun close() = out.close()
    private fun check() { if (off()) throw IOException("stopped") }
    private inline fun tried(write: () -> Unit) = try { write() } catch (e: IOException) { if (refused == null) refused = e; throw e }
}

/**
 * Packs the picture with its facts into [file]. JPEG at quality 95 (sRGB) or PNG. A JPEG takes the picture's brightness layer
 * with it (Bitmap.getGainmap; the platform writes an Ultra HDR file); true when the file has one. Blocking; [off] stops it
 * with a CancellationException.
 */
fun pack(file: File, bitmap: Bitmap, png: Boolean, facts: PhotoFacts?, off: () -> Boolean): Boolean {
    var refused: IOException? = null
    fun once(): Boolean {
        val out = Leaving(file.outputStream().buffered(1 shl 16), off)
        return try {
            out.use {
                if (png) {
                    writePng(it, bitmap.width, bitmap.height) { px, y, n -> bitmap.getPixels(px, 0, bitmap.width, 0, y, bitmap.width, n) }
                    true
                } else bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)
            }
        } catch (e: IOException) {
            if (off()) throw CancellationException("stopped")
            throw e
        } finally {
            refused = out.refused
        }
    }
    var bright = !png && bitmap.hasGainmap()
    var ok = once()
    if (off()) throw CancellationException("stopped")
    if (!ok && bright && refused == null) {
        // a layer the platform does not pack must not cost the picture: the file is an ordinary one then
        Log.w("darkslide", "the picture was not packed with its brightness layer; packing it without")
        bitmap.gainmap = null
        bright = false
        ok = once()
        if (off()) throw CancellationException("stopped")
    }
    if (!ok) throw IOException("the picture could not be packed", refused)
    writeFacts(file, facts, bitmap.width, bitmap.height)
    return bright
}

/**
 * Puts a packed file into Pictures/Darkslide. It is invisible to others until it is whole; [seal] is asked right before
 * that: false gives it up. [taken]: when it was shot; [zoned]: the file names the time zone of that. Leaves nothing behind on failure. Blocking.
 */
fun publish(resolver: ContentResolver, file: File, name: String, png: Boolean, taken: Long?, zoned: Boolean, seal: () -> Boolean): Uri {
    val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    val uri = resolver.insert(collection, ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, name)
        put(MediaStore.Images.Media.MIME_TYPE, if (png) "image/png" else "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH, FOLDER)
        taken?.let { put(MediaStore.Images.Media.DATE_TAKEN, it) }
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }) ?: throw IOException("MediaStore gave no place for $name")
    try {
        (resolver.openOutputStream(uri) ?: throw IOException("cannot write $name")).use { out -> file.inputStream().use { it.copyTo(out, 1 shl 16) } }
        // The system takes DATE_TAKEN from the file alone, whatever is asked for above. A shooting date without a time zone it
        // believes only within a day of the file's own time, and reads the zone off the difference: so that is the shooting time.
        if (taken != null && !zoned) runCatching {
            val path = resolver.query(uri, arrayOf(MediaStore.Images.Media.DATA), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
            if (path == null || !File(path).setLastModified(taken)) Log.w("darkslide", "the time of $name was not set")
        }.onFailure { Log.w("darkslide", "the time of $name was not set", it) }
        if (!seal()) throw CancellationException("stopped")
        val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
        if (resolver.update(uri, done, null, null) != 1) throw IOException("cannot publish $name")
    } catch (e: Throwable) {
        runCatching { resolver.delete(uri, null, null) }
        throw e
    }
    return uri
}

/** Without a permission MediaStore lists only what this install has saved. */
fun savedNames(resolver: ContentResolver): List<String> = resolver.query(
    MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), arrayOf(MediaStore.Images.Media.DISPLAY_NAME),
    "${MediaStore.Images.Media.RELATIVE_PATH} = ?", arrayOf("$FOLDER/"), null,
)?.use { c -> buildList { while (c.moveToNext()) c.getString(0)?.let(::add) } } ?: emptyList()

/**
 * Takes away what a process left behind that died while it saved: its packed files, and the one that others do not see yet
 * because it was not whole. Before the first save of this process. Blocking.
 */
fun tidy(app: Context) {
    val born = System.currentTimeMillis() - (SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime())
    // «temp…tmp» is ExifInterface's own copy of a file it writes into
    app.cacheDir.listFiles { f -> f.lastModified() < born && (f.name.startsWith("save") && f.name.endsWith(".tmp") || f.name.startsWith("temp") && f.name.endsWith("tmp")) }
        .orEmpty().forEach { Log.i("darkslide", "left by a save that did not end: ${it.name}"); it.delete() }
    runCatching {
        val all = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val pending = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_ONLY)
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.Images.Media.RELATIVE_PATH} = ? AND ${MediaStore.Images.Media.OWNER_PACKAGE_NAME} = ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf("$FOLDER/", app.packageName))
        }
        val ids = app.contentResolver.query(all, arrayOf(MediaStore.Images.Media._ID), pending, null)?.use { c -> buildList { while (c.moveToNext()) add(c.getLong(0)) } }.orEmpty()
        for (id in ids) { Log.i("darkslide", "left by a save that did not end: the unfinished file $id"); app.contentResolver.delete(ContentUris.withAppendedId(all, id), null, null) }
    }.onFailure { Log.w("darkslide", "unfinished files were not looked for", it) }
}
