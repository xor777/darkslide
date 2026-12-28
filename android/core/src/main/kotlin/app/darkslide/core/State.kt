package app.darkslide.core

/*
 * js/state.js: the data model, gestures, history, persistence. It changes plain data and emits events; it knows
 * nothing of the engine or the screen. One thread only: the main thread of the app.
 */

private const val KEY = "proyavka.v1"
private const val VERSION = 1
private const val SAVE_DELAY = 400L      // ms after the last change before storage is written
private const val MERGE_MS = 800L        // steps on one control closer than this are one step
const val MAX_STEPS = 100                // per frame, «Кадр открыт» included
private val FIRST_STRIP = listOf("portra400", "gold200", "cs800t", "velvia50", "trix400")
private val EXPORT_EDGES = listOf(0, 3000, 2048, 1280)
private val TEXT_SCALES = listOf(1.0, 1.15, 1.3)

// ---- What the platform supplies

/** A place for one text per key. Either call may throw: the model works without storage. */
interface ModelStorage {
    fun getItem(key: String): String?
    fun setItem(key: String, value: String)
}

/** Clock, timer and storage. Timers must fire on the thread the model lives on. */
interface ModelEnv {
    /** null: nothing is stored. */
    val storage: ModelStorage? get() = null
    /** Milliseconds; only differences matter. */
    fun now(): Long = System.currentTimeMillis()
    /** Runs [fn] once after [ms]; returns a token for [clearTimeout]. Without a timer (null) only flush() writes. */
    fun setTimeout(ms: Long, fn: () -> Unit): Any? = null
    fun clearTimeout(id: Any) {}
}

// ---- Shapes

/** An own photo. [base] is the caller's (a bitmap, a uri); the state hands it on in the 'frame' event and keeps only the size. */
class FrameSource(val base: Any?, val width: Int, val height: Int)

data class Size(val width: Int, val height: Int)

data class ViewPos(val zoom: Double = 1.0, val cx: Double = 0.5, val cy: Double = 0.5)

/** { text }, or { id, from, to } with shown values. Draw it with UI.stepLabel. */
class StepLabel internal constructor(val text: String?, val id: String?, val from: Any?, to: Any?) {
    var to: Any? = to
        internal set
    fun toJson(): Map<String, Any?> = if (text != null) mapOf("text" to text) else linkedMapOf("id" to id, "from" to from, "to" to to).filterValues { it !== Undefined }
}

data class StepSel(val place: String, val control: String) {
    fun toJson(): Map<String, Any?> = linkedMapOf("place" to place, "control" to control)
}

/** A history step: what it did, where, and the frame after it (its selection means nothing). */
class Step internal constructor(label: StepLabel, val sel: StepSel?, state: Frame, internal var t: Long, internal val run: String?) {
    /** A run goes on writing into its step: a copy stays as it is. */
    internal fun copy() = Step(label.run { StepLabel(text, id, from, to) }, sel, state, t, run)
    var label: StepLabel = label
        internal set
    var state: Frame = state
        internal set
    fun toJson(): Map<String, Any?> = linkedMapOf("label" to label.toJson(), "sel" to sel?.toJson(), "state" to state.toJson(withSel = false))
}

/** What [StateModel.mark] keeps: a frame and its history as they stood. */
class HistoryMark internal constructor(internal val of: History, internal val i: Int, internal val list: List<Step>, internal val frame: Frame, internal val pendingOwn: Frame?)

/** steps[i] is the present, step 0 «Кадр открыт». */
class History internal constructor(i: Int, internal val list: MutableList<Step>) {
    var i: Int = i
        internal set
    val steps: List<Step> get() = list
}

class Settings internal constructor() {
    /** "tape" or "needle" */
    var ruler: String = "tape"; internal set
    var click: Boolean = false; internal set
    var histogram: Boolean = false; internal set
    /** The long edge of a saved file: 0 (full size), 3000, 2048 or 1280. */
    var exportEdge: Int = 0; internal set
    /** "jpeg" or "png" */
    var exportType: String = "jpeg"; internal set
    var exportSeq: Int = 0; internal set
    /** 1, 1.15 or 1.3 */
    var textScale: Double = 1.0; internal set
    var check: Boolean = false; internal set
    internal var hintSet: LinkedHashSet<String> = LinkedHashSet()
    /** The hints already shown. */
    val hints: Set<String> get() = hintSet

    internal fun hintsJson(): Map<String, Any?> = hintSet.associateWith { true }

    /** null for an unknown key; hints as a map { id: true }. */
    operator fun get(key: String): Any? = when (key) {
        "ruler" -> ruler
        "click" -> click
        "histogram" -> histogram
        "exportEdge" -> exportEdge
        "exportType" -> exportType
        "exportSeq" -> exportSeq
        "textScale" -> textScale
        "check" -> check
        "hints" -> hintsJson()
        else -> null
    }

    /** Writes a valid value; false when it is not valid (nothing changes). */
    internal fun put(key: String, v: Any?): Boolean {
        val n = finite(v)
        when (key) {
            "ruler" -> ruler = (v as? String)?.takeIf { it == "tape" || it == "needle" } ?: return false
            "click" -> click = v as? Boolean ?: return false
            "histogram" -> histogram = v as? Boolean ?: return false
            "check" -> check = v as? Boolean ?: return false
            "exportEdge" -> exportEdge = EXPORT_EDGES.firstOrNull { it.toDouble() == n } ?: return false
            "exportType" -> exportType = (v as? String)?.takeIf { it == "jpeg" || it == "png" } ?: return false
            "exportSeq" -> exportSeq = if (n == 0.0) 0 else n?.let { wholeId(it) } ?: return false
            "textScale" -> textScale = TEXT_SCALES.firstOrNull { it == n } ?: return false
            "hints" -> hintSet = if (isObject(v)) keysOf(v).filterTo(LinkedHashSet()) { prop(v, it) == true } else return false
            else -> return false
        }
        return true
    }

