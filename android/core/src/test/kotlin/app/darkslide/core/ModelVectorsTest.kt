package app.darkslide.core

import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.zip.GZIPInputStream
import kotlin.math.abs

/**
 * Replays what tools/gen-model-vectors.mjs recorded from the mockup's JavaScript: the same calls and the same actions
 * must give the same answers. Numbers of pure functions may differ by 1e-9 (positions on the tape go through
 * logarithms); everything a user sees, and every text, must be equal character for character.
 */
class ModelVectorsTest {
    private val vectors: Map<*, *> by lazy {
        val stream = javaClass.getResourceAsStream("/model-vectors.json.gz") ?: error("run tools/gen-model-vectors.mjs")
        Json.parse(GZIPInputStream(stream).use { it.readBytes().toString(Charsets.UTF_8) }) as Map<*, *>
    }
    private val log = UI.log
    private val films = FilmLab.films
    private val scenes = FilmLab.scenes

    private val native = Copy.native

    // the mockup's own words are compared: without the native replacements (NativeDeckTest reads those)
    @Before fun quiet() { UI.log = { _, _ -> }; Copy.native = emptyMap() }
    @After fun restore() { UI.log = log; Copy.native = native; FilmLab.films = films; FilmLab.scenes = scenes }

    // ---- comparing

    private var comparisons = 0
    private val wrong = ArrayList<String>()

    private fun differ(where: String, want: Any?, got: Any?) {
        val a = text(want)
        val b = text(got)
        val at = maxOf(0, a.commonPrefixWith(b).length - 200)          // long texts: from shortly before the first difference
        wrong.add("$where\n   want ${short(a.drop(at))}\n   got  ${short(b.drop(at))}")
    }
    private fun text(v: Any?) = if (v is String) v else Json.stringify(v)
    private fun short(v: Any?) = text(v).let { if (it.length > 700) it.take(700) + "…" else it }

    private fun same(a: Any?, b: Any?): Boolean = when {
        a == null && b is Double -> b.isNaN() || b.isInfinite()          // how JSON writes them
        a is Number && b is Number -> a.toDouble().let { x -> b.toDouble().let { y -> x == y || abs(x - y) <= 1e-9 * maxOf(1.0, abs(x)) } }
        a is Map<*, *> && b is Map<*, *> -> a.size == b.size && a.keys.map { it.toString() }.zip(b.keys.map { it.toString() }).all { (k, l) -> k == l } && a.keys.all { same(a[it], b[it]) }
        a is List<*> && b is List<*> -> a.size == b.size && a.indices.all { same(a[it], b[it]) }
        else -> a == b
    }

    private fun check(where: () -> String, want: Any?, got: Any?) {
        comparisons++
        if (!same(want, got)) differ(where(), want, got)
    }

    private fun report(what: String) {
        println("$what: $comparisons comparisons, ${wrong.size} differences")
        if (wrong.isNotEmpty()) fail("${wrong.size} differences in $what, the first ones:\n" + wrong.take(12).joinToString("\n"))
    }

    // ---- pure functions

    private fun stops(l: List<Stop>?) = l?.map { linkedMapOf("v" to it.v, "p" to it.p, "name" to it.name, "end" to it.end) }
    private fun look(l: EngineLook?) = l?.let { linkedMapOf("film" to it.film?.id, "paper" to it.paper?.id, "params" to it.params, "strength" to it.strength) }
    private fun parts(f: Formula) = f.parts.map { linkedMapOf("id" to it.id, "lead" to it.lead, "text" to it.text, "tail" to it.tail) }

