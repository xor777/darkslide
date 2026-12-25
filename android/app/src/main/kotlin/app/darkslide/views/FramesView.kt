package app.darkslide.views

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.darkslide.core.FilmLab
import app.darkslide.core.FrameEvent
import app.darkslide.core.FrameSource
import app.darkslide.core.Size
import app.darkslide.core.State
import app.darkslide.core.UI
import app.darkslide.core.has
import app.darkslide.core.t
import app.darkslide.core.toEngine
import app.darkslide.film.Thumb
import app.darkslide.io.Io
import app.darkslide.shell.Dot
import app.darkslide.shell.Edge
import app.darkslide.shell.Ico
import app.darkslide.shell.Page
import app.darkslide.shell.Shell
import app.darkslide.shell.T
import app.darkslide.shell.Txt
import app.darkslide.shell.Type
import app.darkslide.shell.ink
import app.darkslide.shell.press
import app.darkslide.shell.rememberPress
import app.darkslide.shell.sceneSource
import app.darkslide.shell.settled
import app.darkslide.shell.toParams
import app.darkslide.stage.Stage
import kotlin.math.abs
import kotlin.math.max
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** «Кадр»: «Открыть фото», the own photo, the demo frames. */
internal object FramesView {
    private val place = Place()

    /** What a frame looks like before it was ever developed: small, straight from its source. */
    private val previews = HashMap<String, Bitmap?>()
    /** Raised when Stage.shots or [previews] changed: they are not Compose state. */
    private var pictures by mutableIntStateOf(0)
    private var painting: Job? = null
    /** The own photo as it was opened, for «Вернуть» after closing it. The stage holds the same bitmap. */
    private var source: FrameSource? = null

    // js/scenes.js; SceneRecord has no size
    private val SIZES = mapOf("night" to Size(1200, 1600), "golden" to Size(1620, 1080), "target" to Size(1200, 1500))

    /** The full size of a frame, px. */
    fun size(id: String): Size = (if (id == "own") State.ownPhoto() else SIZES[id]) ?: Size(1200, 1600)

    fun opened() {
        place.top()
        shoot()
        paint()
    }

    fun changed(f: FrameEvent) {
        val s = f.source ?: return
        source = s
        Stage.shots.remove("own")                  // the picture of the photo before
        previews.remove("own")
        pictures++
        val base = s.base as? Bitmap ?: return
        Shell.scope.launch {
            val small = withContext(Dispatchers.Default) { runCatching { small(base) }.getOrNull() }
            if (source === s) { previews["own"] = small; pictures++ }
        }
    }

    /** The frame in hand as it looks now, so that the row with the dot is never an empty box. */
    private fun shoot() {
        if (!Stage.engine.hasSource() || Stage.engine.isLost()) return
        val id = State.frameId
        val from = source
        val look = UI.toEngine(State.frame)
        Shell.scope.launch {
            try {
                val shot = Stage.engine.renderThumb(Thumb(look.film?.id, look.paper?.id, look.toParams()), 96)
                if (id != "own" || from === source) { Stage.shots[id] = shot; pictures++ }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) { Shell.fail("the picture of the frame was not taken", e) }
        }
    }

    /** The scenes nobody has opened yet, one after another, away from the main thread; one attempt each. */
    private fun paint() {
        if (painting?.isActive == true) return
        painting = Shell.scope.launch {
            for (s in FilmLab.scenes.orEmpty()) {
                if (s.id == State.frameId || s.id in previews || Stage.shots[s.id] != null) continue
                previews[s.id] = withContext(Dispatchers.IO) {
                    runCatching {
                        val src = sceneSource(s.id)
                        val want = SIZES[s.id]
                        val b = src.base
                        // a scene :film does not have comes as another one: then the empty box is the truth
                        val same = want == null || abs(b.width.toFloat() / b.height - want.width.toFloat() / want.height) < .01f
                        val out = if (same) small(b) else null
                        if (out !== b) b.recycle()
                        src.emissive?.recycle()
                        out
                    }.getOrNull()
                }
                pictures++
            }
        }
    }