    fun toJson(): Map<String, Any?> = KEYS.associateWith { get(it) }

    internal companion object {
        val KEYS = listOf("ruler", "click", "histogram", "exportEdge", "exportType", "exportSeq", "textScale", "check", "hints")
        fun normal(data: Any?): Settings = Settings().also { s -> for (k in KEYS) s.put(k, prop(data, k)) }
    }
}

/** The interface flags of the hot snapshot: the stage writes hidden, the sheets write view. */
class UiFlags internal constructor(var hidden: Boolean = false, var view: String? = null)

/** from: "hot", "storage" or "fresh"; lostOwn: an own photo was open when the snapshot was taken or storage was written (note hot.own). */
data class LoadInfo(val from: String, val lostOwn: Boolean, val hidden: Boolean, val view: String?)

/** step is null when nothing changed. Notes: paste.ok, paste.skipped {n}, paste.fail when understood is 0. */
data class PasteResult(val understood: Int, val skipped: Int, val step: Step?)

/** What deleteOwn took away; restoreOwn(token) puts all of it back. */
class OwnToken internal constructor(val own: Own, val index: Int, val strip: Int, val frames: List<String>)

private class Store(var frame: String, val frames: LinkedHashMap<String, Frame>, val strip: MutableList<String>, val own: MutableList<Own>, val settings: Settings,
    // read from storage only: an own photo was open when it was written, and its state
    val ownOpen: Boolean = false, val ownLast: Frame? = null)

/** The state of the app: UI.state. */
val State: StateModel by lazy { StateModel(UI.bus) }

/** Entries of the strip and of applyFilm: a film id or "own:<n>". */
class StateModel(private val bus: Bus = Bus()) {
    private class Gesture(val id: String, val before: Frame, var live: Boolean)
    private class Written(val step: Step, val merged: Boolean, val removed: Boolean)

    private var env: ModelEnv = object : ModelEnv {}
    private var store: Store
    private val histories = HashMap<String, History>()
    private val views = HashMap<String, ViewPos>()
    private var ownPhoto: Size? = null
    /** The state of an own photo that the end of the process took away: the next photo opened takes it up, unless a step was written first. */
    private var pendingOwn: Frame? = null
    private var gesture: Gesture? = null
    private var noMerge = true               // the next step starts a new run
    private var canPersist = true            // false once a foreign `v` was found under our key
    private var loaded = false               // nothing is written before load() has read what is stored
    private var dirty = false
    private var saveTimer: Any? = null

    /** The id of the demo frame shown last. */
    var lastDemo: String
        private set
    val ui = UiFlags()

    init {
        // a usable state from the first line on: the opening state in memory
        store = freshStore()
        lastDemo = store.frame
    }

    /** Supplies clock, timer and storage. Call it before load(). */
    fun env(env: ModelEnv) { this.env = env }

    private fun emit(type: String, payload: ModelEvent) = bus.emit(type, payload)

    // ---- Data

    private fun isScene(id: String?): Boolean =
        id != null && id != "own" && id != "" && (FilmLab.scenes.isNullOrEmpty() || FilmLab.scenes!!.any { it.id == id })

    private fun firstFrameId(): String = if (isScene("night")) "night" else FilmLab.scenes!![0].id

    // The opening state: CineStill 800T on its usual paper, exposure +0,30 the only value set by hand, so every film
    // tried on it shows its own grain; «Свет» / «Экспозиция» selected: the first drag is visible at once.
    private fun openingFrame(): Frame {
        val film = FilmLab.filmById("cs800t") ?: FilmLab.films[0]
        val f = UI.frameNew(film)!!
        UI.frameSet(f, "exposure", 0.3)
        f.sel.place = "light"
        f.sel.control = "exposure"
        f.sel.last["light"] = "exposure"
        return f
    }

    // First run: five films, those the catalogue has; with fewer than three, the first of each group.
    private fun firstStrip(): MutableList<String> {
        val out = FIRST_STRIP.filterTo(ArrayList()) { FilmLab.filmById(it) != null }
        return if (out.size >= 3) out else FilmLab.films.distinctBy { it.group }.mapTo(ArrayList()) { it.id }
    }

    private fun freshStore(): Store = firstFrameId().let { Store(it, linkedMapOf(it to openingFrame()), firstStrip(), ArrayList(), Settings()) }

    private fun snap(f: Frame): Frame = Frame(f.film).also { it.put(f) }
    private fun cur(): Frame = store.frames.getValue(store.frame)
    private fun curFilm(): FilmRecord = filmRec(cur().film)!!
    private fun bare(): Boolean = cur().film == UI.NONE           // «Оригинал»: no film
    private fun paperId(f: Frame): String? = UI.paperOf(f)?.id

    // ---- History

    private fun newHistory(f: Frame) =
        History(0, arrayListOf(Step(StepLabel(UI.t("step.open"), null, null, null), StepSel(f.sel.place, f.sel.control), snap(f), 0, null)))

    private fun hist(): History = histories.getOrPut(store.frame) { newHistory(cur()) }

    // At most 100 steps: the oldest change melts into «Кадр открыт».
    private fun trim(h: History) {
        while (h.list.size > MAX_STEPS) {
            h.list[0] = Step(h.list[0].label, h.list[0].sel, h.list[1].state, 0, null)
            h.list.removeAt(1)
            h.i--
        }
    }