    private fun pure(name: String, a: List<Any?>): Any? {
        fun s(i: Int) = a[i] as String
        fun n(i: Int) = (a[i] as Number).toDouble()
        fun k(i: Int) = (a[i] as Number).toInt()
        return when (name) {
            "filmOf" -> UI.filmOf(a[0])?.let {
                linkedMapOf("id" to it.id, "name" to it.name, "short" to it.short, "code" to it.code, "group" to it.group, "type" to it.type, "iso" to it.iso,
                    "paper" to it.paper, "papers" to it.papers, "defaults" to it.defaults)
            }
            "t" -> UI.t(s(0))
            "tv" -> UI.t(s(0), (a[1] as Map<*, *>).entries.associate { it.key.toString() to it.value })
            "max" -> UI.copy.max(s(0))
            "paras" -> UI.paras(s(0))
            "ids" -> linkedMapOf("places" to UI.ids.places, "controls" to UI.ids.controls, "light" to UI.ids.light, "recipe" to UI.ids.recipe, "given" to UI.ids.given)
            "catalogue" -> linkedMapOf(
                "films" to FilmLab.films.map { linkedMapOf("id" to it.id, "name" to it.name, "short" to it.short, "code" to it.code, "group" to it.group, "type" to it.type,
                    "iso" to it.iso, "paper" to it.paper, "papers" to it.papers, "defaults" to it.defaults, "label" to it.label) },
                "papers" to FilmLab.papers.map { linkedMapOf("id" to it.id, "name" to it.name, "short" to it.short, "code" to it.code, "hardness" to it.hardness, "bw" to it.bw, "note" to it.note) })
            "icon" -> UI.icon(s(0))
            "curveGlyph" -> UI.curveGlyph(k(0), k(1))
            "number" -> UI.fmt.number(n(0), k(1), a[2] as Boolean)
            "half" -> UI.fmt.half(n(0))
            "grade" -> listOf(UI.grade.gradient(n(0)), UI.grade.harman(n(0)), UI.grade.half(n(0)))
            "fromHarman" -> UI.grade.fromHarman(n(0))
            "seats" -> UI.grade.seats.map { linkedMapOf("v" to it.v, "half" to it.half, "name" to it.name, "end" to it.end) }
            "formatStops" -> UI.formatStops.map { linkedMapOf("v" to it.v, "name" to it.name) }
            "places" -> UI.places(a[0]).map { p ->
                linkedMapOf("id" to p.id, "label" to p.label, "labelId" to p.labelId, "controls" to p.controls,
                    "cells" to p.cells.map { linkedMapOf("id" to it.id, "face" to it.face) }, "first" to p.first, "note" to p.note)
            }
            "papersOf" -> UI.papersOf(a[0]).map { it.id }
            "control" -> UI.control(s(0), a[1])?.let { c ->
                val m = linkedMapOf("id" to c.id, "place" to c.place, "kind" to c.kind, "label" to c.label, "labelId" to c.labelId, "available" to c.available,
                    "min" to c.min, "max" to c.max, "coarse" to c.coarse, "fine" to c.fine, "decimals" to c.decimals, "signed" to c.signed, "def" to c.def, "neutral" to c.neutral,
                    "given" to c.given, "face" to c.face, "faceOf" to c.faceOf, "keypad" to c.keypad, "proba" to c.proba, "whole" to c.whole,
                    "store" to c.store, "key" to c.key, "sign" to c.sign, "engine" to c.engine, "gain" to c.gain)
                if (c.kind == "film" || c.kind == "paper") listOf("min", "max", "coarse", "fine").forEach { m.remove(it) }      // undefined in JavaScript
                m
            }
            "defaultOf" -> UI.defaultOf(s(0), a[1])
            "neutralOf" -> UI.neutralOf(s(0), a[1])
            "range" -> UI.fmt.range(s(0), a[1]).let { linkedMapOf("min" to it.min, "max" to it.max) }
            "name" -> UI.fmt.name(s(0), a[1])
            "label" -> UI.label(s(0), a[1])
            "placeOf" -> UI.placeOf(s(0))
            "cell" -> UI.fmt.cell(s(0), a[1], a[2])
            "code" -> UI.fmt.code(s(0), a[1], a[2])
            "read" -> UI.fmt.read(s(0), a[1], a[2], a[3] as Boolean).let { linkedMapOf("num" to it.num, "word" to it.word) }
            "proba" -> UI.probaSteps(s(0), a[1], a[2])
            "scale" -> UI.scale(s(0), a[1])!!.let {
                linkedMapOf("id" to it.id, "kind" to it.kind, "min" to it.min, "max" to it.max, "def" to it.def, "length" to it.length, "coarse" to it.coarse,
                    "fine" to it.fine, "named" to it.named, "stops" to stops(it.stops))
            }
            "tape" -> {
                val c = UI.scale(s(0), a[1])!!
                val v = n(2)
                listOf(c.p(v), c.v(c.p(v) + 3), c.clamp(v), c.round(v, Gear.COARSE), c.round(v, Gear.FINE), c.snap(v), c.step(v, 1, Gear.COARSE), c.step(v, -1, Gear.COARSE),
                    c.step(v, 1, Gear.FINE), c.step(v, -1, Gear.FINE), c.page(v, 1), c.page(v, -1))
            }
            "ticks" -> UI.scale(s(0), a[1])!!.ticks(s(2), a[3] as Double?, a[4] as Double?).map { linkedMapOf("v" to it.v, "p" to it.p, "kind" to it.kind, "label" to it.label) }
            "parse" -> UI.recipe.parse(a[0] as String?).let { linkedMapOf("patch" to it.patch, "understood" to it.understood, "skipped" to it.skipped) }
            "frameNormal" -> UI.frameNormal(a[0])?.toJson()
            "frame" -> {
                val f = UI.frameNormal(a[0])!!
                val x = UI.frameWithFilm(f, a[1])
                linkedMapOf("next" to x.toJson(), "look" to look(UI.toEngine(x)), "formula" to UI.formula(x).let { linkedMapOf("text" to it.text, "parts" to parts(it)) },
                    "text" to UI.recipe.text(x), "light" to UI.recipe.lightLines(x), "facts" to UI.recipe.facts(x),
                    "back" to UI.recipe.apply(f, UI.recipe.parse(UI.recipe.text(x)).patch).toJson(),
                    "without" to UI.ids.controls.map { UI.frameWithout(x, "control", it).toJson() }, "places" to UI.ids.places.map { UI.frameWithout(x, "place", it).toJson() })
            }
            "sweep" -> sweep(s(0), a[1])
            "pair" -> {
                val f = UI.frameNormal(a[0])!!
                val x = UI.frameWithFilm(f, a[1])
                listOf(x, UI.frameWithFilm(x, f.film)).map { y ->
                    fnv(Json.stringify(listOf(y.toJson(), look(UI.toEngine(y)), UI.formula(y).let { linkedMapOf("text" to it.text, "parts" to parts(it)) }, UI.recipe.text(y), UI.recipe.facts(y),
                        UI.ids.controls.map { UI.frameModified(y, it) }, UI.recipe.apply(f, UI.recipe.parse(UI.recipe.text(y)).patch).toJson())))
                }
            }
            else -> error("no pure function $name")
        }
    }

