package app.darkslide.feel

import app.darkslide.core.Gear
import app.darkslide.core.Scale
import kotlin.math.abs

/*
 * The deciding part of the touch feedback, without a word of Android: where the click-stops of a scale are (Stops), what
 * a finger met between two of its samples (Track), and what of that is played (Gate). Feel.kt plays it. Distances are dp
 * of the finger's travel, times ms.
 */

/** What the hand is told, in the order of rank. */
enum class Signal {
    /** A click-stop passed. */
    TOOTH,
    /** A heavy part came to rest. */
    LATCH,
    /** The part is home, at its default. */
    NOTCH,
    /** The end; no further. */
    WALL;

    val word = name.lowercase()

    companion object { fun of(word: String?) = entries.firstOrNull { it.word == word } }
}

/** How strong a Tooth is where the motor can be asked for it: by its pace, or always the one or the other. */
enum class Weight { PACE, LIGHT, FULL }

/** Every number that is tuned by hand. The debug entry changes them by name until the app restarts. */
class Numbers {
    /** Strengths on road A, 0..1. The Latch is two: this one for its body, half of it for its catch. */
    var tooth = .5
    var slow = .7
    var notch = .7
    var wall = 1.0
    var latch = 1.0
    /** Lines closer than this are no click-stops. */
    var apart = 20.0
    /** Teeth that would come faster than this stop altogether, until they are half as much again apart. */
    var lift = 60.0
    /** So far away from it a stop answers again; the default 4/3 of it beyond its rim, an end twice of it. */
    var rearm = 3.0
    /** For so long after a signal none of a lower or the same rank is played. */
    var quiet = 60.0

    private val all = linkedMapOf(
        "tooth" to ::tooth, "slow" to ::slow, "notch" to ::notch, "wall" to ::wall, "latch" to ::latch,
        "apart" to ::apart, "lift" to ::lift, "rearm" to ::rearm, "quiet" to ::quiet,
    )

    /** False: no such name, or no such number for it. */
    fun put(name: String, v: Double): Boolean {
        val number = all[name] ?: return false
        if (!(v >= 0) || v > if (name in STRENGTHS) 1.0 else 1000.0) return false
        number.set(v)
        return true
    }

    override fun toString() = all.entries.joinToString(" ") { "${it.key} ${it.value.get()}" }

    private companion object { val STRENGTHS = setOf("tooth", "slow", "notch", "wall", "latch") }
}

/**
 * The click-stops of a scale: the finest kind of graduation whose lines stand at least [Numbers.apart] apart everywhere on
 * it, so that the hand can count them. A named scale in the coarse gear has its stops where the taken name changes.
 */
object Stops {
    /** Positions on the scale's 640 px range, rising. In the fine gear a px of it is ten of the finger. */
    fun of(s: Scale, gear: String, apart: Double): List<Double> {
        val names = s.stops
        if (gear != Gear.FINE && names != null) return names.zipWithNext { a, b -> (a.p + b.p) / 2 }
        val k = if (gear == Gear.FINE) 10 else 1
        val lines = s.ticks(gear)
        val kinds = listOf(lines, lines.filter { it.kind != "minor" }, lines.filter { it.label != null })
        return kinds.map { kind -> kind.map { it.p } }.firstOrNull { it.size > 1 && it.zipWithNext { a, b -> (b - a) * k }.min() >= apart - 1e-6 }.orEmpty()
    }

    /** Does the way from [a] to [b] pass one of [lines], or come to stand on it? The one it leaves does not count. */
    fun passed(lines: List<Double>, a: Double, b: Double) = lines.any { between(it, a, b) }

    internal fun between(line: Double, a: Double, b: Double) =
        if (b > a) line > a + EPS && line <= b + EPS else line < a - EPS && line >= b - EPS

    internal const val EPS = 1e-6
}

/**
 * One drag along a scale. The finger's place [x] is counted from the default: the flat spot reaches [flat] to both sides
 * of 0 (negative: there is none), the scale ends at [lo] and [hi], and [lines] are its click-stops. What stands between
 * two samples is met, so nothing is missed at speed; what was met answers again only after some way back.
 */
class Track(lines: List<Double>, private val flat: Double, private val lo: Double, private val hi: Double, private var x: Double, private val n: Numbers) {
    // no Tooth right before the Notch; at an end the Wall speaks
    private val lines = lines.filter { abs(it) >= flat + CLEAR && it > lo + Stops.EPS && it < hi - Stops.EPS }
    /** The stop the finger is at, or has not yet left. */
    private var rest: Double? = this.lines.firstOrNull { abs(it - x) < n.rearm }
    /** The Notch, and the Wall of the lower and the upper end, would answer. */
    private var home = abs(x) > flat
    private val open = booleanArrayOf(x > lo, x < hi)
    /** At an end that has not been told of: a finger that pulls on outward, by [PULL], meets it. −1, 1; 0: there is none. */
    private var owed = if (x <= lo) -1 else if (x >= hi) 1 else 0
    private var pull = 0.0
    private var homeAt = Long.MIN_VALUE / 2