    private fun tellHistory(kind: String, step: Step) {
        val h = hist()
        emit("history", HistoryEvent(h.i, h.list.size, kind, step))
    }

    // Writes a step, or continues a run of steps on one control. It tells nobody: the caller first emits what
    // changed and then calls tellStep, so that every listener finds the frame and its history complete.
    private fun writeStep(label: StepLabel, sel: StepSel, after: Frame, runId: String?): Written {
        pendingOwn = null                         // work has gone on: a photo opened now is a new one
        val h = hist()
        val t = env.now()
        var top = h.list[h.i]
        if (runId != null && !noMerge && h.i > 0 && h.i == h.list.size - 1 && top.run == runId && t - top.t < MERGE_MS) {
            if (label.text != null) top.label = label else top.label.to = label.to
            top.state = after
            top.t = t
            val removed = h.list[h.i - 1].state.same(after)
            if (removed) {
                // the run came back to where it began: no step is left of it
                h.list.removeAt(h.i)
                h.i--
                top = h.list[h.i]
            }
            scheduleSave()
            return Written(top, true, removed)
        }
        while (h.list.size > h.i + 1) h.list.removeAt(h.list.size - 1)       // a new step ends the redo branch
        val step = Step(label, sel, after, t, runId)
        h.list.add(step)
        h.i++
        trim(h)
        noMerge = false
        scheduleSave()
        return Written(step, false, false)
    }

    // 'commit' and 'history' for a step just written; returns the step (null when a run vanished).
    private fun tellStep(w: Written): Step? {
        emit("commit", CommitEvent(w.step, w.merged, w.removed))
        tellHistory("commit", w.step)
        return if (w.removed) null else w.step
    }

    // ---- Selection, inner part

    private fun setSel(f: Frame, place: String, control: String): Boolean {
        val s = f.sel
        if (s.place == place && s.control == control) return false
        s.place = place
        s.control = control
        s.last[place] = control
        s.turn(control)
        return true
    }

    // After a film change the selected control may not exist any more; without a film there is one.
    private fun reselect(f: Frame): Boolean = if (f.film == UI.NONE) setSel(f, "film", "film") else setSel(f, f.sel.place, UI.selResolve(f, f.sel.place, f.sel.control)!!)

    private fun tellSelect() = cur().sel.let { emit("select", SelectEvent(it.place, it.control)) }

    // ---- Gestures: set, commit, cancel

    private fun begin(id: String): Gesture = gesture ?: Gesture(id, snap(cur()), false).also { gesture = it }

    // Ends the open gesture: one step if the frame changed. A gesture that moved live ends with one 'value' that
    // is not live; 'tell' asks for that event after a discrete step too.
    private fun finish(tell: Boolean = false): Step? {
        val g = gesture ?: return null
        val f = cur()
        gesture = null
        val after = snap(f)
        val w = if (g.before.same(after)) null
        else writeStep(StepLabel(null, g.id, UI.frameGet(g.before, g.id), UI.frameGet(f, g.id)), StepSel(UI.placeOf(g.id)!!, g.id), after, if (g.live) null else g.id)
        if (g.live || tell) emit("value", ValueEvent(g.id, UI.frameGet(f, g.id) as Double, false))
        return w?.let { tellStep(it) }
    }

    /**
     * live: a move of a gesture, no step yet. Otherwise set and committed at once; such steps on one control less
     * than 800 ms apart are one step (one that must stand alone: set(id, v, true), then commit()). Returns the shown
     * value, clamped and rounded to the fine step; null for an unknown control. Without a film there is nothing to set.
     */
    fun set(id: String, v: Any?, live: Boolean = false): Any? {
        val c = UI.control(id) ?: return null
        if (c.kind == "film") { applyFilm(v as? String); return cur().film }
        if (c.kind == "paper") { setPaper(v as? String); return paperId(cur()) }
        if (bare()) return UI.frameGet(cur(), id)
        if (gesture.let { it != null && it.id != id }) finish()       // another control: the open gesture ends first
        val g = begin(id)
        if (live) g.live = true
        val was = UI.frameGet(cur(), id) as Double
        val shown = UI.frameSet(cur(), id, v) as Double
        if (!live) finish(true)
        else if (shown != was) emit("value", ValueEvent(id, shown, true))      // moved less than one step: nothing to tell
        return shown
    }

    /** Ends the gesture: one step if the value changed. Returns the step or null. */
    fun commit(): Step? = finish()

    /** Ends the gesture and puts the start value back; no step. */
    fun cancel(): Boolean {
        val g = gesture ?: return false
        val f = cur()
        gesture = null
        f.put(g.before)
        emit("value", ValueEvent(g.id, UI.frameGet(f, g.id) as Double, false, cancelled = true))
        return true
    }

    // ---- Changes of several values at once

    // Runs 'change' on the current frame; if the frame differs afterwards: 'look', perhaps 'select', and one step.
    private fun bulk(label: (Frame) -> String, sel: StepSel? = null, runId: String? = null, change: (Frame) -> Unit): Step? {
        finish()
        val f = cur()
        val before = snap(f)
        change(f)
        val after = snap(f)
        if (before.same(after)) return null
        val moved = reselect(f)
        val w = writeStep(StepLabel(label(f), null, null, null), sel ?: StepSel(f.sel.place, f.sel.control), after, runId)
        emit("look", LookEvent(f.film, paperId(f)))
        if (moved) tellSelect()
        return tellStep(w)
    }

