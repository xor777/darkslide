package app.darkslide.shell

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.KeyEvent
import app.darkslide.core.CommitEvent
import app.darkslide.core.HistoryEvent
import app.darkslide.core.Json
import app.darkslide.core.LoadInfo
import app.darkslide.core.ModelEnv
import app.darkslide.core.ModelStorage
import app.darkslide.core.SettingEvent
import app.darkslide.core.State
import app.darkslide.core.UI
import app.darkslide.feel.Feel
import app.darkslide.films.FilmViews
import app.darkslide.films.Lenta
import app.darkslide.films.Thumbs
import app.darkslide.io.Io
import app.darkslide.roll.Roll
import app.darkslide.ruler.Ruler
import app.darkslide.stage.Proba
import app.darkslide.stage.Stage
import app.darkslide.views.Kadry
import app.darkslide.views.Views
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

private const val TAG = "darkslide"
private const val HAND = "hand"

/** Bus event 'busy': why is export, proba, develop, tween, hold, open or lost. */
data class BusyEvent(val on: Boolean, val why: String)
/**
 * Bus event 'ready', once per process, after every init. [own]: what State.dumpOwn() left of an open own photo. [ownKey] and
 * [storedKey]: which frame of the roll that is, and which one State.storedOwn() is.
 */
data class ReadyEvent(val info: LoadInfo, val own: Any?, val ownKey: String?, val storedKey: String?)

/**
 * Boot and life of the page (js/app.js). The model, the engine and the modules live as long as the process, like the
 * mockup's page: a module's init() runs once, its listeners are never removed, and nothing of it may hold the activity.
 */
object Shell {
    lateinit var app: Application
        private set
    /** Main thread, as long as the process. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    /** The boot is over. */
    var ready = false
        private set
    private var lastDown = -10_000L
    /** When the last finger but one came down, uptime ms: for «Сохранений вслед за касанием». */
    var otherTouch = -10_000L
        private set
    internal fun touched() { otherTouch = lastDown; lastDown = SystemClock.uptimeMillis() }

    fun fail(what: String, e: Throwable?) { Log.e(TAG, what, e) }

    private class Env(ctx: Context) : ModelEnv {
        private val prefs = ctx.getSharedPreferences("model", Context.MODE_PRIVATE)
        override val storage = object : ModelStorage {
            override fun getItem(key: String) = prefs.getString(key, null)
            // with the key of the own photo in it: the two are written as one
            override fun setItem(key: String, value: String) =
                prefs.edit().putString(key, value).also { e -> Roll.hand?.let { e.putString(HAND, it.key) } }.apply()
        }
        val hand: String? get() = prefs.getString(HAND, null)
        override fun now() = SystemClock.uptimeMillis()
        override fun setTimeout(ms: Long, fn: () -> Unit): Any = Runnable(fn).also { main.postDelayed(it, ms) }
        override fun clearTimeout(id: Any) = main.removeCallbacks(id as Runnable)
    }

    internal fun boot(activity: Activity, saved: Bundle?) {
        if (ready) { Page.measure(activity); return }
        app = activity.application
        UI.log = { text, e -> Log.w(TAG, text, e) }
        val env = Env(app)
        State.env(env)
        val hot = readSnapshot(saved)
        val info = State.load(hot?.get("model"))
        // the first start ever: large system text asks for larger text here
        if (info.from == "fresh" && activity.resources.configuration.fontScale >= 1.15f) State.setting("textScale", 1.15)
        Page.measure(activity)
        Page.check = State.settings.check

        Live.init()
        UI.on("hidden") { Page.hidden = it as Boolean }
        Drawer.boot()
        UI.on<SettingEvent> {
            if (it.key == "textScale") Page.scale() else if (it.key == "check") Page.check = State.settings.check
        }
        Perf.init()
        var lastCommit = -10_000L
        UI.on<CommitEvent> { lastCommit = SystemClock.uptimeMillis() }
        UI.on<HistoryEvent> { if (it.kind == "undo" && SystemClock.uptimeMillis() - lastCommit < 3000) Check.count("undone") }
        Sheets.init()

        // the mockup's order; a module that throws leaves the page running without it
        val modules = listOf<Pair<String, () -> Unit>>(
            "feel" to Feel::init, "stage" to Stage::init, "ruler" to Ruler::init, "panel" to Panel::init, "lenta" to Lenta::init, "thumbs" to Thumbs::init,
            "filmviews" to FilmViews::init, "views" to Views::init, "proba" to Proba::init,
            "roll" to Roll::init, "io" to Io::init,
        )
        for ((name, init) in modules) try { init() } catch (e: Exception) { fail("$name init failed", e) }
        Sheets.ready()
        ready = true
        UI.emit("ready", ReadyEvent(info, hot?.get("own"), hot?.get("hand") as? String, env.hand))
    }

    // ---- Process death: the whole model with its histories goes to a file, the saved instance state holds its stamp

    private fun file() = File(app.cacheDir, "hot.json")

    internal fun snapshot(out: Bundle) {
        try {
            val stamp = System.currentTimeMillis().toString()
            file().writeText(Json.stringify(linkedMapOf("stamp" to stamp, "model" to State.dump(), "own" to State.dumpOwn(), "hand" to Roll.hand?.key)))
            out.putString("hot", stamp)
        } catch (e: Exception) { fail("the snapshot could not be written", e) }
    }
    private fun readSnapshot(saved: Bundle?): Map<*, *>? {
        val stamp = saved?.getString("hot") ?: return null
        return try {
            (Json.parse(file().readText()) as? Map<*, *>)?.takeIf { it["stamp"] == stamp }
        } catch (e: Exception) { fail("the snapshot could not be read", e); null }
    }

