package app.darkslide.views

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.darkslide.core.Fmt
import app.darkslide.core.State
import app.darkslide.core.UI
import app.darkslide.core.has
import app.darkslide.core.label
import app.darkslide.core.paras
import app.darkslide.core.t
import app.darkslide.shell.Back
import app.darkslide.shell.Check
import app.darkslide.shell.Edge
import app.darkslide.shell.Ico
import app.darkslide.shell.Page
import app.darkslide.shell.Perf
import app.darkslide.shell.Sheets
import app.darkslide.shell.Shell
import app.darkslide.shell.T
import app.darkslide.shell.Txt
import app.darkslide.shell.Type
import app.darkslide.shell.ink
import app.darkslide.shell.press
import app.darkslide.shell.rememberPress
import app.darkslide.shell.settled
import kotlin.math.max
import kotlinx.coroutines.delay

/** «Ещё»: the actions on the frame, the settings, the texts. */
internal object MoreView {
    private val LICENCES = listOf("golos_text_OFL.txt", "martian_mono_OFL.txt")

    private val list = Place()
    private val page = Place()
    /** "how", "honest" or "fonts" while a text stands over the list. */
    private var card by mutableStateOf<String?>(null)

    fun init() = Back.on(15, { card != null && Sheets.name == "more" }) { card = null }
    fun opened() { list.top(); card = null }
    fun closed() { card = null }
    fun open(name: String?) { page.top(); card = name }

    @Composable
    fun Body(scope: ColumnScope) = with(scope) {
        val c = card
        if (c == null) Scroller(list) { List() } else Scroller(page) { Card(c) }
    }

    @Composable
    private fun List() {
        Line(UI.t("more.recipe"), main = true) { Sheets.open("recipe") }
        Line(UI.t("more.history"), main = true) { Sheets.open("history") }
        ResetPlace()

        Tiles(UI.t("more.size"), sizes(), main = true, mono = true, across = 2)
        val type = settled { State.settings.exportType }
        Tiles(UI.t("more.type"), listOf("jpeg", "png").map { t -> Tile(UI.t("more.type.$t"), t == type) { State.setting("exportType", t) } }, main = true, mono = true)
        Caption(UI.t("more.grain"))

        Box(Modifier.padding(top = 8.dp, bottom = 8.dp).fillMaxWidth().height(1.dp).background(T.line))

        val ruler = settled { State.settings.ruler }
        Tiles(UI.t("more.ruler"), listOf("tape", "needle").map { r -> Tile(UI.t("more.ruler.$r"), r == ruler) { State.setting("ruler", r) } })
        Switch("more.click", "click")
        Switch("more.hist", "histogram")
        Speed()
        val any = settled { State.anyModified() }
        Line(UI.t("more.resetAll"), inert = !any) { if (State.resetAll() != null) undoable("reset.all") }
        val ts = settled { State.settings.textScale }
        Tiles(UI.t("more.font"), listOf(1.0 to "100", 1.15 to "115", 1.3 to "130").map { (v, n) -> Tile(UI.t("more.font.$n"), v == ts) { State.setting("textScale", v) } }, mono = true)
        Switch("more.check", "check")
        if (Page.check) Check.counts.let { Caption(UI.t("check.line", "a" to it.cancelled, "b" to it.undone, "c" to it.savetouch)) }

        Line(UI.t("more.how")) { open("how") }
        Line(UI.t("more.honest")) { open("honest") }
        Line(UI.t("more.licences")) { open("fonts") }
        Mark(Modifier.padding(16.dp, 16.dp, 16.dp, 12.dp))
    }

    private fun undoable(said: String) = Edge.message(UI.t(said), UI.t("act.undo")) { State.undo() }

    @Composable
    private fun Switch(label: String, key: String) {
        val on = settled(key) { State.setting(key) == true }
        Line(UI.t(label), UI.t(if (on) "more.on" else "more.off")) { State.setting(key, State.setting(key) != true) }
    }

    private data class Reset(val what: String, val dirty: Boolean, val said: String)

    /** «Сбросить: Фактура»; in «Плёнка» the one thing it resets is «Сила», and the row says so. */
    @Composable
    private fun ResetPlace() {
        val r = settled {
            val place = State.place()
            if (place.id == "film") Reset(UI.label("strength", State.film()), State.isModified("strength"), "reset.strength")
            else Reset(place.label, State.placeModified(place.id), "reset." + place.labelId.removePrefix("place."))
        }
        Line(UI.t("more.resetPlace", "place" to r.what), main = true, inert = !r.dirty) { if (State.resetPlace() != null) undoable(r.said) }
    }