    /** A film change, one step «Плёнка Gold 200»; also takes "own:<n>" and UI.NONE (the step «Оригинал»). Null if nothing changed. */
    fun applyFilm(id: String?): Step? {
        if (id != null && id.startsWith("own:")) return applyOwn(ownNumber(id) ?: return null)
        val film = filmRec(id) ?: return null
        return bulk({ if (film.id == UI.NONE) film.short else UI.t("step.film", "short" to film.short) }, StepSel("film", "film")) { it.put(UI.frameWithFilm(it, film)) }
    }

    /** A paper the film lists; the usual one lets go of the hand-picked one. Quick successive choices are one step. */
    fun setPaper(id: String?): Step? {
        if (id == null || id !in curFilm().papers || FilmLab.paperById(id) == null) return null
        return bulk({ UI.t("step.paper", "short" to UI.paperOf(it)!!.short) }, StepSel("print", "paper"), "paper") { UI.frameSet(it, "paper", id) }
    }

    /** Replaces exactly the recipe; one step named after it. */
    fun applyOwn(n: Int): Step? {
        val own = ownRec(n) ?: return null
        return bulk({ own.name }, StepSel("film", "film")) { it.put(UI.frameWithOwn(it, own)) }
    }

    /** The recipe of [kept] on the frame in hand, whose light stays; one step named [label] (the app only: «Прошлая»). Null if nothing changed, or for a frame without a film. */
    fun applyRecipe(kept: Frame, label: String): Step? =
        if (kept.film == UI.NONE) null else bulk({ label }, StepSel("film", "film")) { it.put(withRecipe(it, kept)) }

    private fun withRecipe(f: Frame, kept: Frame): Frame = UI.frameCopy(kept).also { n ->
        for (id in Ids.light) n.light[id] = f.light[id]
        n.ownId = n.ownId?.takeIf { carries(n, ownRec(it)) }
    }

    /** The default returns, the touched flag clears; joins an open gesture on the same control; one step. */
    fun reset(id: String): Step? {
        val c = UI.control(id, curFilm()) ?: return null
        if (c.kind == "film" || bare()) return null
        if (c.kind == "paper") {
            return bulk({ UI.t("step.paper", "short" to (UI.paperOf(it)?.short ?: "")) }, StepSel("print", "paper")) { UI.frameSet(it, "paper", null) }
        }
        if (gesture.let { it != null && it.id != id }) finish()
        begin(id).live = true                     // a step of its own, never part of a run
        UI.frameSet(cur(), id, c.def)             // arriving on the default clears the touched flag
        return finish()
    }

    /** Default: the open place; in «Плёнка» resets «Сила». One step or null. */
    fun resetPlace(placeId: String? = null): Step? {
        val film = curFilm()
        val pl = UI.place(if (placeId.isNullOrEmpty()) cur().sel.place else placeId, film) ?: return null
        val labelId = if (pl.id == "film") "reset.strength" else if (pl.id == "print" && film.type == "slide") "reset.projector" else "reset." + pl.id
        return bulk({ UI.t(labelId) }) { f ->
            for (id in pl.controls) if (id != "film") UI.frameSet(f, id, if (id == "paper") null else UI.defaultOf(id, film))
        }
    }

    /** Light, development, print, texture, strength, paper; the film stays. One step or null. */
    fun resetAll(): Step? = bulk({ UI.t("reset.all") }) { f ->
        // also the values the film hides for now; the light is not part of a recipe: an own recipe that is
        // itself untouched stays applied
        val n = snap(UI.frameNew(f.film)!!)
        if (n.sameRecipe(f)) n.ownId = f.ownId
        f.put(n)
    }

    /** A recipe text as one step «Рецепт из текста». */
    fun paste(text: String?): PasteResult {
        val r = Recipe.parse(text)
        if (r.understood == 0) return PasteResult(0, r.skipped, null)
        return PasteResult(r.understood, r.skipped, bulk({ UI.t("step.paste") }) { it.put(Recipe.apply(it, r.patch)) })
    }

    // ---- Undo, redo, jump

    // Puts a history state into the frame and selects what the step changed.
    private fun travel(state: Frame, sel: StepSel?) {
        val f = cur()
        f.put(state)
        f.ownId?.let { if (!carries(f, ownRec(it))) f.ownId = null }          // the own recipe was deleted since
        val moved = if (sel != null && f.film != UI.NONE && UI.place(sel.place, f.film) != null) setSel(f, sel.place, UI.selResolve(f, sel.place, sel.control)!!) else reselect(f)
        noMerge = true
        scheduleSave()
        emit("look", LookEvent(f.film, paperId(f)))
        if (moved) tellSelect()
    }

    /** The step undone, or null at the start. Message: UI.undoLine("undo", step). */
    fun undo(): Step? {
        finish()
        val h = hist()
        if (h.i <= 0) return null
        val undone = h.list[h.i]
        h.i--
        travel(h.list[h.i].state, undone.sel)
        tellHistory("undo", undone)
        return undone
    }

    /** The step redone, or null at the end. Message: UI.undoLine("redo", step). */
    fun redo(): Step? {
        finish()
        val h = hist()
        if (h.i >= h.list.size - 1) return null
        h.i++
        val step = h.list[h.i]
        travel(step.state, step.sel)
        tellHistory("redo", step)
        return step
    }

    /** To step i of the history; writes no step; returns it, or null. */
    fun jump(i: Int): Step? {
        finish()
        val h = hist()
        if (i !in h.list.indices || i == h.i) return null
        // as a run of undos or redos would leave it: the last step that moved is selected
        val sel = if (i < h.i) h.list[i + 1].sel else h.list[i].sel
        h.i = i
        val step = h.list[i]
        travel(step.state, sel)
        tellHistory("jump", step)
        return step
    }

