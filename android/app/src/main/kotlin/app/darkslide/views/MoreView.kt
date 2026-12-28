package app.darkslide.views

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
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
import app.darkslide.DEV_BUILD
import app.darkslide.core.State
import app.darkslide.core.UI
import app.darkslide.core.has
import app.darkslide.core.label
import app.darkslide.core.paras
import app.darkslide.core.t
import app.darkslide.io.Hdr
import app.darkslide.shell.Back
import app.darkslide.shell.Check
import app.darkslide.shell.Edge
import app.darkslide.shell.Page
import app.darkslide.shell.Perf
import app.darkslide.shell.Sheets
import app.darkslide.shell.Shell
import app.darkslide.shell.T
import app.darkslide.shell.Txt
import app.darkslide.shell.Type
import app.darkslide.shell.ink
import app.darkslide.shell.settled
import kotlin.math.max
import kotlinx.coroutines.delay

/** «Ещё»: the actions on the frame, the settings, the texts. */
internal object MoreView {
    /** The licence texts in the order of the card: of the fonts, of the libraries, of the app's own code. */
    internal val FONTS = listOf("golos_text_OFL.txt", "martian_mono_OFL.txt")
    internal const val LIBRARIES = "apache-2.0.txt"
    internal const val OWN = "gpl-3.0.txt"

    private val list = Place()
    private val page = Place()
    /** "how" or "fonts" while a text stands over the list. */
    private var card by mutableStateOf<String?>(null)

    fun init() = Back.on(15, { card != null && Sheets.name == "more" }) { card = null }
    fun opened() { list.top(); card = null }
    fun closed() { card = null }
    fun open(name: String?) { page.top(); card = name }

    @Composable
    fun Body(scope: ColumnScope) = with(scope) {
        val c = card
        if (c == null) { ListHead(UI.t("more.title")); Scroller(list) { List() } }
        else { TextHead({ card = null }) { Title(UI.t(if (c == "fonts") "more.licences" else "more.how")) }; TextScroller(page.scroll) { Card(c) } }
    }

    @Composable
    private fun List() {
        // The frame: what is done with it. Two rows of two, all four in sight when the sheet opens.
        Acts(Act(UI.t("more.recipe")) { Views.beyond("recipe") }, Act(UI.t("more.history")) { Views.beyond("history") }, top = 4f)
        Resets()

        // The file that «Сохранить» writes
        Rule()
        Tiles(UI.t("more.size"), sizes(), mono = true, across = 2)
        val type = settled { State.settings.exportType }
        Choice(UI.t("more.type"), listOf("jpeg", "png").map { t -> Tile(UI.t("more.type.$t"), t == type) { State.setting("exportType", t) } }, mono = true)
        // whether the file keeps an HDR photo's brightness: a switch as the others are; a PNG has no place for it, and the row says so
        if (type == "jpeg") Line(UI.t("more.hdr"), UI.t(if (Hdr.on) "more.on" else "more.off")) { Hdr.on = !Hdr.on }
        else Line(UI.t("more.hdr"), UI.t("more.hdr.jpeg"), inert = true) {}

        // How the instrument behaves
        Rule()
        val ruler = settled { State.settings.ruler }
        Choice(UI.t("more.ruler"), listOf("tape", "needle").map { r -> Tile(UI.t("more.ruler.$r"), r == ruler) { State.setting("ruler", r) } })
        Switch("more.click", "click")
        Switch("more.hist", "histogram")
        val ts = settled { State.settings.textScale }
        Choice(UI.t("more.font"), listOf(1.0 to "100", 1.15 to "115", 1.3 to "130").map { (v, n) -> Tile(UI.t("more.font.$n"), v == ts) { State.setting("textScale", v) } }, mono = true)

        Rule()
        Line(UI.t("more.how")) { open("how") }
        Line(UI.t("more.licences")) { open("fonts") }

        // For whoever builds the app: the times and the count of spoiled gestures. In the debug build, and for as long as
        // «Проверка» is on
        if (DEV_BUILD || Page.check) {
            Speed()
            Switch("more.check", "check")
            if (Page.check) Check.counts.let { Caption(UI.t("check.line", "a" to it.cancelled, "b" to it.undone, "c" to it.savetouch)) }
        }
        Mark(Modifier.padding(16.dp, 16.dp, 16.dp, 12.dp))
    }

    private fun undoable(said: String) = Edge.message(UI.t(said), UI.t("act.undo")) { State.undo() }

    @Composable
    private fun Switch(label: String, key: String) {
        val on = settled(key) { State.setting(key) == true }
        Line(UI.t(label), UI.t(if (on) "more.on" else "more.off")) { State.setting(key, State.setting(key) != true) }
    }

    private data class Reset(val what: String, val dirty: Boolean, val said: String)

    /**
     * «Свет» and «Всё» under the arrow of the panel: the place that is open, and every correction. In «Плёнка» the one
     * thing the place resets is «Сила», and the button says so.
     */
    @Composable
    private fun Resets() {
        val r = settled {
            val place = State.place()
            if (place.id == "film") Reset(UI.label("strength", State.film()), State.isModified("strength"), "reset.strength")
            else Reset(place.label, State.placeModified(place.id), "reset." + place.labelId.removePrefix("place."))
        }
        val any = settled { State.anyModified() }
        Acts(
            Act(r.what, "reset", UI.t("more.resetPlace", "place" to r.what), inert = !r.dirty) { if (State.resetPlace() != null) undoable(r.said) },
            Act(UI.t("more.all"), "reset", UI.t("more.resetAll"), inert = !any) { if (State.resetAll() != null) undoable("reset.all") },
            top = 0f,
        )
    }

    @Composable
    private fun sizes(): List<Tile> {
        val full = settled { Demos.size(State.frameId) }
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
    }

    // ---- The texts

    @Composable
    private fun Card(name: String) {
        Spacer(Modifier.height(12.dp))
        if (name == "fonts") {
            // what is said in a line comes first; the texts themselves are long
            for (key in listOf("licences.own", "licences.names", "licences.libs")) Txt(UI.t(key), Type.label.even(), T.ink2, Modifier.padding(bottom = 8.dp), wrap = true)
            Box(Modifier.padding(top = 4.dp, bottom = 12.dp).fillMaxWidth().height(1.dp).background(T.line))
            for (file in FONTS) Licence(file)
            Licence(LIBRARIES)
            Licence(OWN)
        } else UI.paras("how.text").forEachIndexed { i, text ->
            if (i > 0) Spacer(Modifier.height(8.dp))
            if (text.isNotEmpty()) Txt(text, Type.body.even(), T.ink2, wrap = true)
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
