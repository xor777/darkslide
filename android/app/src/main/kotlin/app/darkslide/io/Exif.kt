package app.darkslide.io

import android.content.ContentResolver
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.CRC32
import kotlin.math.abs

/**
 * What a photo says of itself and the saved file repeats. Left out: what describes the old pixels (orientation, size,
 * thumbnail, colour space, focal plane), the maker's private note and XMP (it may announce an HDR layer the file has not).
 */
class PhotoFacts(val tags: Map<String, String>, val exposure: Pair<Int, Int>?, val taken: Long?) {
    /** The photo names the time zone it was shot in. */
    val zoned get() = isZone(tags[ExifInterface.TAG_OFFSET_TIME_ORIGINAL])
}

private val COPIED = listOf(
    ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_IMAGE_DESCRIPTION, ExifInterface.TAG_ARTIST, ExifInterface.TAG_COPYRIGHT,
    ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED,
    ExifInterface.TAG_OFFSET_TIME_ORIGINAL, ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
    ExifInterface.TAG_SUBSEC_TIME_ORIGINAL, ExifInterface.TAG_SUBSEC_TIME_DIGITIZED,
    ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_EXPOSURE_PROGRAM, ExifInterface.TAG_EXPOSURE_MODE,
    ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, ExifInterface.TAG_SENSITIVITY_TYPE, ExifInterface.TAG_RECOMMENDED_EXPOSURE_INDEX,
    ExifInterface.TAG_STANDARD_OUTPUT_SENSITIVITY,
    ExifInterface.TAG_SHUTTER_SPEED_VALUE, ExifInterface.TAG_APERTURE_VALUE, ExifInterface.TAG_BRIGHTNESS_VALUE,
    ExifInterface.TAG_EXPOSURE_BIAS_VALUE, ExifInterface.TAG_MAX_APERTURE_VALUE, ExifInterface.TAG_METERING_MODE,
    ExifInterface.TAG_LIGHT_SOURCE, ExifInterface.TAG_FLASH, ExifInterface.TAG_WHITE_BALANCE, ExifInterface.TAG_SCENE_CAPTURE_TYPE,
    ExifInterface.TAG_SUBJECT_DISTANCE, ExifInterface.TAG_SUBJECT_DISTANCE_RANGE, ExifInterface.TAG_DIGITAL_ZOOM_RATIO,
    ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, ExifInterface.TAG_SENSING_METHOD,
    ExifInterface.TAG_LENS_MAKE, ExifInterface.TAG_LENS_MODEL, ExifInterface.TAG_LENS_SPECIFICATION, ExifInterface.TAG_LENS_SERIAL_NUMBER,
    ExifInterface.TAG_BODY_SERIAL_NUMBER, ExifInterface.TAG_CAMERA_OWNER_NAME,
    ExifInterface.TAG_GPS_VERSION_ID, ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF,
    ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_LONGITUDE_REF, ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF,
    ExifInterface.TAG_GPS_TIMESTAMP, ExifInterface.TAG_GPS_DATESTAMP, ExifInterface.TAG_GPS_IMG_DIRECTION, ExifInterface.TAG_GPS_IMG_DIRECTION_REF,
    ExifInterface.TAG_GPS_SPEED, ExifInterface.TAG_GPS_SPEED_REF, ExifInterface.TAG_GPS_TRACK, ExifInterface.TAG_GPS_TRACK_REF,
    ExifInterface.TAG_GPS_DOP, ExifInterface.TAG_GPS_H_POSITIONING_ERROR, ExifInterface.TAG_GPS_MAP_DATUM, ExifInterface.TAG_GPS_PROCESSING_METHOD,
)

private val ZONE = Regex("""[+-]\d\d:\d\d""")
internal fun isZone(offset: String?) = offset != null && ZONE.matches(offset)

private fun stamp() = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US)

/** "2025:08:14 18:21:05" with "+03:00" (without: the phone's own zone) to milliseconds; null when it is no date. */
internal fun takenAt(date: String?, offset: String?): Long? {
    if (date == null || !date.any { it in '1'..'9' }) return null
    val f = stamp().apply {
        isLenient = false
        if (isZone(offset)) timeZone = TimeZone.getTimeZone("GMT$offset")
    }
    return runCatching { f.parse(date)?.time }.getOrNull()
}

