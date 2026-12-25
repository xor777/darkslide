package app.darkslide.roll

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs

/* What the sheet «Кадры» shows of the roll, without Android: its three views, their shoots, and the neighbours in them. */

/** The three words under the sheet; [word]: the end of its copy id. */
enum class Slice(val word: String) {
    /** The camera's folder, and what the person brought in by hand. */
    CAMERA("camera"),
    ALL("all"),
    /** The developed frames by their film. */
    DONE("done");

    companion object { fun of(word: String?) = entries.firstOrNull { it.word == word } }
}

/** Frames under one heading, oldest first: a shoot, or in «Проявленные» the frames of [film] (its id). [clock]: its day has another shoot. */
class Block(val shots: List<Shot>, val film: String? = null, val clock: Boolean = false) {
    /** When the shoot began, ms. */
    val from: Long get() = shots.first().at
}

/** One view of the roll. */
class Sight(val slice: Slice, val blocks: List<Block>) {
    /** In the sheet's order: oldest first. */
    val list: List<Shot> = blocks.flatMap { it.shots }
    private val places = HashMap<String, IntArray>(list.size * 2).also { m ->
        var i = 0
        for (b in blocks) b.shots.forEachIndexed { n, s -> m[s.key] = intArrayOf(i++, n + 1, b.shots.size) }
    }
    // for a frame that is not in the view: it stands where its date puts it
    private val dated by lazy(LazyThreadSafetyMode.NONE) { Order(list.sortedWith(NEWEST)) }

    operator fun contains(key: String) = key in places
    /** The place in its shoot, from 1, and the size of that shoot. */
    fun where(key: String): IntArray? = places[key]?.let { intArrayOf(it[1], it[2]) }

    /** [dir] 1: the frame before it on the sheet, an older one; -1: the one after it. Null at the ends. Those that are not [good] are passed over. */
    fun beside(shot: Shot, dir: Int, good: (Shot) -> Boolean = { true }): Shot? {
        val step = if (dir > 0) -1 else 1
        var i = (places[shot.key] ?: return dated.beside(shot, dir, good))[0] + step
        while (i in list.indices) { if (good(list[i])) return list[i]; i += step }
        return null
    }
}

/** A pause of six hours starts a new shoot. */
const val PAUSE = 6 * 3_600_000L

/** [old]: oldest first. */
fun shoots(old: List<Shot>, zone: ZoneId): List<Block> {
    val parts = ArrayList<List<Shot>>()
    var from = 0
    for (i in 1..old.size) if (i == old.size || old[i].at - old[i - 1].at >= PAUSE) { parts.add(old.subList(from, i)); from = i }
    val days = parts.map { day(it.first().at, zone) }
    return parts.mapIndexed { i, p -> Block(p, clock = days[i] == days.getOrNull(i - 1) || days[i] == days.getOrNull(i + 1)) }
}

/** [newest]: all frames, newest first; [films]: the film of each developed one. The camera's folder without a photo gives way to all of them. */
fun sight(want: Slice, newest: List<Shot>, films: Map<String, String?>, zone: ZoneId = ZoneId.systemDefault()): Sight {
    val old = newest.asReversed()
    if (want == Slice.DONE) {
        // like the shoots: the film with the newest frame stands lowest
        val groups = LinkedHashMap<String, ArrayList<Shot>>()
        for (s in old) if (s.key in films) groups.getOrPut(films[s.key].orEmpty()) { ArrayList() }.add(s)
        return Sight(want, groups.entries.sortedBy { it.value.last().at }.map { (film, list) -> Block(list, film) })
    }
    if (want == Slice.CAMERA && old.any { it.camera }) return Sight(want, shoots(old.filter { it.camera || !it.listed }, zone))
    return Sight(Slice.ALL, shoots(old, zone))
}

/** The folder the camera writes into: DCIM/Camera, or the numbered ones of the camera standard (100ANDRO, 101CANON). */
fun isCamera(folder: String?): Boolean = folder != null && CAMERA.containsMatchIn(folder)
private val CAMERA = Regex("^DCIM/(Camera|[1-9]\\d\\d[A-Z0-9_]{5})(/|$)", RegexOption.IGNORE_CASE)

// ---- Days

private val MONTHS = "января февраля марта апреля мая июня июля августа сентября октября ноября декабря".split(' ')
private val SHORT = "ЯНВ ФЕВ МАР АПР МАЙ ИЮН ИЮЛ АВГ СЕН ОКТ НОЯ ДЕК".split(' ')

fun day(at: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()

/** «Сегодня», «Вчера», «21 декабря», with the year when it is not this one, with the hour when its day has another shoot. */
fun heading(b: Block, today: LocalDate, zone: ZoneId, word: (String) -> String): String {
    val d = day(b.from, zone)
    val name = when (d) {
        today -> word("roll.today")
        today.minusDays(1) -> word("roll.yesterday")
        else -> "${d.dayOfMonth}\u00A0${MONTHS[d.monthValue - 1]}" + if (d.year == today.year) "" else "\u00A0${d.year}"
    }
    if (!b.clock) return name
    val t = Instant.ofEpochMilli(b.from).atZone(zone)
    return "$name, ${t.hour}:${"%02d".format(t.minute)}"
}

/** The date on the edge of a developed frame: «8 ДЕК», «8 ДЕК 25» of another year. */
fun edgeDate(at: Long, today: LocalDate, zone: ZoneId): String {
    val d = day(at, zone)
    return "${d.dayOfMonth} ${SHORT[d.monthValue - 1]}" + if (d.year == today.year) "" else " %02d".format(abs(d.year) % 100)
}