    /** The current frame and its history as they stand, for [restore]: before a sweep that may be taken back. */
    fun mark(): HistoryMark {
        finish()
        return hist().let { h -> HistoryMark(h, h.i, h.list.map { it.copy() }, UI.frameCopy(cur()), pendingOwn) }
    }

    /** Back to [m] as if nothing had happened since: the steps to redo stand again. False when another photo is in hand. */
    fun restore(m: HistoryMark): Boolean {
        finish()
        val h = hist()
        if (h !== m.of) return false
        h.list.clear()
        m.list.mapTo(h.list) { it.copy() }
        h.i = m.i
        val f = cur()
        val moved = f.sel.place != m.frame.sel.place || f.sel.control != m.frame.sel.control
        f.put(m.frame)
        f.sel = m.frame.sel.copy()
        pendingOwn = m.pendingOwn
        noMerge = true
        scheduleSave()
        emit("look", LookEvent(f.film, paperId(f)))
        if (moved) tellSelect()
        tellHistory("jump", h.list[h.i])
        return true
    }

    // ---- Selection

    /**
     * control omitted: the place's remembered control («Плёнка»: the film), and nothing if the place is open already, but
     * from «Сила» a tap on «Плёнка» leads back to the films. False for a place that waits for a film.
     */
    fun select(place: String, control: String? = null): Boolean {
        val f = cur()
        if (UI.place(place, f.film)?.waits != false) return false
        if (control == null && f.sel.place == place && !(place == "film" && f.sel.control != "film")) return false
        finish()
        val want = control ?: if (place == "film") "film" else f.sel.last[place]
        if (!setSel(f, place, UI.selResolve(f, place, want)!!)) return false
        tellSelect()
        scheduleSave()
        return true
    }

    /** The face a cell shows: "grain" or "grainSize", "halation" or "halationRadius"; other cells themselves. */
    fun shown(cellId: String): String = cur().sel.faces[cellId] ?: cellId

    /** A tap on a cell: selects its shown face; the already selected two-faced cell turns over. */
    fun pick(cellId: String): Boolean {
        val f = cur()
        var c = UI.control(cellId) ?: return false
        if (c.faceOf != null) c = UI.control(c.faceOf)!!
        val face = shown(c.id)
        if (c.face != null && f.sel.place == c.place && f.sel.control == face) return select(c.place, if (face == c.id) c.face else c.id)
        return select(c.place, face)
    }

    /** The next (+1) or previous (−1) control of the open place, second faces included; false at the ends. */
    fun walk(dir: Int): Boolean {
        val f = cur()
        val pl = UI.place(f.sel.place, f.film)!!
        val control = pl.controls.getOrNull(pl.controls.indexOf(f.sel.control) + if (dir < 0) -1 else 1) ?: return false
        return select(pl.id, control)
    }

    // ---- Frames

    // A frame that starts its life is the photo as shot: nothing comes from the frame just left. Only an own photo that the
    // end of the process took away has a state of its own to go on from: its recipe, with neutral light.
    private fun freshFrame(kept: Frame?): Frame =
        if (kept == null) UI.frameNew(UI.NONE)!! else UI.frameCopy(kept).also { f -> Ids.light.forEach { f.light[it] = 0.0 } }

    /** A scene id, or "own": with a source a NEW own photo, without one the photo held is opened again. */
    fun openFrame(id: String, source: FrameSource? = null): Boolean {
        val isOwn = id == "own"
        if (!isOwn && !isScene(id)) return false
        if (isOwn && source == null && store.frames["own"] == null) return false
        if (id == store.frame && !(isOwn && source != null)) return false
        finish()
        val prev = store.frame
        val fresh = (isOwn && source != null) || store.frames[id] == null
        if (fresh) {
            store.frames[id] = freshFrame(if (isOwn) pendingOwn else null)
            histories.remove(id)
            views.remove(id)
            if (isOwn) {
                pendingOwn = null
                ownPhoto = Size(source!!.width, source.height)
            }
        }
        store.frame = id
        if (!isOwn) lastDemo = id
        hist()
        noMerge = true
        scheduleSave()
        emit("frame", FrameEvent(id, prev, source, fresh))
        return true
    }

    /** Forgets the own photo (its source was lost); if it was current, the last demo frame opens. */
    fun closeOwn(): Boolean {
        if (store.frames["own"] == null) return false
        val wasCurrent = store.frame == "own"
        if (wasCurrent) {
            gesture = null                        // a gesture on a frame that is gone has nothing to commit
            store.frame = lastDemo
            noMerge = true
        }
        store.frames.remove("own")
        histories.remove("own")
        views.remove("own")
        ownPhoto = null
        scheduleSave()
        if (wasCurrent) emit("frame", FrameEvent(lastDemo, "own", null, false))
        return true
    }

    // ---- Strip and own recipes

    private fun ownRec(n: Int): Own? = store.own.firstOrNull { it.id == n }
    private fun ownNumber(entry: String): Int? = wholeId(toNumber(entry.substring(4)))

    // Does this frame hold exactly this own recipe? (Numbers are reused after a delete, so a link found in an old
    // history step or in storage is believed only when the values agree.)
    private fun carries(f: Frame, own: Own?): Boolean = own != null && f.sameRecipe(own.frame())

    private fun validEntry(entry: String): Boolean =
        if (entry.startsWith("own:")) ownNumber(entry)?.let { ownRec(it) } != null else FilmLab.filmById(entry) != null