/** Never fails: a photo without EXIF simply says nothing. Blocking. */
fun readFacts(resolver: ContentResolver, uri: Uri): PhotoFacts? = runCatching {
    val e = resolver.openInputStream(uri)?.use { ExifInterface(it) } ?: return null
    val tags = LinkedHashMap<String, String>()
    for (t in COPIED) e.getAttribute(t)?.takeIf { it.isNotBlank() }?.let { tags[t] = it }
    // where the system hides the place from an app it blanks the numbers and leaves 0°, 0°: that is no place at all
    if (e.latLong == null || e.latLong!!.all { it == 0.0 }) tags.keys.removeAll { it.startsWith("GPS") }
    if (ExifInterface.TAG_DATETIME_ORIGINAL !in tags) e.getAttribute(ExifInterface.TAG_DATETIME)?.let { tags[ExifInterface.TAG_DATETIME_ORIGINAL] = it }
    val exposure = e.getAttributeBytes(ExifInterface.TAG_EXPOSURE_TIME)?.let { rational(it, e.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0)) }
    PhotoFacts(tags, exposure, takenAt(tags[ExifInterface.TAG_DATETIME_ORIGINAL], tags[ExifInterface.TAG_OFFSET_TIME_ORIGINAL]))
}.getOrNull()

/** Eight bytes of a file whose byte order is not told: the order is the one that gives [value]. */
internal fun rational(bytes: ByteArray, value: Double): Pair<Int, Int>? {
    if (bytes.size != 8 || value <= 0) return null
    for (order in listOf(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) {
        val b = ByteBuffer.wrap(bytes).order(order)
        val n = b.getInt(0)
        val d = b.getInt(4)
        if (n > 0 && d > 0 && abs(n.toDouble() / d - value) <= value * 1e-6) return n to d
    }
    return null
}

@Suppress("UNUSED_PARAMETER")
private fun copyName(dir: File, name: String) = name.startsWith("temp") && name.endsWith("tmp")

/** Writes [facts] into a finished JPEG or PNG of [w] × [h]. Blocking. */
fun writeFacts(file: File, facts: PhotoFacts?, w: Int, h: Int) {
    val e = ExifInterface(file)
    facts?.tags?.forEach { (t, v) -> e.setAttribute(t, v) }
    val now = Date()
    e.setAttribute(ExifInterface.TAG_DATETIME, stamp().format(now))
    e.setAttribute(ExifInterface.TAG_OFFSET_TIME, SimpleDateFormat("XXX", Locale.US).format(now).replace("Z", "+00:00"))
    e.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
    e.setAttribute(ExifInterface.TAG_COLOR_SPACE, ExifInterface.COLOR_SPACE_S_RGB.toString())
    e.setAttribute(ExifInterface.TAG_PIXEL_X_DIMENSION, w.toString())
    e.setAttribute(ExifInterface.TAG_PIXEL_Y_DIMENSION, h.toString())
    val tmp = File(System.getProperty("java.io.tmpdir") ?: ".")
    val before = tmp.list(::copyName).orEmpty().toSet()
    // it copies the file to «temp…tmp» first and leaves that copy behind when room runs out
    try { e.saveAttributes() } catch (x: Throwable) { tmp.listFiles { d, n -> copyName(d, n) && n !in before }?.forEach { it.delete() }; throw x }
    facts?.exposure?.let { (n, d) -> patchExposure(file, n, d) }
    patchPictureList(file)
}

/**
 * A JPEG with a brightness layer is two pictures in one file and a list of them (MPF) in the first. ExifInterface puts its
 * block before all else of the first picture and leaves the list as it was: the second picture is still found, its distance
 * is counted from the list itself, but the size of the first is the old one. The true one goes in here.
 */
private fun patchPictureList(file: File) = RandomAccessFile(file, "rw").use { f ->
    if (f.length() < 4 || f.readUnsignedShort() != 0xFFD8) return@use
    var at = 2L
    while (at + 12 < f.length()) {
        f.seek(at)
        val marker = f.readUnsignedShort()
        val size = f.readUnsignedShort()
        if (marker == 0xFFDA || marker shr 8 != 0xFF) return@use               // the picture begins
        if (marker == 0xFFE2 && size > 16) {
            val body = ByteArray(size - 2)
            f.readFully(body)
            if (String(body, 0, 4, Charsets.US_ASCII) == "MPF\u0000") {
                val list = body.copyOfRange(4, body.size)
                val (where, true_) = firstSize(list, at + 8, f.length()) ?: return@use
                f.seek(at + 8 + where)
                f.write(ByteBuffer.allocate(4).order(orderOf(list)).putInt(true_).array())
                return@use
            }
        }
        at += size + 2L
    }
}

private fun orderOf(tiff: ByteArray) = if (tiff[0] == 'I'.code.toByte()) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN

/**
 * In the list of pictures [list], which stands at [at] of a file of [length] bytes: where the size of the first picture is
 * written, and what it is: the first one ends where the second begins. Null when the list is not of two pictures, points
 * outside the file or says the truth already.
 */
internal fun firstSize(list: ByteArray, at: Long, length: Long): Pair<Int, Int>? {
    if (list.size < 8) return null
    val b = ByteBuffer.wrap(list).order(orderOf(list))
    val ifd = b.getInt(4)
    if (ifd < 8 || ifd + 2 > list.size) return null
    val count = b.getShort(ifd).toInt() and 0xFFFF
    val entry = (0 until count).map { ifd + 2 + it * 12 }.firstOrNull { it + 12 <= list.size && (b.getShort(it).toInt() and 0xFFFF) == 0xB002 } ?: return null
    val pictures = b.getInt(entry + 4) / 16
    val table = b.getInt(entry + 8)
    if (pictures != 2 || table < 8 || table + 32 > list.size) return null
    val second = at + (b.getInt(table + 16 + 8).toLong() and 0xFFFFFFFFL)        // counted from the list's first byte
    if (second <= at + list.size || second + (b.getInt(table + 16 + 4).toLong() and 0xFFFFFFFFL) > length) return null
    return if (b.getInt(table + 4).toLong() == second) null else (table + 4) to second.toInt()
}

/** ExifInterface keeps the exposure time in ten thousandths, which makes 1/10000 of 1/8000: the photo's own fraction goes in after it. */
private fun patchExposure(file: File, n: Int, d: Int) = RandomAccessFile(file, "rw").use { f ->
    val png = f.readInt() == 0x89504E47.toInt()
    var at = if (png) 8L else 2L
    while (at + 12 < f.length()) {
        f.seek(at)
        if (png) {
            val size = f.readInt()
            val type = f.readInt()
            if (type == 0x49444154) return@use                                 // IDAT: the picture begins
            if (type == 0x65584966) {                                          // eXIf
                val chunk = ByteArray(size + 4)
                f.seek(at + 4); f.readFully(chunk)
                val tiff = chunk.copyOfRange(4, chunk.size)
                if (!setExposure(tiff, n, d)) return@use
                tiff.copyInto(chunk, 4)
                f.seek(at + 4); f.write(chunk)
                f.writeInt(CRC32().apply { update(chunk) }.value.toInt())
                return@use
            }
            at += size + 12L
        } else {
            val marker = f.readUnsignedShort()
            val size = f.readUnsignedShort()
            if (marker == 0xFFDA || marker shr 8 != 0xFF) return@use           // the picture begins
            if (marker == 0xFFE1 && size > 16) {
                val body = ByteArray(size - 2)
                f.readFully(body)
                if (String(body, 0, 4, Charsets.US_ASCII) == "Exif") {
                    val tiff = body.copyOfRange(6, body.size)
                    if (setExposure(tiff, n, d)) { f.seek(at + 4 + 6); f.write(tiff) }
                    return@use
                }
            }
            at += size + 2L
        }
    }
}

/** Puts n/d into the ExposureTime of a TIFF block; false when it has none. */
internal fun setExposure(tiff: ByteArray, n: Int, d: Int): Boolean {
    val b = ByteBuffer.wrap(tiff).order(if (tiff[0] == 'I'.code.toByte()) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
    fun entry(ifd: Int, tag: Int): Int? {
        if (ifd < 8 || ifd + 2 > tiff.size) return null
        val count = b.getShort(ifd).toInt() and 0xFFFF
        return (0 until count).map { ifd + 2 + it * 12 }.firstOrNull { it + 12 <= tiff.size && (b.getShort(it).toInt() and 0xFFFF) == tag }
    }
    val exif = entry(b.getInt(4), 0x8769) ?: return false
    val time = entry(b.getInt(exif + 8), 0x829A) ?: return false
    val at = b.getInt(time + 8)
    if (b.getShort(time + 2).toInt() != 5 || at < 8 || at + 8 > tiff.size) return false
    b.putInt(at, n).putInt(at + 4, d)
    return true
}