    // Every value of a scale and every position of a finger; the numbers must be equal, not close.
    private fun sweep(id: String, film: Any?): List<String> {
        val s = UI.scale(id, film)!!
        val rows = ArrayList<Any?>()
        val half = s.fine / 2
        for (k in jsRound(s.min / half).toInt() - 3..jsRound(s.max / half).toInt() + 3) {
            val v = k * half
            fun read(touched: Boolean) = UI.fmt.read(id, v, film, touched).let { linkedMapOf("num" to it.num, "word" to it.word) }
            rows.add(listOf(v, s.round(v, Gear.COARSE), s.round(v, Gear.FINE), s.snap(v), s.step(v, 1, Gear.COARSE), s.step(v, -1, Gear.COARSE), s.step(v, 1, Gear.FINE), s.step(v, -1, Gear.FINE),
                s.page(v, 1), s.page(v, -1), UI.probaSteps(id, v, film), UI.fmt.cell(id, v, film), UI.fmt.code(id, v, film), read(true), read(false)))
        }
        for (k in -20..1300) s.v(k / 2.0).let { v -> rows.add(listOf(s.round(v, Gear.COARSE), s.round(v, Gear.FINE), s.snap(v))) }
        return rows.chunked(50).map { fnv(Json.stringify(it)) }
    }

