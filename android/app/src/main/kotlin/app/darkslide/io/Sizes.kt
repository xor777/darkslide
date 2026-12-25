package app.darkslide.io

import kotlin.math.pow
import kotlin.math.sqrt

/** The long edge the screen works with. */
const val PREVIEW_EDGE = 4096
/** What is refused at opening (spec 9.2). */
const val MAX_PIXELS = 64_000_000L
const val MAX_BYTES = 40L * 1024 * 1024
/** What a file is reduced to when the phone has no memory for the whole photo. */
const val SAFE_PIXELS = 24_000_000L

data class Dim(val w: Int, val h: Int)

/** Fits a picture under a long edge and a pixel count, keeping its proportions; never enlarges. */
fun fit(w: Int, h: Int, maxEdge: Int = Int.MAX_VALUE, maxPixels: Long = Long.MAX_VALUE): Dim {
    val pixels = w.toLong() * h
    var k = 1.0
    if (maxOf(w, h) > maxEdge) k = maxEdge.toDouble() / maxOf(w, h)
    if (pixels * k.pow(2) > maxPixels) k = sqrt(maxPixels.toDouble() / pixels)
    if (k >= 1.0) return Dim(w, h)
    return Dim((w * k).toInt().coerceAtLeast(1), (h * k).toInt().coerceAtLeast(1))
}

/** The preview already holds every pixel a file of this long edge needs (0: the whole photo). */
fun previewIsEnough(reduced: Boolean, exportEdge: Int) = !reduced || exportEdge in 1..PREVIEW_EDGE

private val NUMBER = Regex("""^darkslide_.*_(\d{4,})(?: \(\d+\))?\.(?:jpg|png)$""")

/** One more than the counter and than the highest number among the files already saved. */
fun nextNumber(counter: Int, names: List<String>): Int =
    maxOf(counter, names.mapNotNull { NUMBER.find(it)?.groupValues?.get(1)?.toIntOrNull() }.maxOrNull() ?: 0) + 1

fun fileName(film: String, paper: String?, number: Int, png: Boolean): String =
    "darkslide_${film}_${paper ?: "slide"}_${number.toString().padStart(4, '0')}.${if (png) "png" else "jpg"}"

private val TAKEN = setOf("image/jpeg", "image/png", "image/webp", "image/heic", "image/heif", "image/avif", "image/bmp", "image/gif",
    "image/heic-sequence", "image/heif-sequence", "image/vnd.wap.wbmp")

/** Raw files are not among them: the platform would develop them by a rule of its own. */
fun isTaken(mime: String?) = mime?.lowercase() in TAKEN

/** A short name for a refused file: "TIFF", "DNG", "PDF"; null when nothing is known. */
fun typeName(mime: String?, file: String?): String? {
    val known = when (val m = mime?.lowercase()) {
        null, "", "application/octet-stream" -> null
        "image/x-adobe-dng" -> "DNG"
        "image/svg+xml" -> "SVG"
        "image/jpg" -> "JPEG"
        else -> m.substringAfter('/').removePrefix("x-").substringBefore('-').substringBefore('+')
    }
    val name = known ?: file?.substringAfterLast('.', "")
    return name?.uppercase()?.takeIf { it.length in 2..5 }
}
