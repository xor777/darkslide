package app.darkslide.stage

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.RectF
import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.darkslide.core.FilmLab
import app.darkslide.core.FrameEvent
import app.darkslide.core.Ids
import app.darkslide.core.State
import app.darkslide.core.UI
import app.darkslide.core.frameCopy
import app.darkslide.core.toEngine
import app.darkslide.feel.Feel
import app.darkslide.feel.Signal
import app.darkslide.io.Io
import app.darkslide.roll.Loaded
import app.darkslide.roll.Looks
import app.darkslide.roll.Roll
import app.darkslide.roll.Shot
import app.darkslide.shell.Ease
import app.darkslide.shell.Edge
import app.darkslide.shell.Page
import app.darkslide.shell.Pointers
import app.darkslide.shell.SheetEvent
import app.darkslide.shell.Shell
import app.darkslide.shell.T
import app.darkslide.shell.main
import app.darkslide.shell.sceneSource
import app.darkslide.views.Kadry
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.android.awaitFrame
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Two fingers on the whole photo (native only): sideways they pull the film to the frame beside, closing they lead to the
 * sheet. What moves is a picture: a copy of the photo as the screen shows it, and beside it the small picture of the
 * neighbour, both drawn over the engine's surface ([Layer]) in one frame of the page. The engine rests meanwhile and opens
 * the new frame behind them; they go when it shows it. Lengths are px of the window.
 */
internal object Pull {
    /** The field between two frames, dp. */
    const val GAP = 12f
    /** The speed that lands a pull however short it is, dp/s. */
    const val THROW = 300f
    /** Without a neighbour the film follows at this share. */
    const val STIFF = 1 / 3f
    /** The sheet opens when the photo is let go smaller than this. */
    const val SMALL = .8f
    /** Once it is, it must grow a little more to count as large again: a trembling finger is told once. */
    private const val LARGE = .82f
    private const val LEAST = .3f
    private const val GLIDE = 180L
    private const val FADE = 120L
    private const val BAND_STAYS = 600L
    private const val KEPT = 3000L

    /** A frame of the film. [shot] is null for a demo frame, whose id is [key]. */
    internal class Pic(val key: String, val shot: Shot?, val w: Float, val h: Float) {
        var picture by mutableStateOf<ImageBitmap?>(null)
        /** Of the whole screen's sharpness: nothing better can come. */
        var sharp = false
        /** Its place among the frames of the view in sight, and in its shoot. */
        val at = if (shot == null) -1 else Roll.shown.indexOfFirst { it.key == key }
        val place = shot?.let(::placeOf).orEmpty()
        /** The loaded recipe it is seen through; null for a frame with its own. */
        val look = if (shot != null && shot.key !in Roll.marks) Loaded.stamp else null
        var load: Job? = null
        val onStage get() = Stage.shows(if (shot == null) key else "own") && (shot == null || Roll.hand?.key == key && Io.aim == null)
    }

    /** The pictures lie over the engine's. Compose state. */
    var up by mutableStateOf(false)
        private set
    private var here by mutableStateOf<Pic?>(null)
    /** What stands to the right and comes with a pull to the left: the frame that follows. */
    private var next by mutableStateOf<Pic?>(null)
    private var prev by mutableStateOf<Pic?>(null)
    /** How far the frame in hand stands from its place: what is left of a glide, and the fingers' way. */
    private var rest by mutableFloatStateOf(0f)
    private var way by mutableFloatStateOf(0f)
    private val off get() = rest + way
    private var alpha by mutableFloatStateOf(1f)

    /** Two fingers are on the whole photo; what they do may not be decided yet. */
    private var held = false
    private var pulling = false
    private var walled = false
    private var landed = false
    /** The engine shows [here]. */
    private var ready = true
    private var gliding: ValueAnimator? = null
    private var latching = false
    private var fading: ValueAnimator? = null
    private var watch: Job? = null
    private var copying: Job? = null
    /** The frame just left, sharp: a pull back at once finds it before its small copy has been made. */
    private var last: Pic? = null
    private var liftedAt = 0L

