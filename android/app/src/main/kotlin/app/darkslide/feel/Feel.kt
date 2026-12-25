package app.darkslide.feel

import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibrationEffect.Composition
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.View
import app.darkslide.core.State
import app.darkslide.ruler.Click
import app.darkslide.shell.Debug
import app.darkslide.shell.Shell
import app.darkslide.shell.main
import java.lang.ref.WeakReference

/**
 * The one door of the touch feedback: whoever moves a part says here what the hand met, and nobody else asks the motor for
 * anything. A signal is played in the handler that moves the part or not at all; the system's switch for touch feedback and
 * its strength rule on every road. The audible click goes with the Notch and nothing else.
 */
object Feel {
    /**
     * A: primitives, B: predefined effects, both through the motor and with the permission VIBRATE; C: the constants of the
     * view, which need none. B is only for trying by hand.
     */
    private enum class Road { A, B, C }

    private var road = Road.C
    private val numbers = Numbers()
    private val gate = Gate(numbers)
    private var view = WeakReference<View>(null)
    private var motor: Vibrator? = null
    private val touch by lazy { VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH) }

    /** Road C, by the constants' names. */
    private val constants = linkedMapOf(
        Signal.TOOTH to "SEGMENT_FREQUENT_TICK", Signal.NOTCH to "VIRTUAL_KEY", Signal.WALL to "LONG_PRESS", Signal.LATCH to "GESTURE_END")
    /** Road B: a predefined effect by its number, or a single shot of ms and amplitude. */
    private class Plain(val effect: Int, val ms: Long = 0, val amplitude: Int = 0) {
        override fun toString() = if (ms > 0) "shot $ms ms at $amplitude" else "effect $effect"
    }
    private val plain = linkedMapOf(
        Signal.TOOTH to Plain(VibrationEffect.EFFECT_TICK), Signal.NOTCH to Plain(VibrationEffect.EFFECT_CLICK),
        Signal.WALL to Plain(VibrationEffect.EFFECT_HEAVY_CLICK), Signal.LATCH to Plain(VibrationEffect.EFFECT_TICK))
    private val off = HashSet<Signal>()
    private val log = ArrayDeque<String>()

    /** The view the constants are played through. It is not kept alive. */
    fun attach(v: View) { view = WeakReference(v) }

    fun init() {
        motor = Shell.app.getSystemService(VibratorManager::class.java)?.defaultVibrator?.takeIf { it.hasVibrator() }
        if (allowed() && motor?.areAllPrimitivesSupported(*NEEDED) == true) road = Road.A
        Debug.on("feel", ::command)
    }

    private fun allowed() = motor != null && Shell.app.checkSelfPermission(Manifest.permission.VIBRATE) == PackageManager.PERMISSION_GRANTED

    // ---- The time of the touch

    private var event = 0L

    /** The time of the touch being handled; outside of one, of a glide or a timer, the clock's. */
    val time get() = if (event != 0L) event else SystemClock.uptimeMillis()

    /** Everything a touch event causes at once happens in [handle]. */
    fun <R> during(eventTime: Long, handle: () -> R): R {
        event = eventTime
        try { return handle() } finally { event = 0 }
    }

    /** A drag along a scale, told of by [Track.move] with [time]. */
    fun track(lines: List<Double>, flat: Double, lo: Double, hi: Double, x: Double) = Track(lines, flat, lo, hi, x, numbers)
    /** See [Numbers.apart]. */
    val apart get() = numbers.apart

    // ---- Playing

    fun play(s: Signal, weight: Weight = Weight.PACE) {
        val now = SystemClock.uptimeMillis()
        val at = time
        val answer = if (s in off) Gate.Answer(0.0, "off") else gate.ask(s, at, now, weight)
        val said = if (answer.reason != null) "dropped: ${answer.reason}" else ask(s, answer.strength.toFloat())
        // touch first; where the hand is told nothing by the system's switch or by «feel off», the ear still is
        if (s == Signal.NOTCH && (answer.reason == null || s in off) && State.settings.click) Click.play()
        val line = "feel ${s.word} road $road | $said | age ${now - at} ms"
        Log.i(TAG, line)
        log.addLast("$now $line")
        if (log.size > 20) log.removeFirst()
    }

    /** Asks the motor on the road in force; what was asked of it, for the log. A motor or a permission that is not there is silence. */
    private fun ask(s: Signal, strength: Float): String {
        if (road != Road.C) {
            try {
                val (effect, name) = if (road == Road.A) primitives(s, strength) else predefined(plain.getValue(s))
                motor?.vibrate(effect, touch) ?: return "no motor"
                return name
            } catch (e: Exception) {
                Log.w(TAG, "feel road $road failed, on to C", e)
                road = Road.C
            }
        }
        val name = constants.getValue(s)
        val v = view.get() ?: return "$name, no view"
        return if (v.performHapticFeedback(constant(name) ?: return "$name unknown")) name else "$name, refused by the system"
    }

    private fun primitives(s: Signal, k: Float): Pair<VibrationEffect, String> {
        val c = VibrationEffect.startComposition()
        return when (s) {
            Signal.TOOTH -> c.addPrimitive(Composition.PRIMITIVE_TICK, k) to "TICK $k"
            Signal.NOTCH, Signal.WALL -> c.addPrimitive(Composition.PRIMITIVE_CLICK, k) to "CLICK $k"
            Signal.LATCH -> c.addPrimitive(Composition.PRIMITIVE_LOW_TICK, k).addPrimitive(Composition.PRIMITIVE_CLICK, k / 2) to "LOW_TICK $k, CLICK ${k / 2}"
        }.let { (composition, name) -> composition.compose() to name }
    }

    private fun predefined(p: Plain): Pair<VibrationEffect, String> =
        (if (p.ms > 0) VibrationEffect.createOneShot(p.ms, p.amplitude) else VibrationEffect.createPredefined(p.effect)) to p.toString()

    private fun constant(name: String): Int? =
        try { HapticFeedbackConstants::class.java.getField(name).getInt(null) } catch (_: ReflectiveOperationException) { null }

    // ---- Tuning by hand: debug builds only, at once, until the app restarts

    // feel                          the road, what the motor answers, every number, the last 20 signals
    // feel road a|b|c · feel play tooth|notch|wall|latch · feel try · feel <number's name> <number>
    // feel map <signal> <CONSTANT> (road C) · feel effect <signal> <id> · feel shot <signal> <ms> <amplitude 1..255> (road B)
    // feel off <signal> · feel on <signal>
    private fun command(a: List<String>) {
        val s = Signal.of(a.getOrNull(1))
        val done = when (a.firstOrNull()) {
            null -> { report(); return }
            "road" -> Road.entries.firstOrNull { it.name.equals(a.getOrNull(1), ignoreCase = true) }?.takeIf { it == Road.C || allowed() }?.let { road = it }
            "play" -> s?.let { play(it) }
            "try" -> listOf(Signal.TOOTH, Signal.NOTCH, Signal.WALL, Signal.LATCH).forEachIndexed { i, x -> main.postDelayed({ play(x) }, i * 700L) }
            "map" -> a.getOrNull(2)?.takeIf { s != null && constant(it) != null }?.let { constants[s!!] = it }
            "effect" -> a.getOrNull(2)?.toIntOrNull()?.let { Plain(it) }?.takeIf { s != null && playable(it) }?.let { plain[s!!] = it }
            "shot" -> a.getOrNull(2)?.toLongOrNull()?.let { Plain(-1, it, a.getOrNull(3)?.toIntOrNull() ?: 0) }
                ?.takeIf { s != null && it.ms in 1..1000 && playable(it) }?.let { plain[s!!] = it }
            "off" -> s?.let { off += it }
            "on" -> s?.let { off -= it }
            else -> if (numbers.put(a[0], a.getOrNull(1)?.toDoubleOrNull() ?: Double.NaN)) Unit else null
        }
        Log.i(TAG, "feel ${a.joinToString(" ")}: " + if (done == null) "not possible" else "ok, road $road, $numbers")
    }

    private fun playable(p: Plain) = try { predefined(p); true } catch (_: RuntimeException) { false }

    private fun report() {
        val m = motor
        Log.i(TAG, "feel road $road | VIBRATE ${if (allowed()) "held" else "not held"} | " + if (m == null) "no motor" else
            "primitives " + PRIMITIVES.entries.joinToString(" ") { (id, name) -> name + if (m.areAllPrimitivesSupported(id)) " ${m.getPrimitiveDurations(id)[0]} ms" else " no" } +
            " | effects " + EFFECTS.entries.joinToString(" ") { (id, name) -> name + " " + when (m.areEffectsSupported(id)[0]) {
                Vibrator.VIBRATION_EFFECT_SUPPORT_YES -> "yes"; Vibrator.VIBRATION_EFFECT_SUPPORT_NO -> "no"; else -> "unknown" } } +
            " | amplitude ${if (m.hasAmplitudeControl()) "yes" else "no"}")
        Log.i(TAG, "feel numbers $numbers")
        Log.i(TAG, "feel C ${words(constants)} | B ${words(plain)} | off ${off.joinToString(" ") { it.word }.ifEmpty { "none" }}")
        Log.i(TAG, "feel last ${log.size} at ${SystemClock.uptimeMillis()}")
        log.forEach { Log.i(TAG, "  $it") }
    }
    private fun words(m: Map<Signal, Any>) = m.entries.joinToString(", ") { "${it.key.word} ${it.value}" }

    private const val TAG = "darkslide"
    private val NEEDED = intArrayOf(Composition.PRIMITIVE_TICK, Composition.PRIMITIVE_CLICK, Composition.PRIMITIVE_LOW_TICK)
    private val PRIMITIVES = linkedMapOf(
        Composition.PRIMITIVE_CLICK to "CLICK", Composition.PRIMITIVE_TICK to "TICK", Composition.PRIMITIVE_LOW_TICK to "LOW_TICK",
        Composition.PRIMITIVE_THUD to "THUD", Composition.PRIMITIVE_SPIN to "SPIN", Composition.PRIMITIVE_QUICK_RISE to "QUICK_RISE",
        Composition.PRIMITIVE_SLOW_RISE to "SLOW_RISE", Composition.PRIMITIVE_QUICK_FALL to "QUICK_FALL")
    private val EFFECTS = linkedMapOf(0 to "CLICK", 1 to "DOUBLE_CLICK", 2 to "TICK", 3 to "THUD", 4 to "POP", 5 to "HEAVY_CLICK")
}