    @Test fun pureFunctionsGiveTheSameAnswers() {
        for ((name, calls) in vectors["pure"] as Map<*, *>) for (call in calls as List<*>) {
            val (args, want) = call as List<*>
            val got = try { pure(name as String, args as List<Any?>) } catch (e: Exception) { "threw $e" }
            check({ "$name${short(args)}" }, want, got)
        }
        assertTrue(comparisons > 10000)
        report("pure functions")
    }

    // ---- sequences

    private class Session(val stored: String?) {
        val bus = Bus()
        val s = StateModel(bus)
        var mem = stored
        var broken = false
        var clock = 100000L
        val timers = ArrayList<Pair<Long, () -> Unit>>()
        val log = ArrayList<String>()
        val tokens = ArrayList<OwnToken>()
        var dumped = ""
    }

    private fun fnv(s: String): String {
        if (vectors["raw"] == true) return s                           // --raw of the generator: to see what a hash hides
        var h = 0x811c9dc5L
        for (c in s) h = ((h xor c.code.toLong()) * 0x01000193L) and 0xffffffffL
        return h.toString(16)
    }

    private fun step(s: Step?) = s?.let { linkedMapOf("label" to it.label.toJson(), "sel" to it.sel?.toJson()) }

    private fun payload(p: Any?): Map<String, Any?> = when (p) {
        is FrameEvent -> linkedMapOf("id" to p.id, "prev" to p.prev, "source" to p.source?.let { linkedMapOf("width" to it.width, "height" to it.height) }, "fresh" to p.fresh)
        is ValueEvent -> linkedMapOf<String, Any?>("id" to p.id, "v" to p.v, "live" to p.live).also { if (p.cancelled) it["cancelled"] = true }
        is LookEvent -> linkedMapOf("film" to p.film, "paper" to p.paper)
        is SelectEvent -> linkedMapOf("place" to p.place, "control" to p.control)
        is CommitEvent -> linkedMapOf<String, Any?>("step" to step(p.step), "merged" to p.merged).also { if (p.removed) it["removed"] = true }
        is HistoryEvent -> linkedMapOf("i" to p.i, "n" to p.n, "kind" to p.kind, "step" to step(p.step))
        is StripEvent -> linkedMapOf("entry" to p.entry, "on" to p.on)
        is OwnEvent -> linkedMapOf("id" to p.id, "kind" to p.kind)
        is SettingEvent -> linkedMapOf("key" to p.key, "v" to p.v)
        else -> error("$p")
    }

    private fun open(stored: String?): Session {
        val x = Session(stored)
        x.s.env(object : ModelEnv {
            override val storage = object : ModelStorage {
                override fun getItem(key: String): String? { check(!x.broken); return x.mem }
                override fun setItem(key: String, value: String) { check(!x.broken); check(key == "proyavka.v1"); x.mem = value }
            }
            override fun now() = x.clock
            override fun setTimeout(ms: Long, fn: () -> Unit): Any = Pair(x.clock + ms, fn).also { x.timers.add(it) }
            override fun clearTimeout(id: Any) { x.timers.removeAll { it === id } }
        })
        for (type in listOf("frame", "value", "look", "select", "commit", "history", "strip", "own", "setting")) {
            x.bus.on(type) { p ->
                val h = x.s.history()
                x.log.add(Json.stringify(listOf(type, payload(p), h.i, h.steps.size, x.s.formula().text)))
            }
        }
        return x
    }