    /** The engine may be behind: neither a zoom nor one finger has anything to act on. */
    val behind get() = up && !ready
    val busy get() = up || held

    fun init() {
        UI.on("sheet") { if (pulling && (it as SheetEvent).name != null) Gestures.drop() }
        UI.on("hidden") { if (it == false) band(false) }
        UI.on("commit") { soon() }
        Shell.scope.launch { snapshotFlow { Kadry.on }.collect { if (!it) soon() } }
    }

    // ---- The film: what is in hand and beside it

    fun placeOf(shot: Shot): String = Roll.where(shot)?.let { "${it[0]}/${it[1]}" }.orEmpty()

    /** How far the film goes from [a] to [b], which stands to its right ([dir] 1) or left. */
    fun reach(a: RectF, b: RectF, dir: Int, gap: Float) = if (dir > 0) a.right + gap - b.left else b.right + gap - a.left

    /** Does a pull that is let go at [way] with [speed] land? All in dp; the speed has the sign of the way. [out]: it may be a throw, see [out]. */
    fun lands(way: Float, speed: Float, width: Float, out: Boolean = true): Boolean {
        val on = if (way < 0) -speed else speed
        return way != 0f && (out && on > THROW || abs(way) > width / 3 && on > -THROW)
    }

    /**
     * A throw goes further out than the fingers have been on the other side: those that only come back quickly from a look at
     * a neighbour throw nothing. [at]: where they are, counted from where they came down; [least], [most]: how far they were
     * to either side; [way]: of the film, which began 12 dp later.
     */
    fun out(way: Float, at: Float, least: Float, most: Float) = if (way < 0) -at > most else at > -least

    private fun rect(p: Pic) = Stage.standing(p.w, p.h)
    private fun reach(p: Pic, dir: Int) = reach(rect(here!!), rect(p), dir, GAP * Page.layout.density)

    private fun scenes() = FilmLab.scenes.orEmpty().map { it.id }

    private fun beside(p: Pic, dir: Int): Pic? {
        if (p.shot == null) {
            val id = scenes().let { it.getOrNull(it.indexOf(p.key) + dir) }
            return listOf(prev, next, last).firstOrNull { it != null && it.shot == null && it.key == id } ?: demos[id]
        }
        val s = Roll.beside(-dir) ?: return null
        // what is at hand already, unless it was seen through another recipe
        val old = listOf(prev, next, last).firstOrNull { it != null && it.key == s.key && (it.look == null) == (s.key in Roll.marks) && (it.look == null || it.look == Loaded.stamp) }
        return (old ?: Pic(s.key, s, s.w.toFloat(), s.h.toFloat())).also(::load)
    }

    /** Its small picture: at once if it is there, the one through the loaded recipe before the plain one. */
    private fun load(p: Pic) {
        val s = p.shot ?: return
        if (p.sharp || p.load?.isActive == true) return
        val own = s.key in Roll.marks
        val look = if (own) null else Looks.ready(s)
        (look ?: Roll.ready(s))?.let { p.picture = it.asImageBitmap() }
        if (look != null || own && p.picture != null) return
        p.load = Shell.scope.launch {
            if (p.picture == null) launch { Roll.picture(s)?.let { if (p.picture == null) p.picture = it.asImageBitmap() } }
            if (!own) Looks.of(s)?.let { p.picture = it.asImageBitmap() }
        }
    }

    // ---- The fingers

    /** Two fingers came down on the whole photo with nothing open over it. */
    fun touch() {
        if (fading != null) drop()
        held = true
        walled = false
        spare = 1f
        give = 1f
        shrunk = false
        val now = if (up) here!! else {
            val shot = Roll.current
            Pic(shot?.key ?: State.frameId, shot, Stage.srcW, Stage.srcH).also {
                here = it
                next = null
                prev = null
                rest = 0f
                way = 0f
                scale = 1f
                alpha = 1f
                ready = true
                landed = false
                copy(it)
            }
        }
        val a = beside(now, 1)
        val b = beside(now, -1)
        next = a
        prev = b
    }

