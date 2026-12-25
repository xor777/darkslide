package app.darkslide.roll

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SightTest {
    private val zone = ZoneId.of("Europe/Moscow")
    private val today = LocalDate.of(2026, 12, 25)
    private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
    private fun shot(name: String, time: String, camera: Boolean = true, listed: Boolean = true) =
        Shot("$name|1", "content://x/$name", name, 1, "image/jpeg", 4, 3, at(time), null, listed, camera)

    private val a = shot("a", "2025-12-21T10:00")
    private val b = shot("b", "2026-12-21T09:40")
    private val c = shot("c", "2026-12-21T20:00")
    private val d = shot("d", "2026-12-22T01:59")            // the same night
    private val e = shot("e", "2026-12-24T12:00", camera = false)
    private val f = shot("f", "2026-12-25T08:00")
    private val all = listOf(a, b, c, d, e, f).sortedWith(NEWEST)
    private fun Sight.names() = blocks.map { x -> x.shots.joinToString("") { it.name } }
    private val words = mapOf("roll.today" to "Сегодня", "roll.yesterday" to "Вчера")
    private fun Sight.heads() = blocks.map { heading(it, today, zone, words::getValue) }

    @Test fun aPauseOfSixHoursStartsAShoot() {
        val s = sight(Slice.ALL, all, emptyMap(), zone)
        assertEquals(listOf("a", "b", "cd", "e", "f"), s.names())
        assertEquals(listOf("21\u00A0декабря\u00A02025", "21\u00A0декабря, 9:40", "21\u00A0декабря, 20:00", "Вчера", "Сегодня"), s.heads())
        fun two(second: String) = shoots(listOf(b, shot("x", second)), zone).size
        assertEquals(1, two("2026-12-21T15:39"))
        assertEquals(2, two("2026-12-21T15:40"))
        assertTrue(shoots(emptyList(), zone).isEmpty())
    }

    @Test fun theCameraIsItsFolderAndWhatWasBroughtIn() {
        assertEquals("abcdf", sight(Slice.CAMERA, all, emptyMap(), zone).list.joinToString("") { it.name })
        val p = shot("p", "2026-12-25T08:01", camera = false, listed = false)
        assertEquals("abcdfp", sight(Slice.CAMERA, (all + p).sortedWith(NEWEST), emptyMap(), zone).list.joinToString("") { it.name })
        val without = sight(Slice.CAMERA, listOf(p, e), emptyMap(), zone)
        assertEquals("an empty camera folder opens all", Slice.ALL, without.slice)
        assertEquals("ep", without.list.joinToString("") { it.name })
        for (x in listOf("DCIM/Camera/", "dcim/camera/", "DCIM/100ANDRO/", "DCIM/Camera/Trip/")) assertTrue(x, isCamera(x))
        for (x in listOf(null, "DCIM/Screenshots/", "Pictures/Camera/", "DCIM/CameraX/", "Download/")) assertFalse("$x", isCamera(x))
    }

    @Test fun developedFramesStandByTheirFilm() {
        val s = sight(Slice.DONE, all, mapOf(a.key to "trix", f.key to "gold", c.key to "trix", b.key to "gold", "gone|1" to "gold"), zone)
        assertEquals(listOf("ac", "bf"), s.names())
        assertEquals(listOf("trix", "gold"), s.blocks.map { it.film })
        assertEquals("21 ДЕК 25", edgeDate(a.at, today, zone))
        assertEquals("25 ДЕК", edgeDate(f.at, today, zone))
        assertEquals("over the groups", b, s.beside(c, -1))
        assertArrayEquals(intArrayOf(1, 2), s.where(b.key))
    }

    @Test fun neighboursFollowTheView() {
        val s = sight(Slice.CAMERA, all, emptyMap(), zone)
        assertEquals("1 is older", d, s.beside(f, 1))
        assertEquals("the messenger's photo is not in this view", f, s.beside(d, -1))
        assertNull(s.beside(f, -1))
        assertNull(s.beside(a, 1))
        assertEquals("one that does not open is passed over", c, s.beside(f, 1) { it != d })
        assertEquals("a frame of another view stands where its date puts it", f, s.beside(e, -1))
        assertEquals(d, s.beside(e, 1))
        assertArrayEquals(intArrayOf(2, 2), s.where(d.key))
        assertNull(s.where(e.key))
    }
}
