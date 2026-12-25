package app.darkslide.shell

import android.app.Activity
import android.content.res.Configuration
import android.view.WindowInsets
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.darkslide.core.State
import app.darkslide.core.UI
import kotlin.math.ceil
import kotlin.math.round

/** Four distances in dp. */
data class Edges(val top: Float = 0f, val right: Float = 0f, val bottom: Float = 0f, val left: Float = 0f)

/**
 * The page as it is laid out now, dp (UI.layout of the mockup). [W] × [H] is the mockup's #app: the window without the
 * system bars and the cutout; [inset] is what lies round it. Everything of the mockup keeps its place inside W × H.
 */
data class Layout(
    val W: Float = 411f, val H: Float = 860f,
    val inset: Edges = Edges(),
    val wide: Boolean = false, val short: Boolean = false,
    /** Text scale: 1, 1.15 or 1.3. */
    val ts: Float = 1f,
    /** The height of the keys line of the column; 0 without a hardware keyboard. */
    val keys: Float = 0f,
    /** Pixels per dp. */
    val density: Float = 1f,
    /** The strip along the bottom edge of the window where the system takes swipes; the rows may reach into it on a short screen. */
    val zone: Float = 0f,
    /** The strips along the left and right edges of the window where a sideways drag is the system's Back. */
    val back: Edges = Edges(),
) {
    /**
     * The phone's rows, photo first: 0 compact, 1 roomy. The rows take only the height that a 3:4 portrait photo at the
     * full width of the window leaves them.
     */
    private val t = if (wide) 0f else ((H - W * 4 / 3 - 214f) / 54f).coerceIn(0f, 1f)
    private fun row(compact: Float, roomy: Float) = Math.round(compact + t * (roomy - compact)).toFloat()

    val top = if (wide) (if (short) 44f else 52f) else row(40f, 52f)
    val plate = if (wide) (if (short) 32f else 36f) else row(30f, 36f)
    val edge = if (wide) (if (short) 24f else 28f) else row(22f, 28f)
    /** «окно»: the wide layout only, 0 on the phone. */
    val win = if (!wide) 0f else if (short) 44f else 48f
    val cells = if (wide) (if (short) 48f else 56f) else row(46f, 56f)
    val rail = if (wide) (if (short) 48f else 52f) else row(46f, 52f)
    /** On the phone the number, its word and ↺ are in it; it gives back what the rounding of the rows took from the photo. */
    val band = if (wide) (if (short) 64f else 80f) else {
        val b = row(60f, 80f)
        val over = top + edge + b + cells + rail - maxOf(214f, H - W * 4 / 3)
        if (over > 0f) maxOf(60f, b - ceil(over)) else b
    }
    /** The place «Плёнка» on the phone: the line «О плёнке», «Сила» at the top of band + cells; 0 when wide. */
    val filmLine = if (wide) 0f else row(22f, 24f)
    /** What the strip of films gets: band + cells less that line. */
    val strip = band + cells - filmLine
    /** No empty strip over the panel any more. */
    val gap get() = 0f
    /** Everything under the photo: edge + win + band + cells + rail. */
    val panel = edge + win + band + cells + rail
    val col get() = 392f
    val cap get() = 520f
    /** What is left of the column between the top row and the panel. */
    val mid get() = maxOf(0f, H - top - panel - keys)
    /**
     * Wide, but too low for a view between the top row and the panel (a phone held sideways): nothing rests there and
     * an open view takes the height of the whole column.
     */
    val low get() = wide && mid < 240f
    /** The most a view may take: round(0,6 · H) on the phone, #mid in the column. */
    val room get() = if (!wide) round(.6f * H) else if (low) H else mid

    /**
     * Where the photo may stand: distances from the edges of the window, which is what the engine's SurfaceView covers.
     * On the phone from the top row to the edge line at the full width; the whole window when hidden, held either way (the
     * system bars are away too). [sheet]: the height of an open sheet that wants the photo above it, else 0.
     */
    fun padding(hidden: Boolean, sheet: Float = 0f): Edges {
        if (hidden) return Edges()
        val p = if (wide) Edges(24f, col + 24f, 24f, 24f) else Edges(top, 0f, maxOf(sheet, panel), 0f)
        return Edges(p.top + inset.top, p.right + inset.right, p.bottom + inset.bottom, p.left + inset.left)
    }
}