    @Composable
    private fun sizes(): List<Tile> {
        val full = settled { FramesView.size(State.frameId) }
        val set = settled { State.settings.exportEdge }
        val long = max(full.width, full.height)
        val edges = listOf(0, 3000, 2048, 1280).filter { it < long }
        val now = if (set in edges) set else 0            // an edge this frame is too small for means: full size
        return edges.map { e ->
            val k = if (e == 0) 1.0 else e.toDouble() / long
            Tile(UI.t("more.size.tile", "w" to Math.round(full.width * k).toInt(), "h" to Math.round(full.height * k).toInt()), e == now) { State.setting("exportEdge", e) }
        }
    }

    @Composable
    private fun Speed() {
        var r by remember { mutableStateOf(Perf.report()) }
        LaunchedEffect(Unit) { while (true) { delay(1000); r = Perf.report() } }
        val none = UI.t("more.speed.none")
        val text = if (r.frame == null && UI.has("more.speed.wait")) UI.t("more.speed.wait") else UI.t("more.speed",
            "a" to (r.frame?.toString() ?: none), "b" to (r.thumb?.let { if (it < 1) "<1" else it.toString() } ?: none))
        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(16.dp, 6.dp), contentAlignment = Alignment.CenterStart) {
            Txt(text, Type.word.free(), T.ink2, wrap = true)
        }
        if (r.tier < 2f) {
            // pixels of the photo per dp: at rest all the screen has, during a drag tier / 2 of them (ENGINE2-READY, setRenderScale)
            val rest = Page.layout.density.toDouble()
            fun say(v: Double) = Fmt.number(v, if (v % 1 == 0.0) 0 else if (v * 10 % 1 == 0.0) 1 else 2)
            Caption(UI.t("more.slow", "r" to say(rest * r.tier / 2), "n" to say(rest)))
        }
    }

    // ---- The texts

    @Composable
    private fun Card(name: String) {
        val p = rememberPress()
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).press(p, scroll = true) { card = null }.padding(16.dp, 6.dp),
            Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
        ) {
            val ink = p.ink(T.ink)
            Ico("back", { ink.value })
            Txt(UI.t("more.back"), Type.word.free(), ink)
        }
        Column(Modifier.fillMaxWidth().padding(16.dp, 4.dp, 16.dp, 16.dp)) {
            if (name == "how") Mark(Modifier.padding(0.dp, 8.dp, 0.dp, 12.dp))
            Txt(if (name == "fonts") UI.t("more.licences") else UI.t("more.$name"), Type.title.free(), T.ink, Modifier.padding(bottom = 12.dp), wrap = true)
            if (name == "fonts") for (file in LICENCES) Licence(file)
            else for (text in UI.paras("$name.text")) Txt(text, Type.body.free(), T.ink2, Modifier.padding(bottom = 12.dp), wrap = true)
        }
    }

    @Composable
    private fun Licence(file: String) {
        val paras = remember(file) {
            try {
                paragraphs(Shell.app.assets.open("licences/$file").use { it.readBytes().toString(Charsets.UTF_8) })
            } catch (e: Exception) { Shell.fail("the licence $file is missing", e); emptyList() }
        }
        paras.forEachIndexed { i, text ->
            if (text.isEmpty()) Box(Modifier.padding(bottom = 12.dp).fillMaxWidth().height(1.dp).background(T.line))
            else Txt(text, if (i == 0) Type.word.free() else Type.label.free(), if (i == 0) T.ink else T.ink2, Modifier.padding(bottom = 12.dp), wrap = true)
        }
        Box(Modifier.height(16.dp))
    }

    /** The text of a licence without its hard line breaks; an empty paragraph is a ruled line. A heading in capitals keeps its own line. */
    internal fun paragraphs(text: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        fun end() { if (cur.isNotEmpty()) out.add(cur.toString()); cur.clear() }
        var heading = false
        for (raw in text.replace("\r\n", "\n").split('\n')) {
            val l = raw.trim()
            if (l.isEmpty()) { end(); continue }
            if (l.length > 9 && l.all { it == '-' }) { end(); if (out.lastOrNull() != "") out.add(""); continue }
            val first = cur.isEmpty()
            if (!first) cur.append(if (heading) '\n' else ' ')
            cur.append(l)
            heading = first && l == l.uppercase() && l.any { it.isLetter() }
        }
        end()
        return out
    }
}