    /** The applied look: a film id, UI.NONE or "own:<n>". */
    fun applied(): String = cur().let { f -> if (f.ownId.let { it != null && ownRec(it) != null }) "own:" + f.ownId else f.film }

    /** entry defaults to applied(); whether it is on the strip now; null: unknown entry. «Вернуть» is this call again. */
    fun toggleStrip(entry: String? = null): Boolean? {
        val e = entry ?: applied()
        val on = !store.strip.remove(e)
        if (on) { if (validEntry(e)) store.strip.add(e) else return null }
        scheduleSave()
        emit("strip", StripEvent(e, on))
        return on
    }

    private fun addOwn(rec: Own) {
        store.own.add(rec)
        store.own.sortBy { it.id }
    }

    /** Stores the current recipe as «Своя N», the smallest free N, and links the frame to it; null without a film: «Оригинал» is no recipe. */
    fun saveOwn(): Own? {
        if (bare()) return null
        finish()
        val n = generateSequence(1) { it + 1 }.first { ownRec(it) == null }
        val f = cur()
        val rec = Own.of(n, UI.t("own.name", "n" to n), f)
        addOwn(rec)
        // the frame now carries this recipe; the present step of its history says so too
        f.ownId = n
        hist().let { it.list[it.i].state.ownId = n }
        scheduleSave()
        emit("own", OwnEvent(n, "saved"))
        return rec
    }

    /** Deletes the recipe with its strip entry and links; the token restores all of it. */
    fun deleteOwn(n: Int): OwnToken? {
        val rec = ownRec(n) ?: return null
        val index = store.own.indexOf(rec)
        store.own.removeAt(index)
        val entry = "own:$n"
        val at = store.strip.indexOf(entry)
        if (at >= 0) store.strip.removeAt(at)
        // frames that carried it keep their values and lose the link
        val linked = store.frames.filterValues { it.ownId == n }
        linked.values.forEach { it.ownId = null }
        scheduleSave()
        emit("own", OwnEvent(n, "deleted"))
        if (at >= 0) emit("strip", StripEvent(entry, false))
        return OwnToken(rec, index, at, linked.keys.toList())
    }

    fun restoreOwn(token: OwnToken?): Boolean {
        val rec = token?.own ?: return false
        if (ownRec(rec.id) != null || FilmLab.filmById(rec.film) == null) return false
        addOwn(rec)
        val entry = "own:" + rec.id
        if (token.strip >= 0 && entry !in store.strip) store.strip.add(minOf(token.strip, store.strip.size), entry)
        // frames that still hold exactly this recipe carry it again
        for (id in token.frames) store.frames[id]?.let { if (it.ownId == null && carries(it, rec)) it.ownId = rec.id }
        scheduleSave()
        emit("own", OwnEvent(rec.id, "restored"))
        if (token.strip >= 0) emit("strip", StripEvent(entry, true))
        return true
    }

    // ---- Settings

    fun setting(key: String): Any? = store.settings[key]

    /** A validated write: true when the setting changed. */
    fun setting(key: String, v: Any?): Boolean {
        val s = store.settings
        val was = Json.stringify(s[key])
        if (!s.put(key, v) || Json.stringify(s[key]) == was) return false
        scheduleSave()
        emit("setting", SettingEvent(key, s[key]))
        return true
    }

    fun hintSeen(id: String): Boolean = id in store.settings.hintSet

    /** Marks a hint as shown for ever. */
    fun hintDone(id: String) {
        if (!store.settings.hintSet.add(id)) return
        scheduleSave()
        emit("setting", SettingEvent("hints", store.settings["hints"]))
    }

    // ---- Persistence

    // What is written: demo frames, strip, own recipes, settings; histories are not. An own photo's pixels cannot be
    // kept, its state can, for the photo opened again after a restart: ownOpen and ownLast, written only while an own
    // photo is (or was, before the restart) the frame in hand.
    private fun persistable(): Map<String, Any?> = linkedMapOf(
        "v" to VERSION,
        "frame" to if (store.frame == "own") lastDemo else store.frame,
        "frames" to store.frames.filterKeys { it != "own" }.mapValues { it.value.toJson() },
        "strip" to store.strip.toList(),
        "own" to store.own.map { it.toJson() },
        "settings" to store.settings.toJson(),
    ).also { out ->
        (if (store.frame == "own") store.frames["own"] else pendingOwn)?.let {
            out["ownOpen"] = true
            out["ownLast"] = it.toJson()
        }
    }

    private fun saveNow() {
        saveTimer = null
        if (!dirty) return
        if (gesture != null) {                    // never during a drag: look again later
            saveTimer = env.setTimeout(SAVE_DELAY) { saveNow() }
            return
        }
        dirty = false
        if (!canPersist || !loaded) return
        try {
            env.storage?.setItem(KEY, Json.stringify(persistable()))
        } catch (e: Exception) {
            UI.log("storage could not be written", e)         // the app is complete without storage
        }
    }

    private fun stopTimer() {
        saveTimer?.let { env.clearTimeout(it) }
        saveTimer = null
    }

    private fun scheduleSave() {
        dirty = true
        stopTimer()
        saveTimer = env.setTimeout(SAVE_DELAY) { saveNow() }
    }

    /** Writes storage now if something waits: call it in onStop. */
    fun flush() {
        stopTimer()
        if (gesture == null) saveNow()
    }

