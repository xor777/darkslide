package app.darkslide.io

import app.darkslide.core.EngineLook
import app.darkslide.roll.Roll

/* What a tap on «Сохранить» sees, and the saves in their order. No Android here. */

/**
 * All that a file is made of, as it stood at the tap: nothing of it changes with the frame in hand. [key]: of a photo of the roll,
 * whose address is [uri], or the id of a demo frame. [edge]: the long side of the file, 0 for the photo's own. [facts]: what the
 * photo says of itself, if that was [told] by then; else the print asks the photo.
 */
internal class Slip(
    val key: String, val uri: String?, val look: EngineLook, val edge: Int, val png: Boolean,
    val facts: PhotoFacts? = null, val told: Boolean = false, val print: Roll.Print? = null,
) {
    /** The same file would come of it. */
    fun same(o: Slip) = key == o.key && edge == o.edge && png == o.png && look.film?.id == o.look.film?.id && look.paper?.id == o.look.paper?.id &&
        look.strength == o.look.strength && look.params == o.look.params
}

/** What a tap on «Сохранить» does. */
internal enum class Tap { TAKE, STOP, NOTHING }

/** The saves in the order of their taps; one file is made at a time. Times in ms. */
internal class Saves {
    /** The one whose file is being made. */
    var now: Slip? = null
        private set
    private val waiting = ArrayDeque<Slip>()
    val idle get() = now == null && waiting.isEmpty()
    val left get() = waiting.size

    private class At(val key: String, val t: Long)
    private var tapped: At? = null
    private var done: At? = null

    /** A tap at [t] with the frame [key] in hand: its own running save is stopped, anything else is taken. The rules about a second tap look at the same frame alone. */
    fun tap(key: String, t: Long): Tap {
        if (tapped.let { it != null && it.key == key && t - it.t < TWICE_MS }) return Tap.NOTHING
        if (now?.key != key && done.let { it != null && it.key == key && t - it.t < QUIET_MS }) return Tap.NOTHING
        tapped = At(key, t)
        return if (now?.key == key) Tap.STOP else Tap.TAKE
    }

    /** False: the same file is waited for already. */
    fun take(s: Slip): Boolean = waiting.none(s::same) && waiting.add(s)

    fun next(): Slip? { now = waiting.removeFirstOrNull(); return now }

    /** The file of the running one is there ([made]), was stopped or will not come. */
    fun over(t: Long, made: Boolean) {
        if (made) done = now?.let { At(it.key, t) }
        now = null
    }

    companion object {
        /** The second tap of a double tap neither stops what the first one began nor begins what it stopped. */
        const val TWICE_MS = 500L
        /** A frame that was just saved is not saved again by a tap that came too late to stop it. */
        const val QUIET_MS = 1500L
    }
}