    /** The photo as the screen shows it. */
    private fun copy(p: Pic) {
        copying?.cancel()
        copying = Shell.scope.launch {
            if (Stage.zoomed) awaitFrame()                         // it is just coming home
            val b = Stage.grab() ?: return@launch
            if (!p.onStage) return@launch                          // of the next one perhaps
            p.picture = b.asImageBitmap()
            p.sharp = true
            if (here === p && held && (pulling || scale < 1f)) up = true
        }
    }

    /** It is a pull. [gone]: the way of the fingers so far, px. */
    fun begin(gone: Float) {
        pulling = true
        before = gone
        at = gone
        least = min(0f, gone)
        most = max(0f, gone)
        scale = 1f
        if (here?.picture != null) up = true
        if (here?.shot != null) State.hintDone("pull")            // found without being told
        if (Page.hidden && here?.shot != null) band(true)
    }

    private var before = 0f
    private var at = 0f
    private var least = 0f
    private var most = 0f

    /** [dx]: from where the pull began. */
    fun move(dx: Float) {
        at = before + dx
        least = min(least, at)
        most = max(most, at)
        val dir = if (dx < 0) 1 else -1
        val p = if (dir > 0) next else prev
        way = if (p != null) dx.coerceIn(-reach(p, dir).coerceAtLeast(0f), reach(p, dir).coerceAtLeast(0f)) else dx * STIFF
        if (p == null && dx != 0f && !walled) { walled = true; Feel.play(Signal.WALL) }
        Snapshot.sendApplyNotifications()                          // drawn in the frame the finger moved in
    }

    /** The fingers are up. [speed]: of their middle, px/s. */
    fun end(speed: Float) {
        val d = Page.layout.density
        val dir = if (way < 0) 1 else -1
        val to = if (dir > 0) next else prev
        held = false
        pulling = false
        if (to == null || !lands(way / d, speed / d, Stage.width / d, out(way, at, least, most))) return back()
        liftedAt = SystemClock.uptimeMillis()
        landed = true
        // from here on the neighbour is the frame in hand, on its way to its place
        val from = here!!
        val left = off + dir * reach(to, dir)
        if (from.sharp) last = from
        here = to
        if (dir > 0) { prev = from; next = null } else { next = from; prev = null }
        way = 0f
        rest = left
        up = true
        ready = false
        if (to.shot != null) Roll.open(to.shot) else State.openFrame(to.key)
        glide(latch = true)
        await(to)
    }

    fun cancel() {
        held = false
        pulling = false
        back()
    }

    private fun back() {
        rest = off
        way = 0f
        glide()
    }