    private fun record(x: Session): Map<String, String> {
        val s = x.s
        val f = s.frame
        val h = s.history()
        val formula = s.formula()
        val r = linkedMapOf("frame" to Json.stringify(f.toJson()), "frameId" to s.frameId, "lastDemo" to s.lastDemo, "frames" to s.frames.keys.joinToString(" "),
            "formula" to formula.text, "parts" to Json.stringify(parts(formula)),
            "recipe" to UI.recipe.text(f), "light" to UI.recipe.lightLines(f).joinToString("\n"), "facts" to UI.recipe.facts(f).joinToString("\n"))
        for (id in UI.ids.controls) {
            val rd = s.read(id)
            r["c.$id"] = listOf(Json.stringify(s.get(id)), s.cell(id), rd.num, rd.word, s.label(id), s.isModified(id), s.isTouched(id), s.shown(id)).joinToString("|")
        }
        r["places"] = UI.ids.places.joinToString("") { if (s.placeModified(it)) "1" else "0" } + (if (s.anyModified()) 1 else 0) + s.place().id
        r["engine"] = Json.stringify(look(UI.toEngine(f)))
        r["hist"] = listOf(h.i, h.steps.size, s.canUndo(), s.canRedo(), UI.stepText(h.steps[h.i])).joinToString("|")
        r["steps"] = fnv(Json.stringify(h.steps.map { it.toJson() }))
        r["strip"] = Json.stringify(listOf(s.strip(), s.applied(), s.onStrip()))
        r["own"] = Json.stringify(s.own().map { it.toJson() })
        r["photo"] = Json.stringify(s.ownPhoto()?.let { linkedMapOf("width" to it.width, "height" to it.height) })
        r["view"] = Json.stringify(s.view().let { linkedMapOf("zoom" to it.zoom, "cx" to it.cx, "cy" to it.cy) })
        r["settings"] = Json.stringify(s.settings.toJson())
        r["ui"] = Json.stringify(linkedMapOf("hidden" to s.ui.hidden, "view" to s.ui.view))
        r["stored"] = x.mem ?: "null"
        r["log"] = x.log.joinToString("\n")
        return r
    }

    private fun act(x: Session, op: String, a: List<Any?>): Any? {
        val s = x.s
        fun str(i: Int) = a[i] as String?
        fun int(i: Int) = (a[i] as Number).toInt()
        fun info(i: LoadInfo) = linkedMapOf("from" to i.from, "lostOwn" to i.lostOwn, "hidden" to i.hidden, "view" to i.view)
        fun pasted(p: PasteResult) = linkedMapOf("understood" to p.understood, "skipped" to p.skipped, "step" to step(p.step))
        return when (op) {
            "start" -> null
            "set" -> s.set(str(0)!!, a[1], a[2] as Boolean)
            "commit" -> step(s.commit())
            "cancel" -> s.cancel()
            "reset" -> step(s.reset(str(0)!!))
            "resetPlace" -> step(s.resetPlace(str(0)))
            "resetAll" -> step(s.resetAll())
            "applyFilm" -> step(s.applyFilm(str(0)))
            "setPaper" -> step(s.setPaper(str(0)))
            "applyOwn" -> step(s.applyOwn(int(0)))
            "undo", "redo" -> (if (op == "undo") s.undo() else s.redo())?.let { st ->
                val line = UI.undoLine(op, st)
                listOf(step(st), UI.partsText(line), line.map { if (it.icon != null) mapOf("icon" to it.icon) else mapOf("text" to it.text) })
            }
            "jump" -> step(s.jump(int(0)))
            "paste" -> pasted(s.paste(str(0)))
            "pasteOwnText" -> pasted(s.paste(UI.recipe.text(s.frame)))
            "select" -> s.select(str(0)!!, str(1))
            "pick" -> s.pick(str(0)!!)
            "walk" -> s.walk(int(0))
            "openFrame" -> s.openFrame(str(0)!!, (a[1] as List<*>?)?.let { FrameSource(null, (it[0] as Double).toInt(), (it[1] as Double).toInt()) })
            "closeOwn" -> s.closeOwn()
            "toggleStrip" -> s.toggleStrip(str(0))
            "saveOwn" -> s.saveOwn()?.toJson()
            "deleteOwn" -> s.deleteOwn(int(0))?.let { x.tokens.add(it); linkedMapOf("own" to it.own.toJson(), "index" to it.index, "strip" to it.strip, "frames" to it.frames) }
            "restoreOwn" -> s.restoreOwn(x.tokens.getOrNull(int(0)))
            "setting" -> s.setting(str(0)!!, a[1])
            "hintDone" -> { s.hintDone(str(0)!!); null }
            "hintSeen" -> s.hintSeen(str(0)!!)
            "setView" -> { s.setView((a[0] as Map<*, *>?)?.let { ViewPos(toNumber(it["zoom"]), toNumber(it["cx"]), toNumber(it["cy"])) }); null }
            "hook" -> {
                var off = {}
                off = x.bus.on(str(0)!!) { off(); x.log.add(Json.stringify(listOf("hook", a[1], act(x, a[1] as String, a[2] as List<Any?>)))) }
                null
            }
            "lookFor" -> look(s.lookFor((a[0] as? Map<*, *>)?.get("film") as String? ?: a[0] as? String))
            "ui" -> { s.ui.hidden = a[0] as Boolean; s.ui.view = str(1); null }
            "flush" -> { s.flush(); null }
            "break" -> { x.broken = a[0] as Boolean; null }
            "store" -> { x.mem = str(0); null }
            "tick" -> {
                x.clock += int(0)
                while (true) {
                    val due = x.timers.filter { it.first <= x.clock }.minByOrNull { it.first } ?: break
                    x.timers.removeAll { it === due }
                    due.second()
                }
                null
            }
            "dump" -> { x.dumped = Json.stringify(s.dump()); fnv(x.dumped) }
            "load" -> info(s.load(a[0]))
            "loadDump" -> info(s.load(Json.parse(x.dumped)))
            else -> error("no action $op")
        }
    }