    // A stored object made safe. Unknown ids fall back: a frame to the opening rule; strip entries and own recipes
    // are dropped.
    private fun normalStore(data: Any?): Store? {
        if (finite(prop(data, "v")) != VERSION.toDouble()) return null
        val own = LinkedHashMap<Int, Own>()
        (prop(data, "own") as? List<*>)?.forEach { o ->
            val id = finite(prop(o, "id"))?.let { wholeId(it) } ?: return@forEach
            if (id in own) return@forEach
            val f = UI.frameNormal(linkedMapOf("film" to prop(o, "film"), "paperHand" to prop(o, "paperHand"), "strength" to prop(o, "strength"),
                "recipe" to prop(o, "recipe"), "touched" to prop(o, "touched")))?.takeIf { it.film != UI.NONE } ?: return@forEach
            own[id] = Own.of(id, (prop(o, "name") as? String)?.takeIf { it.isNotEmpty() } ?: UI.t("own.name", "n" to id), f)
        }

        val stored = prop(data, "frames")
        val frames = LinkedHashMap<String, Frame>()
        for (id in keysOf(stored)) {
            if (!isScene(id)) continue
            val f = UI.frameNormal(prop(stored, id)) ?: openingFrame()
            f.ownId?.let { if (!carries(f, own[it])) f.ownId = null }
            frames[id] = f
        }
        val first = firstFrameId()
        val frame = (prop(data, "frame") as? String)?.takeIf { it in frames } ?: if (first in frames) first else frames.keys.firstOrNull() ?: first
        frames.getOrPut(frame) { openingFrame() }

        val ownOpen = prop(data, "ownOpen") == true
        val ownLast = if (ownOpen) UI.frameNormal(prop(data, "ownLast")) else null
        ownLast?.ownId?.let { if (!carries(ownLast, own[it])) ownLast.ownId = null }

        val entries = prop(data, "strip") as? List<*>
        val strip = if (entries == null) firstStrip() else entries.filterIsInstance<String>().distinct().filterTo(ArrayList()) {
            if (it.startsWith("own:")) ownNumber(it) in own else FilmLab.filmById(it) != null
        }
        return Store(frame, frames, strip, own.values.sortedBy { it.id }.toMutableList(), Settings.normal(prop(data, "settings")), ownOpen, ownLast)
    }

    private fun readStorage(): Store? {
        val data = try {
            Json.parse(env.storage?.getItem(KEY) ?: return null)
        } catch (e: Exception) {
            return null
        }
        if (data is Map<*, *> && data["v"] != null && finite(data["v"]) != VERSION.toDouble()) {
            canPersist = false                    // another version's data: ignored and never overwritten
            return null
        }
        return normalStore(data)                  // null for anything that is not a store: the next save replaces it
    }

    // ---- The hot snapshot: all of the state but the own photo, histories included (for a saved instance state)

    /** Plain JSON values. As text: Json.stringify(State.dump()), read back with State.load(Json.parse(text)). */
    fun dump(): Map<String, Any?> = linkedMapOf(
        "v" to VERSION,
        "store" to persistable(),
        "histories" to store.frames.keys.filter { it != "own" && it in histories }.associateWith { id ->
            val h = histories.getValue(id)
            linkedMapOf("i" to h.i, "steps" to h.list.map { it.toJson() })
        },
        "ui" to linkedMapOf("hidden" to ui.hidden, "view" to ui.view),
        "lostOwn" to (store.frame == "own"),
    )

    // ---- Native only: an own photo that is open when the process dies

    /** The own photo's frame and history as plain JSON when it is the current frame, else null; beside [dump]. */
    fun dumpOwn(): Map<String, Any?>? {
        if (store.frame != "own") return null
        val h = hist()
        return linkedMapOf("frame" to cur().toJson(), "i" to h.i, "steps" to h.list.map { it.toJson() })
    }

    /** After a [load] with lostOwn: what storage kept of the own photo, for [reviveOwn]: its frame, no history. */
    fun storedOwn(): Map<String, Any?>? = pendingOwn?.let { linkedMapOf("frame" to it.toJson()) }

    /** After [load]: the own photo comes back as [dumpOwn] left it, with its picture; emits 'frame'. */
    fun reviveOwn(data: Any?, source: FrameSource): Boolean {
        val f = UI.frameNormal(prop(data, "frame")) ?: return false
        finish()
        pendingOwn = null
        f.ownId?.let { if (!carries(f, ownRec(it))) f.ownId = null }
        val prev = store.frame
        store.frames["own"] = f
        histories["own"] = normalHistory(data, f) ?: newHistory(f)
        views.remove("own")
        ownPhoto = Size(source.width, source.height)
        store.frame = "own"
        noMerge = true
        scheduleSave()
        emit("frame", FrameEvent("own", prev, source, false))
        return true
    }

    // A history from a snapshot, or null when it does not fit the frame it belongs to.
    private fun normalHistory(data: Any?, f: Frame): History? {
        val all = (prop(data, "steps") as? List<*>)?.takeIf { it.isNotEmpty() } ?: return null
        val read = all.map { s ->
            val state = UI.frameNormal(prop(s, "state")) ?: return null
            val l = prop(s, "label")
            if (!isObject(l)) return null
            val sel = prop(s, "sel").takeIf { isObject(it) }?.let { StepSel(jsString(prop(it, "place")), jsString(prop(it, "control"))) }
            val text = prop(l, "text")
            val label = if (text !== Undefined) StepLabel(jsString(text), null, null, null)
            else StepLabel(null, (prop(l, "id") as? String)?.takeIf { it in CONTROLS } ?: return null,
                prop(l, "from"), prop(l, "to"))            // a missing number stays missing (Undefined), as in the text it came from
            Step(label, sel, state, 0, null)
        }
        val steps = read.takeLast(MAX_STEPS).toMutableList()
        val i = jsRound(toNumber(prop(data, "i"))) - (read.size - steps.size)
        if (!(i >= 0 && i < steps.size)) return null
        // deleted own recipes may differ; everything else must be the frame as it stands
        val present = steps[i.toInt()].state
        present.ownId = f.ownId
        return if (present.same(f)) History(i.toInt(), steps) else null
    }

