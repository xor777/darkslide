package app.darkslide

import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Gainmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import android.view.Choreographer
import app.darkslide.core.State
import app.darkslide.core.UI
import app.darkslide.core.toEngine
import app.darkslide.film.FilmDebug
import app.darkslide.io.Hdr
import app.darkslide.shell.Debug
import app.darkslide.shell.DragEvent
import app.darkslide.shell.Edge
import app.darkslide.shell.Page
import app.darkslide.shell.Panel
import app.darkslide.shell.Perf
import app.darkslide.shell.Sheets
import app.darkslide.shell.Shell
import app.darkslide.shell.renderThumbs
import app.darkslide.shell.sceneSource
import app.darkslide.shell.setPixelRatio
import app.darkslide.stage.Stage
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** True in the debug build: «Ещё» shows the rows for whoever builds the app (the times, «Проверка»). */
const val DEV_BUILD = true

/**
 * Tests without touches. FilmDebug's extras drive the engine past the model (the next change of the model puts its own
 * values back). The extra "ui" drives the interface: commands separated by ";", for example
 *     --es ui "film gold200; select light exposure; set exposure 0.5; sheet more; state"
 * drag <id> <from> <to> moves a value live, one step per frame for 60 frames, between the two edges of 'drag', and commits.
 * engine asks for two thumbnails, the histogram and the render scale and logs what came. mode keypad shows the keypad's rows, mode tape ends them. A name unknown here is looked up in Debug (the modules' commands).
 * state writes one line about the page to the log (tag darkslide).
 * hdr level <0|50|100> sets how much of a photo's brightness layer a saved JPEG keeps. hdr make <name> <one|rgb> [turned] puts
 * a test photo with such a layer into Pictures/DarkslideTest (the night scene, its lamps as the layer, in one channel or in
 * three; turned: stored on its side with the EXIF orientation that stands it up) and logs its address for "io open".
 * hdr read <file name> logs what the layer of a file in the gallery is.
 * hdr screen logs what the bright layer of the screen does and what headroom the display gives. hdr ratio <x> takes the
 * display to give x of headroom (0: what it says), hdr bits <0|8|10|16> and hdr space <p3|srgb> choose the layer's buffers
 * and primaries. hdr window <on|off> makes the interface's own window ask for headroom too. hdr demo [scene] gives the
 * example a brightness layer made of its lamps.
 */
fun debugIntent(intent: Intent) {
    val ui = intent.getStringExtra("ui")
    if (ui == null) { FilmDebug.handle(intent.extras, Stage.engine); return }
    for (line in ui.split(";")) {
        val w = line.trim().split(" ")
        val a = w.getOrNull(1)
        when (w[0]) {
            "" -> Unit
            "film" -> State.applyFilm(a)
            "paper" -> State.setPaper(a)
            "set" -> State.set(a!!, w[2].toDouble())
            "drag" -> drag(a!!, w[2].toDouble(), w[3].toDouble())
            "reset" -> State.reset(a!!)
            "select" -> State.select(a!!, w.getOrNull(2))
            "pick" -> State.pick(a!!)
            "undo" -> State.undo()
            "redo" -> State.redo()
            "setting" -> State.setting(a!!, w[2].let { it.toBooleanStrictOrNull() ?: it.toDoubleOrNull() ?: it })
            "sheet" -> if (a == null) Sheets.close() else Sheets.open(a)
            "hide" -> Stage.hide(true)
            "show" -> Stage.hide(false)
            "note" -> Edge.note(line.trim().drop(5))
            "fail" -> Edge.fail(line.trim().drop(5))
            "state" -> Log.i("darkslide", "state ${State.formula().text} | sel ${State.frame.sel.place}/${State.frame.sel.control} | mode ${Panel.mode}" +
                " | sheet ${Sheets.name} | hidden ${Page.hidden} | frame ${State.frameId} | step ${State.history().i} of ${State.history().steps.size - 1}" +
                " | params ${Stage.engine.getParams().toJson()} | free ${Stage.free} | layout ${Page.layout} | photo ${Stage.engine.imageRect()}")
            "engine" -> Shell.scope.launch {
                val e = Stage.engine
                val pics = e.renderThumbs(listOf(UI.toEngine(State.frame), State.lookFor("e100")!!), 96)
                val h = e.readHistogram()
                e.setPixelRatio(1f)
                val low = e.getRenderScale()
                e.setPixelRatio(2f)
                Log.i("darkslide", "engine thumbs ${pics.map { it?.let { b -> "${b.width}x${b.height} mid ${Integer.toHexString(b.getPixel(b.width / 2, b.height / 2))}" } }}" +
                    " | histogram l ${h.l.sum()} empty ${h.isEmpty} | scale $low, ${e.getRenderScale()}")
            }
            "mode" -> Panel.keypad(a == "keypad")
            "hdr" -> hdr(w.drop(1))
            else -> if (!Debug.run(w[0], w.drop(1).filter { it.isNotEmpty() })) Log.w("darkslide", "unknown command: $line")
        }
    }
}