    /** The film comes to rest. */
    private fun glide(latch: Boolean = false) {
        // a landing that was not at rest yet has its own Latch still to come
        val owed = gliding != null && latching
        if (owed && latch) Feel.play(Signal.LATCH)
        latching = latch || owed
        gliding?.cancel()
        val from = rest
        val s0 = scale
        var cut = false
        var seen = System.nanoTime()
        var worst = 0L
        gliding = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (from == 0f && s0 == 1f) 0 else GLIDE
            setInterpolator { Ease.std.transform(it) }
            addUpdateListener {
                val k = it.animatedValue as Float
                val t = System.nanoTime()
                if (t - seen > worst) worst = t - seen
                seen = t
                rest = from * (1 - k)
                if (!closing) scale = s0 + (1 - s0) * k
                Snapshot.sendApplyNotifications()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationCancel(a: android.animation.Animator) { cut = true }
                override fun onAnimationEnd(a: android.animation.Animator) {
                    if (cut) return
                    gliding = null
                    if (latching) Feel.play(Signal.LATCH)
                    if (timing) Log.i("darkslide", "pull: at rest, the longest frame of the glide ${worst / 1_000_000} ms")
                    if (!held) band(false)
                    clear()
                }
            })
            start()
        }
    }

    // ---- Closing the fingers

    /** The size of the photo between closing fingers, 1 whole; below [SMALL] it is on its way to the sheet. */
    private var scale by mutableFloatStateOf(1f)
    private var closing = false
    private var low = false
    /** The point of the photo between the fingers, as shares, and where they are. */
    private var grip = Offset(.5f, .5f)
    private var mid by mutableStateOf(Offset.Zero)

    // Closing fingers have gone 12 dp before it is known what they do. On the way back the whole photo waits for as much,
    // so that it is whole again where they came down, and grows only beyond.
    private var give = 1f
    private var spare = 1f
    /** The photo was smaller than its place in this gesture. */
    var shrunk = false
        private set

    /** It is a pinch. [more]: how many times the fingers were further apart where they came down than they are now. */
    fun pinch(more: Float) { give = max(1f, more) }

    /** The size [all] times [ratio], where a whole photo stands still from 1 to [give]; [spare]: how much of that is behind it. Gives the size and the new [spare]. */
    fun sized(all: Float, spare: Float, ratio: Float, give: Float): Pair<Float, Float> {
        val p = (if (all > 1.0005f) all * give else if (all < .9995f) all else spare) * ratio
        return (if (p > give) p / give else min(p, 1f)) to p.coerceIn(1f, give)
    }

    /**
     * The fingers' distance changed [ratio] times, their middle is at [x], [y]: how much of that is left for the zoom. It
     * begins where the zoom ends: a photo that fills its place grows by the engine, one that is smaller is a picture.
     */
    fun close(ratio: Float, x: Float, y: Float): Float {
        if (!held) return ratio
        val zoom = Stage.zoomNow
        val (size, still) = sized(zoom * scale, spare, ratio, give)
        spare = still
        val all = size.coerceAtLeast(LEAST)
        if (all >= 1f) {
            scale = 1f
            closing = false
            if (ready) { up = false; return all / zoom }
            return 1f
        }
        val r = rect(here ?: return ratio)
        if (scale == 1f) grip = Offset(((x - r.left) / r.width()).coerceIn(0f, 1f), ((y - r.top) / r.height()).coerceIn(0f, 1f))
        closing = true
        shrunk = true
        mid = Offset(x, y)
        scale = all
        if (here?.picture != null) up = true else if (copying?.isActive != true) copy(here!!)
        Snapshot.sendApplyNotifications()
        if (if (low) all > LARGE else all < SMALL) { low = !low; Feel.play(Signal.NOTCH) }
        return 1 / zoom
    }

    /** Two fingers that were no pull are up. */
    fun closed(cancelled: Boolean = false) {
        if (!held) return
        held = false
        val open = low && !cancelled
        val from = scale
        closing = false
        low = false
        if (open) {
            val r = placed(rect(here!!), from)
            Kadry.open(from = Rect(r.left, r.top, r.right, r.bottom), picture = here?.picture?.asAndroidBitmap())
            State.hintDone("sheet")
            // it stays as it was let go until the sheet lies over it
            Shell.scope.launch { snapshotFlow { Kadry.flight }.first { it == null }; if (!held) drop() }
        } else glide()
    }

    /** The place of the photo at [scale]: about the point between the fingers, and with them as it leaves its place. */
    private fun placed(r: RectF, scale: Float): RectF {
        if (scale >= 1f) return r
        val w = r.width() * scale
        val h = r.height() * scale
        val k = min(1f, (1 - scale) / .15f)
        val x = r.left + grip.x * r.width()
        val y = r.top + grip.y * r.height()
        val left = x + (mid.x - x) * k - grip.x * w
        val top = y + (mid.y - y) * k - grip.y * h
        return RectF(left, top, left + w, top + h)
    }

    // ---- Until the engine shows the frame

    private fun await(p: Pic) {
        watch?.cancel()
        watch = Shell.scope.launch {
            var missed = 0
            while (!p.onStage) {
                missed = if ((p.shot == null || Io.aim == null) && !Stage.opens) missed + 1 else 0
                if (missed > 3) return@launch refused()
                awaitFrame()
            }
            Stage.rendered()
            awaitFrame()                                           // the surface shows it with the next one
            if (here !== p) return@launch
            ready = true
            if (Stage.trace || timing) Log.i("darkslide", "pull: the engine shows the frame ${SystemClock.uptimeMillis() - liftedAt} ms after the lift")
            // another pull is under way already: the small picture gives way to what the engine has
            if (held) Stage.grab()?.let { if (here === p) { p.picture = it.asImageBitmap(); p.sharp = true } } else clear()
        }
    }
    internal var timing = false

    /** The photo did not open: the frame before comes back; the edge line says why. */
    private fun refused() {
        val p = here ?: return
        val dir = if (next?.onStage == true) 1 else if (prev?.onStage == true) -1 else return drop()
        val to = if (dir > 0) next!! else prev!!
        val left = off + dir * reach(to, dir)
        landed = false
        here = to
        if (dir > 0) { prev = p; next = null } else { next = p; prev = null }
        rest = left
        ready = true
        glide()
    }

    /** The pictures go when the film rests, no finger holds it and the engine shows the same. */
    private fun clear() {
        if (!ready || held || gliding != null || fading != null) return
        if (!landed) return drop()
        fading = ValueAnimator.ofFloat(1f, 0f).apply {
            duration = FADE
            interpolator = null
            addUpdateListener { alpha = it.animatedValue as Float }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) {
                    if (fading !== a) return
                    val told = here?.shot != null
                    drop()
                    if (told) Edge.hint("sheet")                   // after the first pull that landed; once ever
                    soon()
                }
            })
            start()
        }
    }

    private val forget = Runnable { last = null }

    /** The pictures go now. */
    private fun drop() {
        val f = fading
        fading = null
        f?.cancel()
        gliding?.let { gliding = null; it.removeAllListeners(); it.cancel() }
        watch?.cancel()
        up = false
        ready = true
        rest = 0f
        way = 0f
        scale = 1f
        next = null
        prev = null
        here = here?.let { Pic(it.key, it.shot, it.w, it.h) }     // its place on the band is still read; the picture is not kept
        main.removeCallbacks(forget)
        main.postDelayed(forget, KEPT)
    }

    /** Another frame came to the stage. One nobody pulled takes the pictures away. */
    fun changed(f: FrameEvent) {
        val p = here ?: return
        if (!busy || (if (p.shot == null) f.id == p.key else f.id == "own" && Roll.hand?.key == p.key)) return
        if (held) { Gestures.drop(); held = false; pulling = false; closing = false; low = false }
        band(false)
        drop()
    }

    // ---- Ahead of time

    private val ahead = Runnable { ahead() }
    /** The frame stands, or its recipe changed: the pictures of the neighbours, so that a pull finds them. */
    fun soon() {
        main.removeCallbacks(ahead)
        main.postDelayed(ahead, 700)
    }

    private var asking: Job? = null
    private fun ahead() {
        if (Kadry.on) return                                       // leaving the sheet asks again
        if (Pointers.n > 0 || busy || !Stage.calm) return soon()
        asking?.cancel()
        val shot = Roll.current
        if (shot == null) { asking = Shell.scope.launch { demos() }; return }
        val near = listOfNotNull(Roll.beside(-1), Roll.beside(1))
        if (near.isEmpty()) return
        Edge.hint("pull")                                          // once ever, on the first own frame that has a neighbour
        asking = Shell.scope.launch {
            for (s in near) if (s.key in Roll.marks) { if (Roll.ready(s) == null) Roll.picture(s) } else if (Looks.ready(s) == null) Looks.of(s)
        }
    }

    private val demos = HashMap<String?, Pic>()

    /** The demo frames beside the one in hand, each through its own recipe. */
    private suspend fun demos() {
        val all = scenes()
        val i = all.indexOf(State.frameId)
        for (id in listOfNotNull(all.getOrNull(i + 1), all.getOrNull(i - 1))) {
            val b = try {
                val src = withContext(Dispatchers.IO) { sceneSource(id) }
                // one that was never opened begins with the recipe in hand and neutral light
                val f = State.frames[id] ?: UI.frameCopy(State.frame).also { f -> Ids.light.forEach { k -> f.light[k] = 0.0 } }
                Stage.small(src, UI.toEngine(f)).also { src.base.recycle(); src.emissive?.recycle() }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { Shell.fail("no picture of a demo frame", e); continue }
            demos[id] = Pic(id, null, b.width.toFloat(), b.height.toFloat()).also { it.picture = b.asImageBitmap() }
        }
    }

    // ---- The band of the full view

    private val quiet = Runnable { if (SmallTape.roll) Stage.band(false) }

    private fun band(on: Boolean) {
        main.removeCallbacks(quiet)
        if (on) { SmallTape.film(); Stage.band(true) } else if (SmallTape.roll) main.postDelayed(quiet, BAND_STAYS)
    }

    /** The way of the film to the frame it goes to, 0 .. 1. */
    private fun share(): Float {
        if (off == 0f) return 0f
        val dir = if (off < 0) 1 else -1
        val to = if (dir > 0) next else prev
        return abs(off) / if (to != null) reach(to, dir) else Stage.width
    }

    /** The place on the roll under the hairline, in frames; whole when the film rests, a little beyond at an end that gives. Null without a roll. */
    fun place(): Float? {
        val p = here?.takeIf { it.at >= 0 } ?: return null
        if (off == 0f) return p.at.toFloat()
        val to = if (off < 0) next else prev
        return p.at + ((if (to != null && to.at >= 0) to.at else if (off < 0) p.at + 1 else p.at - 1) - p.at) * share()
    }

    /** The top edges of the frame in hand and of the one that comes, px, and the share of the way between them. */
    fun tops(): Triple<Float, Float, Float> {
        val a = here?.let(::rect)?.top ?: 0f
        val to = if (off < 0) next else prev
        return Triple(a, to?.let(::rect)?.top ?: a, if (to == null) 0f else share())
    }

    /** «19/31» of the frame nearest to the hairline. */
    fun said(): String {
        val p = here ?: return ""
        val to = if (off < 0) next else prev
        return if (to != null && to.at >= 0 && share() > .5f) to.place else p.place
    }

    // ---- The drawing

    @Composable
    fun Layer() {
        Canvas(Modifier.fillMaxSize().graphicsLayer { alpha = this@Pull.alpha }) {
            if (!up) return@Canvas
            val p = here ?: return@Canvas
            drawRect(T.field)
            val r = rect(p)
            val x = Math.round(off).toFloat()
            next?.let { if (off < 0f) frame(it, shifted(rect(it), x + reach(it, 1)), seen(it)) }
            prev?.let { if (off > 0f) frame(it, shifted(rect(it), x - reach(it, -1)), seen(it)) }
            frame(p, placed(shifted(r, x), scale), 1f)
        }
    }

    private fun shifted(r: RectF, x: Float) = RectF(r.left + x, r.top, r.right + x, r.bottom)

    /** A neighbour of narrow frames would lie in sight from the beginning: it comes over the first way of the film, and goes over the last. */
    private fun seen(p: Pic): Float {
        val r = rect(p)
        val narrow = r.width() < Stage.width - GAP * Page.layout.density
        return if (narrow) min(1f, abs(off) / (2 * GAP * Page.layout.density)) else 1f
    }

    private fun DrawScope.frame(p: Pic, r: RectF, alpha: Float) {
        if (r.right < 0 || r.left > size.width) return
        val at = IntOffset(Math.round(r.left), Math.round(r.top))
        val s = IntSize(Math.round(r.width()), Math.round(r.height()))
        val b = p.picture
        if (b == null) drawRect(T.raise, Offset(at.x.toFloat(), at.y.toFloat()), Size(s.width.toFloat(), s.height.toFloat()), alpha)
        else drawImage(b, IntOffset.Zero, IntSize(b.width, b.height), at, s, alpha, filterQuality = if (s.width < b.width) FilterQuality.Medium else FilterQuality.Low)
        val w = 1.dp.toPx()
        drawRect(T.line, Offset(at.x - w / 2, at.y - w / 2), Size(s.width + w, s.height + w), alpha, Stroke(w))
    }

    fun report() = "pull up $up here ${here?.key} next ${next?.key} prev ${prev?.key} off $off size $scale held $held ready $ready"
}