    @Test fun sequencesLeaveTheSameRecord() {
        var actions = 0
        for (q in vectors["sequences"] as List<*>) {
            q as Map<*, *>
            FilmLab.films = if (q["shake"] == true) shaken() else films
            FilmLab.scenes = (q["scenes"] as List<*>?)?.map { SceneRecord(it as String, "", "") }
            val x = open(q["stored"] as String?)
            val want = LinkedHashMap<String, Any?>()
            val before = wrong.size
            for ((n, entry) in (q["actions"] as List<*>).withIndex()) {
                val (op, args, answer, delta) = entry as List<*>
                want.putAll((delta as Map<*, *>).entries.associate { it.key as String to it.value })
                x.log.clear()
                actions++
                val at = { "«${q["name"]}», action $n $op${short(args)}" }
                try {
                    check(at, answer, act(x, op as String, args as List<Any?>))
                    val got = record(x)
                    for ((k, v) in want) check({ at() + ", field $k" }, v, got[k])
                    if (got.size != want.size) differ(at() + ", fields", want.keys.toList(), got.keys.toList())
                } catch (e: Exception) {
                    differ(at(), answer, "threw $e at ${e.stackTrace.take(4)}")
                }
                if (wrong.size > before) break            // what follows would only repeat it
            }
        }
        println("$actions actions")
        assertTrue(actions > 5000)
        report("sequences")
    }

    // The same other film defaults as shakeFilms() of the generator.
    private fun shaken(): List<FilmRecord> {
        fun r2(x: Double) = jsRound(x * 100) / 100
        return films.mapIndexed { i, f ->
            val d = LinkedHashMap(f.defaults)
            val grain = d.getValue("grain")
            val halation = d.getValue("halation")
            d["grain"] = r2(if (grain > 0.8) grain - 0.13 else grain + 0.07 + 0.01 * (i % 3))
            d["halation"] = r2(if (halation > 0.8) halation - 0.17 else halation + 0.11)
            d["bloom"] = r2(d.getValue("bloom") + 0.09)
            d["halationRadius"] = r2(minOf(2.0, d.getValue("halationRadius") * 1.15))
            d["grainSize"] = listOf(1.0, 0.65, 1.4)[i % 3]
            f.copy(defaults = d)
        }
    }
}