    internal fun stop() {
        Pointers.set(0)
        Stage.release()
        State.flush()
    }
}

/**
 * The performance watch (UI.perf in js/app.js): between the two edges of 'drag' every Perf.frame() of the stage is a
 * sample: the time to the next frame of the display, or what the graphics chip took if that is longer. Ten in a row over 24 ms on average lower [tier] for the session.
 */
object Perf {
    /** The pixel ratio of the next drags: 2, 1.5 or 1. Bus event 'perf' with it when it drops. */
    var tier = 2f
        private set
    private val samples = ArrayDeque<Float>()
    private val run = ArrayDeque<Float>()
    private var dragging = false
    private var from = 0L

    data class Report(val frame: Int?, val thumb: Int?, val tier: Float)

    internal fun init() { UI.on("drag") { dragging = (it as DragEvent).on; run.clear() } }

    /** The stage calls it whenever it asked the engine for a frame. */
    fun frame(chip: Float = 0f) {
        if (!dragging || from != 0L) return
        from = -1
        Choreographer.getInstance().postFrameCallback { t0 ->
            from = t0
            Choreographer.getInstance().postFrameCallback { t -> from = 0; if (dragging) add(maxOf((t - t0) / 1e6f, chip)) }
        }
    }
    private fun add(ms: Float) {
        if (ms <= 0 || ms > 250) return
        samples.addLast(ms); if (samples.size > 30) samples.removeFirst()
        run.addLast(ms); if (run.size > 10) run.removeFirst()
        if (run.size < 10 || tier <= 1f || run.average() <= 24) return
        tier = if (tier == 2f) 1.5f else 1f
        run.clear()
        UI.emit("perf", tier)
    }
    /** Medians in whole ms, null until measured. */
    fun report() = Report(samples.sorted().let { if (it.isEmpty()) null else Math.round(it[it.size / 2]) }, Thumbs.lastMs, tier)
}

/** A hardware keyboard: the table of the mockup (js/app.js). A focused text field gets its keys first. */
object Keys {
    private var grab: ((KeyEvent) -> Boolean)? = null
    /** A modal owner of the keys (the keypad) sees every key first and returns true for those it took. Returns the way to let go. */
    fun grab(fn: (KeyEvent) -> Boolean): () -> Unit { grab = fn; return { if (grab === fn) grab = null } }

    private var space = false

    internal fun down(e: KeyEvent): Boolean {
        if (grab?.invoke(e) == true) return true
        val first = e.repeatCount == 0
        val k = e.keyCode
        if (k == KeyEvent.KEYCODE_ESCAPE) return first && Back.run()
        if (Kadry.on) return false                    // the sheet is touched, not typed
        if (e.isCtrlPressed || e.isMetaPressed) {
            when (k) {
                KeyEvent.KEYCODE_S -> if (first) Io.save()
                KeyEvent.KEYCODE_Z -> if (e.isShiftPressed) State.redo() else State.undo()
                KeyEvent.KEYCODE_Y -> State.redo()
                else -> return false
            }
            return true
        }
        if (e.isAltPressed) return false
        when (k) {
            KeyEvent.KEYCODE_H -> if (first) Stage.hide()
            KeyEvent.KEYCODE_Z -> if (first) Stage.zoomToggle()
            KeyEvent.KEYCODE_SPACE -> if (first) { space = true; Stage.hold("was") }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val dir = if (k == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                if (State.frame.sel.control == "film") Lenta.stepFilm(dir) else Ruler.step(dir, if (e.isShiftPressed) "fine" else "coarse")
            }
            KeyEvent.KEYCODE_PAGE_UP -> Ruler.step(1, "major")
            KeyEvent.KEYCODE_PAGE_DOWN -> Ruler.step(-1, "major")
            KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL -> if (first) Ruler.reset(felt = false)
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> if (first) Ruler.keypad(true)
            KeyEvent.KEYCODE_DPAD_UP -> State.walk(-1)
            KeyEvent.KEYCODE_DPAD_DOWN -> State.walk(1)
            KeyEvent.KEYCODE_LEFT_BRACKET -> Lenta.stepFilm(-1)
            KeyEvent.KEYCODE_RIGHT_BRACKET -> Lenta.stepFilm(1)
            KeyEvent.KEYCODE_A -> if (first) Sheets.toggle("films")
            KeyEvent.KEYCODE_R -> if (first) Sheets.toggle("recipe")
            KeyEvent.KEYCODE_T -> if (first) { if (Proba.isOpen) Proba.close() else Proba.open() }
            KeyEvent.KEYCODE_G -> if (first) State.setting("histogram", !State.settings.histogram)
            in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_5 -> if (first) State.places().getOrNull(k - KeyEvent.KEYCODE_1)?.let { State.select(it.id) }
            else -> return false
        }
        return true
    }
    internal fun up(e: KeyEvent): Boolean {
        if (e.keyCode != KeyEvent.KEYCODE_SPACE || !space) return false
        space = false
        Stage.release()
        return true
    }
}
