package app.darkslide

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import android.view.Choreographer
import app.darkslide.core.State
import app.darkslide.core.UI
import app.darkslide.core.toEngine
import app.darkslide.film.FilmDebug
import app.darkslide.shell.Debug
import app.darkslide.shell.DragEvent
import app.darkslide.shell.Edge
import app.darkslide.shell.Page
import app.darkslide.shell.Panel
import app.darkslide.shell.Perf
import app.darkslide.shell.Sheets
import app.darkslide.shell.Shell
import app.darkslide.shell.renderThumbs
import app.darkslide.shell.setPixelRatio
import app.darkslide.stage.Stage
import kotlinx.coroutines.launch
import java.io.File
import kotlin.concurrent.thread

/**
 * Tests without touches. FilmDebug's extras drive the engine past the model (the next change of the model puts its own
 * values back). The extra "ui" drives the interface: commands separated by ";", for example
 *     --es ui "film gold200; select light exposure; set exposure 0.5; sheet more; state"
 * The extras model, glow, tableFilter, dither and tableDelay of FilmDebug count with "ui" too, and come before its commands.
 * light <file name> writes what decodedLight() found, a list in JSON, into the app's external files folder.
 * drag <id> <from> <to> moves a value live, one step per frame for 60 frames, between the two edges of 'drag', and commits.
 * engine asks for two thumbnails, the histogram and the render scale and logs what came. mode keypad shows the keypad's rows, mode tape ends them. A name unknown here is looked up in Debug (the modules' commands).
 * state writes one line about the page to the log (tag darkslide).
 */
private var started = false

/**
 * Once in a process, when the page is ready: a build made with -Pmodel=profile draws the films by their measured profiles
 * from the start, also after the system has ended the process and brings the page back. The extra "model" still changes it.
 */
fun debugStart() {
    if (started) return
    started = true
    try {
        val meta = Shell.app.packageManager.getApplicationInfo(Shell.app.packageName, PackageManager.GET_META_DATA).metaData
        if (meta?.getString("darkslide.model") != "profile") return
        if (FilmDebug.model(Bundle().apply { putString("model", "profile") }, Stage.engine)) UI.emit("engine", "model")
    } catch (e: Exception) {
        Log.w("darkslide", "the build's own model was not set", e)
    }
}

fun debugIntent(intent: Intent) {
    // thumbnails and neighbours are kept by the model they were drawn by: they look again
    if (FilmDebug.model(intent.extras, Stage.engine)) UI.emit("engine", "model")
    intent.getStringExtra("light")?.let { name ->
        thread { File(Shell.app.getExternalFilesDir(null), File(name).name).writeText(decodedLight().joinToString(",", "[", "]")) }
    }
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