    /**
     * Call it once, after env() and before anything listens; it emits nothing. Reads the snapshot [hot] (the value
     * of dump(), or of Json.parse) if it is one, else storage, else starts fresh.
     */
    fun load(hot: Any? = null): LoadInfo {
        gesture = null
        histories.clear()
        views.clear()
        ownPhoto = null
        noMerge = true
        dirty = false
        canPersist = true
        stopTimer()
        ui.hidden = false
        ui.view = null

        var from = "fresh"
        var lostOwn = false
        var data = if (finite(prop(hot, "v")) == VERSION.toDouble()) normalStore(prop(hot, "store")) else null
        if (data != null) {
            from = "hot"
            lostOwn = prop(hot, "lostOwn") == true
            val flags = prop(hot, "ui")
            ui.hidden = prop(flags, "hidden") == true
            ui.view = prop(flags, "view") as? String
            readStorage()                         // a foreign version under our key must stay untouched
        } else {
            data = readStorage()
            if (data != null) from = "storage"
        }
        store = data ?: freshStore()
        pendingOwn = store.ownLast
        if (store.ownOpen) lostOwn = true         // also after a plain restart
        lastDemo = store.frame
        loaded = true
        for ((id, f) in store.frames) {
            histories[id] = (if (from == "hot") normalHistory(prop(prop(hot, "histories"), id), f) else null) ?: newHistory(f)
        }
        return LoadInfo(from, lostOwn, ui.hidden, ui.view)
    }

    // ---- Reading (do not write into what these return)

    /** The current frame: always the live object. */
    val frame: Frame get() = cur()
    /** A scene id or "own". */
    val frameId: String get() = store.frame
    val frames: Map<String, Frame> get() = store.frames
    val settings: Settings get() = store.settings

    fun film(): FilmRecord = curFilm()
    fun paper(): PaperRecord? = UI.paperOf(cur())
    /** The shown value: a Double, or an id for "film" and "paper". */
    fun get(id: String): Any? = UI.frameGet(cur(), id)
    /** The shown value of a numeric control. */
    fun num(id: String): Double = get(id) as? Double ?: throw IllegalArgumentException("$id is not a numeric control")
    /** «как у плёнки» follows the value, not the touched flag. */
    fun read(id: String): Readout = Fmt.read(id, get(id), curFilm(), if (id in Ids.given) isModified(id) else null)
    fun cell(id: String): String = Fmt.cell(id, get(id), curFilm())
    fun label(id: String): String = UI.label(id, curFilm())
    fun formula(): Formula = UI.formula(cur())
    fun isModified(id: String): Boolean = UI.frameModified(cur(), id)
    fun placeModified(placeId: String): Boolean = UI.placeModified(cur(), placeId)
    /** Anything «Сбросить поправки» would change. */
    fun anyModified(): Boolean = cur().let { f ->
        !UI.frameNew(f.film)!!.also {
            it.ownId = f.ownId
            if (!UI.frameModified(f, "paper")) it.paperHand = f.paperHand      // a waiting paper changes nothing
        }.same(f)
    }
    fun isTouched(id: String): Boolean = id in cur().touched
    fun places(): List<Place> = UI.places(curFilm())
    fun place(): Place = UI.place(cur().sel.place, curFilm())!!
    /** The live history of the current frame. */
    fun history(): History = hist()
    fun canUndo(): Boolean = hist().i > 0
    fun canRedo(): Boolean = hist().let { it.i < it.list.size - 1 }
    /** The entries in the order added. */
    fun strip(): List<String> = store.strip.toList()
    fun onStrip(entry: String? = null): Boolean = (entry ?: applied()) in store.strip
    fun own(): List<Own> = store.own.toList()
    fun ownById(n: Int): Own? = ownRec(n)
    /** The size of the own photo held, or null. */
    fun ownPhoto(): Size? = ownPhoto
    /** Zoom and centre of the current frame; memory only. */
    fun view(): ViewPos = views[store.frame] ?: ViewPos()
    /** Remembers the view of the current frame; no event. Zoom 0 or NaN becomes 1, a centre that is not finite 0.5. */
    fun setView(v: ViewPos?) {
        if (v == null) views.remove(store.frame)
        else views[store.frame] = ViewPos(if (v.zoom.isNaN() || v.zoom == 0.0) 1.0 else v.zoom, finite(v.cx) ?: 0.5, finite(v.cy) ?: 0.5)
    }

    /** Another look on the current frame, for thumbnails and the film peek: a film id, UI.NONE or "own:<n>"; null if unknown. */
    fun lookFor(entry: String?): EngineLook? {
        if (entry != null && entry.startsWith("own:")) return lookForOwn(ownNumber(entry) ?: return null)
        val film = filmRec(entry) ?: return null
        return UI.toEngine(UI.frameWithFilm(cur(), film))
    }

    /** What [applyRecipe] would give the engine. */
    fun lookForRecipe(kept: Frame): EngineLook = UI.toEngine(withRecipe(cur(), kept))

    fun lookForOwn(n: Int): EngineLook? = ownRec(n)?.let { UI.toEngine(UI.frameWithOwn(cur(), it)) }
}