/**
 * The bottom inset of the rows in dp. [bar]: what the navigation bar takes; [zone]: the strip where the system takes
 * swipes; [w], [h]: the window between the system bars. The rows keep out of that strip, so that a thumb on the lowest
 * row does not leave the app. Photo first: on the phone the strip takes only what the rows can give without narrowing
 * a 3:4 photo (their compact height is 214 dp).
 */
internal fun bottomInset(bar: Float, zone: Float, w: Float, h: Float): Float {
    val more = maxOf(0f, zone - bar)
    val wide = w > h && (w >= 720f || h < 480f)
    return bar + if (wide) more else minOf(more, maxOf(0f, h - w * 4 / 3 - 214f))
}

/**
 * The width in dp of the system's Back strip at one side. [told]: what the insets say. A phone that has the gestures but
 * reports nothing for them gets the usual 24.
 */
internal fun backStrip(told: Float, gestures: Boolean): Float = if (told > 0f || !gestures) told else 24f

/**
 * The page: its layout and whether the interface is hidden. Both are Compose state. Bus events: 'layout' with the
 * Layout, on every change but not at boot; the sheets listen before the modules, as in the mockup.
 */
object Page {
    var layout by mutableStateOf(Layout())
        private set
    /** The interface is away: true when the drawer has come to that rest, false as soon as it leaves it. Bus event 'hidden'. */
    var hidden by mutableStateOf(false)
        internal set
    /** «Проверка» is on. */
    var check by mutableStateOf(false)
        internal set

    /** Reads the window. Called at boot, on every configuration change and when the insets change. */
    internal fun measure(activity: Activity) {
        val m = activity.windowManager.currentWindowMetrics
        val res = activity.resources
        val d = res.displayMetrics.density
        val wi = m.windowInsets
        val i = wi.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val w = m.bounds.width() / d - (i.left + i.right) / d
        val sides = wi.getInsetsIgnoringVisibility(WindowInsets.Type.systemGestures())
        val id = res.getIdentifier("config_navBarInteractionMode", "integer", "android")
        val gestures = (id != 0 && res.getInteger(id) == 2) || sides.left > 0 || sides.right > 0
        val zone = swipeZone(wi, gestures, d)
        val back = Edges(right = backStrip(sides.right / d, gestures), left = backStrip(sides.left / d, gestures))
        val bottom = bottomInset(i.bottom / d, zone, w, m.bounds.height() / d - (i.top + i.bottom) / d)
        val inset = Edges(i.top / d, i.right / d, bottom, i.left / d)
        val h = m.bounds.height() / d - inset.top - inset.bottom
        // the mockup: W >= 720 and W > H; a small phone held sideways has no room for the rows either
        val wide = w > h && (w >= 720f || h < 480f)
        val c = res.configuration
        val keyboard = c.keyboard == Configuration.KEYBOARD_QWERTY && c.hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO
        val next = Layout(w, h, inset, wide, h < 700f, State.settings.textScale.toFloat(), 0f, d, zone, back)
        apply(if (wide && keyboard && !next.low) next.copy(keys = 20f) else next)
    }

    internal fun scale() = apply(layout.copy(ts = State.settings.textScale.toFloat()))

    /**
     * The height in dp of the strip along the bottom edge where the system takes swipes (a swipe up from it leaves the
     * app); 0 with navigation buttons. Phones that hide the gesture bar report nothing for it, hence the 24 dp.
     */
    private fun swipeZone(wi: WindowInsets, gestures: Boolean, d: Float): Float {
        val must = wi.getInsetsIgnoringVisibility(WindowInsets.Type.mandatorySystemGestures()).bottom / d
        return maxOf(must, if (gestures) 24f else 0f)
    }

    private fun apply(next: Layout) {
        if (next == layout) return
        layout = next
        if (Shell.ready) UI.emit("layout", next)
    }
}