private fun drag(id: String, from: Double, to: Double) {
    val c = Choreographer.getInstance()
    var i = 0
    UI.emit("drag", DragEvent(true, id))
    fun next() {
        State.set(id, from + (to - from) * i / 60, live = true)
        if (i++ < 60) c.postFrameCallback { next() } else {
            State.commit()
            UI.emit("drag", DragEvent(false, id))
            Log.i("darkslide", "drag done: ${Perf.report()}")
        }
    }
    next()
}

// ---- The brightness layer of a photo (io/Hdr.kt)

private fun hdr(a: List<String>) {
    when (a.firstOrNull()) {
        "level" -> { a.getOrNull(1)?.toIntOrNull()?.let { Hdr.level = it }; Log.i("darkslide", "hdr level ${Hdr.level}") }
        "make" -> Shell.scope.launch(Dispatchers.IO) {
            runCatching { hdrMake(a.getOrNull(1) ?: "hdr-test.jpg", a.getOrNull(2) == "rgb", "turned" in a) }.onFailure { Log.e("darkslide", "hdr make failed", it) }
        }
        "read" -> Shell.scope.launch(Dispatchers.IO) {
            runCatching { hdrRead(a.getOrNull(1).orEmpty()) }.onFailure { Log.e("darkslide", "hdr read failed", it) }
        }
        "window" -> {
            // the window of the interface itself asks for headroom, as a gallery's does
            var c = app.darkslide.stage.attached?.context
            while (c is android.content.ContextWrapper && c !is android.app.Activity) c = c.baseContext
            (c as? android.app.Activity)?.window?.colorMode =
                if (a.getOrNull(1) == "on") android.content.pm.ActivityInfo.COLOR_MODE_HDR else android.content.pm.ActivityInfo.COLOR_MODE_DEFAULT
        }
        "ratio", "bits", "space" -> { FilmDebug.bright(Stage.engine, a[0], a.getOrNull(1).orEmpty()); Stage.engine.requestRender() }
        "screen" -> Stage.engine.let { e ->
            e.requestRender()
            main.postDelayed({ Log.i("darkslide", "hdr screen: ${e.info()["bright"]}; the display gives ${display()}") }, 300)
        }
        "demo" -> {
            // the open example gets a layer: its lamps, up to four times white
            val scene = sceneSource(a.getOrNull(1) ?: "night")
            val lamps = scene.emissive ?: scene.base
            val small = Bitmap.createScaledBitmap(lamps, lamps.width / 4, lamps.height / 4, true)
            scene.base.gainmap = Gainmap(oneChannel(small)).apply { setRatioMax(4f, 4f, 4f); displayRatioForFullHdr = 4f }
            Stage.engine.setSource(scene)
            Stage.engine.requestRender()
        }
        else -> Log.w("darkslide", "hdr: level <n> | make <name> <one|rgb> [turned] | read <file name> | screen | ratio <x> | bits <n> | space <p3|srgb> | window <on|off> | demo [scene]")
    }
}

private val main = android.os.Handler(android.os.Looper.getMainLooper())

/** The headroom the display says it gives now, as a ratio to its white. */
private fun display(): String {
    val d = app.darkslide.stage.attached?.display ?: return "nothing: no view"
    return if (d.isHdrSdrRatioAvailable) "%.3f".format(d.hdrSdrRatio) else "none"
}

private fun images() = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

/** One channel of a picture, its brightness, as the platform holds a layer of one channel. */
private fun oneChannel(b: Bitmap): Bitmap {
    val px = IntArray(b.width * b.height)
    b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
    val out = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ALPHA_8)
    val bytes = ByteBuffer.allocate(out.byteCount)
    for (y in 0 until b.height) for (x in 0 until b.width) {
        val p = px[y * b.width + x]
        bytes.put(y * out.rowBytes + x, ((((p shr 16) and 255) * 54 + ((p shr 8) and 255) * 183 + (p and 255) * 19) shr 8).toByte())
    }
    out.copyPixelsFromBuffer(bytes)
    return out
}