    /** The default is itself the end on this side. */
    private fun homeEnd(side: Int) = if (side < 0) lo >= -flat else hi <= flat

    /** The finger's place is now [to]; it travelled [by], more than that where an end held it. [t]: the time of the touch. */
    fun move(to: Double, by: Double, t: Long): Signal? {
        val from = x
        x = to
        val wall = ends(from, to)
        val notch = flat(from, to)
        val tooth = stops(from, to)
        if (notch) {
            homeAt = t
            pull = 0.0
            owed = if (homeEnd(1)) 1 else if (homeEnd(-1)) -1 else 0
        }
        if (wall) { owed = 0; return Signal.WALL }
        if (notch) return Signal.NOTCH
        if (pulled(to, by) && t - homeAt >= n.quiet) { owed = 0; return Signal.WALL }
        return if (tooth) Signal.TOOTH else null
    }

    private fun ends(from: Double, to: Double): Boolean {
        var met = false
        for (side in intArrayOf(-1, 1)) {
            if (homeEnd(side)) continue
            val i = (side + 1) / 2
            val end = if (side < 0) lo else hi
            if (abs(to - end) < Stops.EPS) {
                if (open[i] && abs(from - end) >= Stops.EPS) met = true
                open[i] = false
            } else if (abs(to - end) >= 2 * n.rearm) {
                open[i] = true
                if (owed == side) owed = 0
            }
        }
        return met
    }

    private fun flat(from: Double, to: Double): Boolean {
        if (flat < 0) return false
        val inside = abs(to) <= flat
        val met = home && abs(from) > flat && (inside || (from < 0) != (to < 0))
        if (inside || met) home = false
        if (abs(to) >= flat + n.rearm * 4 / 3) home = true
        if (!inside && owed != 0 && homeEnd(owed)) owed = 0
        return met
    }

    private fun stops(from: Double, to: Double): Boolean {
        val met = lines.filter { it != rest && Stops.between(it, from, to) }.minByOrNull { abs(it - to) }
        if (met != null) rest = met
        rest?.let { if (abs(it - to) >= n.rearm) rest = null }
        return met != null
    }

    private fun pulled(to: Double, by: Double): Boolean {
        if (owed == 0) return false
        pull = maxOf(0.0, pull + by * owed)
        return pull >= PULL && (homeEnd(owed) || abs(to - if (owed < 0) lo else hi) < Stops.EPS)
    }

    private companion object {
        const val CLEAR = 6.0
        /** The half width of the flat spot in the coarse gear: a default that is an end has its Wall that far behind its rim. */
        const val PULL = 10.0
    }
}

/** What of the signals is played: rank, quiet time, lateness, and the teeth that lift at speed. */
class Gate(private val n: Numbers) {
    /** [reason]: why it is dropped; null: play it, with [strength] where the motor can be asked for that. */
    class Answer(val strength: Double, val reason: String?)

    private var crossed = LONG_AGO
    private var lifted = false
    private var last: Signal? = null
    private var lastAt = LONG_AGO

    /** [at]: the time of the touch that caused it (now, when none did), [now]: the clock's. */
    fun ask(s: Signal, at: Long, now: Long, weight: Weight = Weight.PACE): Answer {
        val gap = at - crossed
        if (s == Signal.TOOTH) {
            crossed = at
            lifted = gap < if (lifted) n.lift * 1.5 else n.lift
        }
        val since = now - lastAt
        val before = last
        val reason = when {
            now - at > if (s == Signal.TOOTH) LATE_TOOTH else LATE -> "late"
            s == Signal.TOOTH && lifted -> "lifted, $gap ms after the last stop"
            // teeth among themselves are the lift's business
            before != null && since < n.quiet && (before > s || before == s && s != Signal.TOOTH) -> "quiet, $since ms after ${before.word}"
            else -> null
        }
        if (reason == null) { last = s; lastAt = now }
        return Answer(when (s) {
            Signal.TOOTH -> if (weight == Weight.FULL || weight == Weight.PACE && gap > SLOW) n.slow else n.tooth
            Signal.LATCH -> n.latch
            Signal.NOTCH -> n.notch
            Signal.WALL -> n.wall
        }, reason)
    }

    private companion object {
        const val LONG_AGO = -1_000_000L
        const val SLOW = 250
        const val LATE_TOOTH = 50
        const val LATE = 100
    }
}
