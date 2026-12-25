package app.darkslide.roll

import android.Manifest.permission.READ_MEDIA_IMAGES
import android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Environment
import android.provider.MediaStore
import android.provider.MediaStore.Images.Media
import android.provider.OpenableColumns
import android.util.Size
import app.darkslide.io.FOLDER
import app.darkslide.io.decode
import app.darkslide.io.isTaken
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine

/** What the phone lets the app see of its gallery. */
enum class Access { NONE, CHOSEN, ALL }

/** The phone's gallery and its thumbnails. Nothing here is kept; the blocking calls say so. */
internal object Gallery {
    /** The long side of the thumbnails, px: a third of the owner's screen, and the stand-in of a photo that is being opened. */
    const val SMALL = 512
    val WANTED = arrayOf(READ_MEDIA_IMAGES, READ_MEDIA_VISUAL_USER_SELECTED)
    val images: Uri = Media.getContentUri(MediaStore.VOLUME_EXTERNAL)

    /** Where the app puts its prints, under its present name and its first one. */
    private val PRINTS = listOf("$FOLDER/", "${Environment.DIRECTORY_PICTURES}/Проявка/")
    private const val PICKER = "com.android.providers.media.photopicker"

    fun access(ctx: Context): Access {
        fun has(p: String) = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
        return if (has(READ_MEDIA_IMAGES)) Access.ALL else if (has(READ_MEDIA_VISUAL_USER_SELECTED)) Access.CHOSEN else Access.NONE
    }

    private val COLUMNS = arrayOf(Media._ID, Media.DISPLAY_NAME, Media.SIZE, Media.MIME_TYPE, Media.WIDTH, Media.HEIGHT, Media.ORIENTATION,
        Media.DATE_TAKEN, Media.DATE_MODIFIED, Media.RELATIVE_PATH)

    /** A row of [COLUMNS]; null while the file is still being written. */
    private fun row(c: Cursor): Shot? {
        val name = c.getString(1) ?: return null
        val bytes = c.getLong(2)
        if (bytes <= 0) return null
        val turned = c.getInt(6) % 180 != 0
        val taken = c.getLong(7)
        return Shot(shotKey(name, bytes), item(c.getLong(0)).toString(), name, bytes, c.getString(3), c.getInt(if (turned) 5 else 4),
            c.getInt(if (turned) 4 else 5), if (taken > 0) taken else c.getLong(8) * 1000, c.getLong(0), true,
            isCamera(c.getString(9)))
    }

    private fun item(id: Long): Uri = Media.getContentUri(MediaStore.VOLUME_EXTERNAL, id)

    /**
     * Every photo the app may see and could open, in no order, without the app's own prints. Raw files are left out: they
     * would stand beside their own JPEGs and open nowhere. Null when the gallery does not answer. Blocking.
     */
    fun photos(resolver: ContentResolver): List<Shot>? {
        val where = PRINTS.joinToString(" AND ", "${Media.RELATIVE_PATH} IS NULL OR (", ")") { "${Media.RELATIVE_PATH} != ? COLLATE NOCASE" }
        return resolver.query(images, COLUMNS, where, PRINTS.toTypedArray(), null)?.use { c ->
            ArrayList<Shot>(c.count).also { out -> while (c.moveToNext()) row(c)?.takeIf { isTaken(it.mime) }?.let(out::add) }
        }
    }

    /**
     * The photo has a card in the gallery, but one that [photos] does not list for now: it lies in the phone's trash, or is
     * just being written and has no size. No answer counts as yes: what is kept of a photo goes only when it is surely gone. Blocking.
     */
    fun away(resolver: ContentResolver, id: Long): Boolean = runCatching {
        val all = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        }
        resolver.query(item(id), arrayOf(Media.IS_TRASHED, Media.IS_PENDING, Media.SIZE), all, null)!!.use { c ->
            c.moveToFirst() && (c.getInt(0) != 0 || c.getInt(1) != 0 || c.getLong(2) <= 0)
        }
    }.getOrDefault(true)

    /** What an address says of its photo; null when there is nothing behind it. A provider that refuses throws. Blocking. */
    fun shot(resolver: ContentResolver, uri: Uri): Shot? {
        val id = localId(uri)
        // where the app may ask the gallery itself: it knows name and date, the picker may say «1000000033.jpg»
        if (id != null) runCatching { resolver.query(item(id), COLUMNS, null, null, null)?.use { if (it.moveToFirst()) row(it) else null } }
            .getOrNull()?.let { return if (isPicker(uri)) it.copy(uri = uri.toString(), listed = false) else it }
        var name = uri.lastPathSegment ?: return null
        var bytes = -1L
        var at = 0L
        var w = 0
        var h = 0
        val found = resolver.query(uri, null, null, null, null)?.use { c ->
            fun col(n: String) = c.getColumnIndex(n).takeIf { it >= 0 && !c.isNull(it) }
            if (!c.moveToFirst()) return@use false
            col(OpenableColumns.DISPLAY_NAME)?.let { name = c.getString(it) }
            col(OpenableColumns.SIZE)?.let { bytes = c.getLong(it) }
            col(Media.DATE_TAKEN)?.let { at = c.getLong(it) }
            if (at <= 0) col(Media.DATE_MODIFIED)?.let { at = c.getLong(it) * 1000 }
            val turned = (col(Media.ORIENTATION)?.let(c::getInt) ?: 0) % 180 != 0
            w = col(if (turned) Media.HEIGHT else Media.WIDTH)?.let(c::getInt) ?: 0
            h = col(if (turned) Media.WIDTH else Media.HEIGHT)?.let(c::getInt) ?: 0
            true
        }
        if (found == false) return null
        if (bytes < 0) resolver.openAssetFileDescriptor(uri, "r")?.use { bytes = it.length }
        return Shot(shotKey(name, bytes), uri.toString(), name, bytes, resolver.getType(uri), w, h, if (at > 0) at else System.currentTimeMillis(), id, false)
    }

    fun isPicker(uri: Uri) = uri.authority == MediaStore.AUTHORITY && uri.pathSegments.firstOrNull()?.startsWith("picker") == true

    /** The number of a photo of this phone's gallery behind an address, the picker's included; null for anything else. */
    private fun localId(uri: Uri): Long? {
        if (uri.authority != MediaStore.AUTHORITY) return null
        if (isPicker(uri) && PICKER !in uri.pathSegments) return null            // a photo of a cloud
        return uri.lastPathSegment?.toLongOrNull()
    }

    private val many = Dispatchers.IO.limitedParallelism(4)
    private val first = Dispatchers.IO.limitedParallelism(2)

    /** The system's thumbnail, upright, its long side at most [SMALL]. Ends with the coroutine that waits for it. [now]: before those of a list. */
    suspend fun thumbnail(resolver: ContentResolver, uri: Uri, now: Boolean): Bitmap? = suspendCancellableCoroutine { go ->
        val signal = CancellationSignal()
        go.invokeOnCancellation { signal.cancel() }
        (if (now) first else many).dispatch(EmptyCoroutineContext) {
            var b: Bitmap? = null
            if (go.isActive) b = runCatching { resolver.loadThumbnail(uri, Size(SMALL, SMALL), signal) }.getOrNull()
            if (go.isActive && b == null) b = runCatching { decode(resolver, uri, maxEdge = SMALL).bitmap }.getOrNull()
            // the engine takes plain bitmaps
            if (b != null && b.config != Bitmap.Config.ARGB_8888) b = b.copy(Bitmap.Config.ARGB_8888, false)
            go.resume(b)
        }
    }
}