private fun hdrMake(name: String, rgb: Boolean, turned: Boolean) {
    val scene = sceneSource("night")
    val side = Matrix().apply { if (turned) postRotate(-90f) }        // on its side; orientation 6 stands it up again
    val base = Bitmap.createBitmap(scene.base, 0, 0, scene.base.width, scene.base.height, side, false).copy(Bitmap.Config.ARGB_8888, true)
    val lamps = scene.emissive ?: scene.base
    val small = Bitmap.createScaledBitmap(lamps, lamps.width / 4, lamps.height / 4, true)
    val layer = Bitmap.createBitmap(small, 0, 0, small.width, small.height, side, false).copy(Bitmap.Config.ARGB_8888, false)
    base.gainmap = Gainmap(if (rgb) layer else oneChannel(layer)).apply {
        if (rgb) setRatioMax(4f, 3f, 2f) else setRatioMax(4f, 4f, 4f)
        displayRatioForFullHdr = 4f
    }
    val file = File(Shell.app.cacheDir, "hdr-make.jpg")
    file.outputStream().use { check(base.compress(Bitmap.CompressFormat.JPEG, 95, it)) { "the test photo was not packed" } }
    ExifInterface(file).apply {
        if (turned) setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
        setAttribute(ExifInterface.TAG_MAKE, "Darkslide")
        setAttribute(ExifInterface.TAG_MODEL, "test photo")
        setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2026:12:27 12:00:00")
        saveAttributes()
    }
    val resolver = Shell.app.contentResolver
    val uri = resolver.insert(images(), ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, name)
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/DarkslideTest")
    }) ?: error("no place for $name")
    resolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
    file.delete()
    Log.i("darkslide", "hdr made $uri ${hdrFacts(uri)}")
}

private fun hdrRead(name: String) {
    val resolver = Shell.app.contentResolver
    val uri = resolver.query(images(), arrayOf(MediaStore.Images.Media._ID), "${MediaStore.Images.Media.DISPLAY_NAME} = ?", arrayOf(name), "${MediaStore.Images.Media._ID} DESC")
        ?.use { if (it.moveToFirst()) Uri.withAppendedPath(images(), it.getLong(0).toString()) else null }
    Log.i("darkslide", if (uri == null) "hdr read $name: no such file" else "hdr read $name ${hdrFacts(uri)}")
}

/** The size of a file's picture, and of its brightness layer: its numbers and its means over a grid of 4 × 4, row by row. */
private fun hdrFacts(uri: Uri): String {
    val b = ImageDecoder.decodeBitmap(ImageDecoder.createSource(Shell.app.contentResolver, uri)) { d, _, _ -> d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE }
    val g = if (b.hasGainmap()) b.gainmap else null
    val c = g?.gainmapContents ?: return "${b.width}x${b.height} no layer"
    val grid = IntArray(16)
    val n = IntArray(16)
    val px = IntArray(c.width * c.height)
    if (c.config == Bitmap.Config.ALPHA_8) {
        val bytes = ByteBuffer.allocate(c.byteCount)
        c.copyPixelsToBuffer(bytes)
        for (y in 0 until c.height) for (x in 0 until c.width) px[y * c.width + x] = bytes.get(y * c.rowBytes + x).toInt() and 255
    } else {
        c.getPixels(px, 0, c.width, 0, 0, c.width, c.height)
        for (i in px.indices) px[i] = (px[i] shr 8) and 255                   // green
    }
    for (y in 0 until c.height) for (x in 0 until c.width) {
        val cell = (y * 4 / c.height) * 4 + x * 4 / c.width
        grid[cell] += px[y * c.width + x]; n[cell]++
    }
    val colour = c.config != Bitmap.Config.ALPHA_8 && (0 until 64).any { i ->
        val p = c.getPixel((i % 8) * c.width / 8 + c.width / 16, (i / 8) * c.height / 8 + c.height / 16)
        maxOf((p shr 16) and 255, (p shr 8) and 255, p and 255) - minOf((p shr 16) and 255, (p shr 8) and 255, p and 255) > 6
    }
    return "${b.width}x${b.height} layer ${c.width}x${c.height} ${c.config}${if (colour) " in colour" else ""}" +
        " max ${g.ratioMax.joinToString("/") { "%.3f".format(it) }} min ${g.ratioMin.joinToString("/") { "%.3f".format(it) }}" +
        " gamma ${g.gamma.joinToString("/") { "%.2f".format(it) }} full ${"%.3f".format(g.displayRatioForFullHdr)} from ${"%.3f".format(g.minDisplayRatioForHdrTransition)}" +
        " grid ${grid.indices.joinToString(",") { (grid[it] / maxOf(1, n[it])).toString() }}"
}