    private fun small(b: Bitmap): Bitmap {
        val k = 96f / max(b.width, b.height)
        if (k >= 1f) return b
        // by halves: one step from thousands of pixels to a hundred would shimmer
        var cur = b
        while (max(cur.width, cur.height) > 192) {
            val next = Bitmap.createScaledBitmap(cur, max(1, cur.width / 2), max(1, cur.height / 2), true)
            if (cur !== b) cur.recycle()
            cur = next
        }
        val out = Bitmap.createScaledBitmap(cur, max(1, Math.round(b.width * k)), max(1, Math.round(b.height * k)), true)
        if (cur !== b && cur !== out) cur.recycle()
        return out
    }

    private fun open(id: String) {
        val here = State.frameId == id
        Views.clearWay()
        if (!here) State.openFrame(id)
    }

    /** Closes the own photo; the file is untouched, and «Вернуть» brings the frame back with its history. */
    fun closeOwn() {
        val left = State.dumpOwn() ?: return
        val photo = source
        if (!State.closeOwn()) return
        val text = UI.t(if (UI.has("frames.closed")) "frames.closed" else "frames.own")
        if (photo == null) Edge.message(text)
        else Edge.message(text, UI.t("act.undo")) { if (source === photo) State.reviveOwn(left, photo) }
    }

    @Composable
    fun Body(scope: ColumnScope) = with(scope) {
        val now = settled { State.frameId }
        val own = settled { State.ownPhoto() }
        // with the own photo in the list the sheet still fits 320 x 644 dp at 115 % without scrolling
        val tight = own != null && !Page.layout.wide && Page.layout.ts == 1.15f
        Scroller(place, if (tight) 0f else 8f) {
            Line(UI.t("frames.open"), main = true) { Views.clearWay(); Io.pick() }
            Caption(UI.t("frames.cap"), 0f)
            Caption(UI.t("frames.one"), 4f)
            if (own != null) FrameRow("own", UI.t("frames.own"), UI.t("frames.size", "w" to own.width, "h" to own.height), own, now == "own", tight)
            for (s in FilmLab.scenes.orEmpty()) FrameRow(s.id, s.name, s.hint, size(s.id), now == s.id, tight)
        }
    }

    @Composable
    private fun FrameRow(id: String, name: String, hint: String, size: Size, on: Boolean, tight: Boolean) {
        val p = rememberPress()
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(
                // 60 high: with the own photo open the sheet still fits 320 x 644 dp without scrolling
                Modifier.weight(1f).heightIn(min = if (tight) 56.dp else 60.dp).press(p, selected = on, scroll = true) { open(id) }.padding(16.dp, if (tight) 1.5.dp else 4.dp),
                Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
            ) {
                Picture(id, size)
                Column(Modifier.weight(1f)) {
                    Txt(name, Type.word.free(), p.ink(if (on) T.ink else T.ink2), wrap = true)
                    val quiet = ink3
                    BasicText(hint, style = Type.label.free(), maxLines = if (Page.layout.ts > 1.15f) 3 else 2, overflow = TextOverflow.Ellipsis, color = { quiet })
                }
                Box(Modifier.size(4.dp)) { if (on) Dot() }
            }
            if (id == "own" && on) {                // what is closed can be brought back only while it is in hand
                val c = rememberPress()
                Box(Modifier.size(48.dp).press(c, UI.t("sheet.close"), scroll = true) { closeOwn() }, contentAlignment = Alignment.Center) {
                    val ink = c.ink()
                    Ico("plus", { ink.value }, Modifier.rotate(45f))
                }
            }
        }
    }

    @Composable
    private fun Picture(id: String, size: Size) {
        val b = remember(id, pictures) { (Stage.shots[id] ?: previews[id])?.takeIf { !it.isRecycled } }
        val w = b?.width ?: size.width
        val h = b?.height ?: size.height
        val k = 48f / max(1, max(w, h))
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            val box = Modifier.size(max(1f, w * k).dp, max(1f, h * k).dp)
            if (b != null) Image(remember(b) { b.asImageBitmap() }, null, box, contentScale = ContentScale.FillBounds)
            else Box(box.border(1.dp, T.line))
        }
    }
}
