package app.darkslide.roll

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RollTest {
    private fun shot(name: String, at: Long, bytes: Long = 100, id: Long? = at, listed: Boolean = true) =
        Shot(shotKey(name, bytes), "content://x/$name", name, bytes, "image/jpeg", 40, 30, at, id, listed)

    // ---- The key

    @Test fun theKeyIsNameAndSizeAndMakesAFileNameOfAnything() {
        assertEquals(shotKey("a.jpg", 5), shot("a.jpg", 1, 5).key)
        assertNotEquals(shotKey("a.jpg", 5), shotKey("a.jpg", 6))
        assertNotEquals(fileOf(shotKey("a.jpg", 5)), fileOf(shotKey("A.jpg", 5)))
        for (name in listOf("../../x", "фото/1|2.jpg", "", "a\nb")) assertTrue(name, Regex("[0-9a-f]{40}").matches(fileOf(shotKey(name, 1))))
    }

    @Test fun aFrameSurvivesItsJson() {
        val s = shot("фото \"1\".jpg", 1798222480000, 3119136)
        assertEquals(s, Shot.of(app.darkslide.core.Json.parse(app.darkslide.core.Json.stringify(s.toJson()))))
        assertEquals(null, Shot.of(app.darkslide.core.Json.parse(app.darkslide.core.Json.stringify(s.copy(id = null).toJson())))!!.id)
        for (bad in listOf(null, 1.0, "x", emptyMap<String, Any>(), mapOf("name" to "a"), mapOf("name" to "a", "bytes" to 1.0))) assertNull(Shot.of(bad))
    }

    // ---- Order and neighbours

    @Test fun newestFirstAndNoPhotoTwice() {
        val gallery = listOf(shot("old", 1), shot("new", 9), shot("mid", 5), shot("mid", 5, id = 77))          // a copy in another folder
        val picked = listOf(shot("1000000009.jpg", 9, id = 9, listed = false), shot("mid", 5, id = null, listed = false), shot("cloud", 7, id = null, listed = false))
        assertEquals(listOf("new", "cloud", "mid", "old"), join(gallery, picked).map { it.name })
        assertEquals("new", twin(picked[0], gallery)!!.name)
        assertNull("another photo under a number given again", twin(picked[0].copy(bytes = 3), gallery))
    }

    @Test fun ofTwoCopiesTheCamerasStands() {
        val there = shot("a", 5, id = 1)
        val here = shot("a", 5, id = 2).copy(camera = true)
        assertEquals(listOf(here), join(listOf(there, here), emptyList()))
        assertEquals(listOf(here), join(listOf(here, there), emptyList()))
    }

    @Test fun neighboursAndTheEnds() {
        val order = Order(join(listOf(shot("a", 30), shot("b", 20), shot("c", 10)), emptyList()))
        val (a, b, c) = order.list
        assertEquals(b, order.beside(a, 1))
        assertEquals(a, order.beside(b, -1))
        assertNull(order.beside(a, -1))
        assertNull(order.beside(c, 1))
        assertEquals(a, order.beside(null, 1))
        assertNull(order.beside(null, -1))
        assertEquals("one that does not open is passed over", c, order.beside(a, 1) { it.name != "b" })
        assertNull(order.beside(b, 1) { it.name != "c" })
        assertNull(Order().beside(a, 1))
    }

    @Test fun aDeletedFrameStandsWhereItsDatePutsIt() {
        val order = Order(join(listOf(shot("a", 30), shot("c", 10)), emptyList()))
        assertEquals("c", order.beside(shot("b", 20), 1)!!.name)
        assertEquals("a", order.beside(shot("b", 20), -1)!!.name)
        assertNull(order.beside(shot("first", 40), -1))
        assertNull(order.beside(shot("last", 1), 1))
        assertEquals(-1, order.at(shot("b", 20).key))
    }

    @Test fun aRenamedPhotoIsKnownByItsNumberAndSize() {
        val now = shot("HOLIDAY.png", 5, 700, id = 52)
        val order = Order(join(listOf(now, shot("b", 3, 700, id = 53)), listOf(shot("cloud", 2, 9, id = null, listed = false))))
        assertEquals(now, order.again(shotKey("IMG|1.png", 700), 52))
        assertNull("another size is another photo", order.again(shotKey("IMG.png", 70), 52))
        assertNull("a number that is not there", order.again(shotKey("IMG.png", 700), 54))
        assertNull("no number known", order.again(shotKey("IMG.png", 700), null))
        assertNull("it is still listed under its name", order.again(shotKey("b", 700), 52))
    }

    @Test fun onlyAFaultOfTheFileBarsAPhotoAtOnce() {
        val m = Misses()
        m.failed("damaged", lasting = true)
        m.failed("memory", lasting = false)
        assertTrue("damaged" in m)
        assertFalse("memory" in m)
        m.opened("memory")
        m.failed("memory", lasting = false)
        assertFalse("it opened in between", "memory" in m)
        m.failed("memory", lasting = false)
        assertTrue("memory" in m)
        m.opened("memory")
        assertFalse("memory" in m)
    }

    // ---- The store

    private val dir = File.createTempFile("roll", "").apply { delete(); mkdirs() }
    private val kept = Kept(File(dir, "s"), File(dir, "c"))
    private val state = mapOf("frame" to mapOf("film" to "gold200"), "i" to 1.0, "steps" to listOf(mapOf("a" to "б\nв")))
    private fun fileOfKey(key: String) = File(dir, "s/" + fileOf(key) + ".json")
    @After fun away() { dir.deleteRecursively() }

    @Test fun whatIsKeptComesBack() {
        assertNull(kept.read("k"))
        kept.write("k", Mark(saved = 2, id = 7, seen = "v"), state)
        assertEquals(state, kept.read("k"))
        val m = kept.all().getValue("k")
        assertEquals(Mark(2, 7, "v"), m)
        val stamp = kept.writeCopy("k") { it.write(1) }
        assertEquals(Mark(2, 7, "v", copy = true, stamp = stamp), kept.all().getValue("k"))
        assertTrue(kept.mark("k", Mark(saved = 3)))
        assertEquals(state, kept.read("k"))
        assertEquals(3, kept.all().getValue("k").saved)
        assertFalse(kept.mark("nobody", Mark()))
        kept.remove("k")
        assertNull(kept.read("k"))
        assertTrue(kept.all().isEmpty() && !kept.copy("k").exists())
    }

    @Test fun aPrintIsOneWhileTheDevelopmentStandsAsItWasSaved() {
        val m = Mark(saved = 1, film = "gold200", look = "a", print = "a")
        kept.write("k", m, state)
        assertEquals(m, kept.all().getValue("k"))
        assertTrue(m.printed)
        assertFalse("developed on", m.copy(look = "b").printed)
        assertFalse("never saved", Mark(look = null, print = null).printed)
        assertTrue("kept by an older version", Mark(saved = 1).printed)
        assertEquals(Mark(saved = 2, film = "gold200", look = "a", print = "a"), m.made("a"))
        assertFalse("a file of how it was developed before", m.made("b").printed)
    }

    @Test fun aFrameGoesOnUnderItsRealName() {
        kept.write("1000000009.jpg|5", Mark(saved = 1), state)
        kept.writeCopy("1000000009.jpg|5") { it.write(1) }
        assertTrue(kept.rename("1000000009.jpg|5", "IMG.jpg|5", Mark(saved = 1)))
        assertEquals(setOf("IMG.jpg|5"), kept.all().keys)
        assertEquals(state, kept.read("IMG.jpg|5"))
        assertTrue(kept.copy("IMG.jpg|5").exists())
        kept.write("x", Mark(), state)
        assertFalse("what is there already stays", kept.rename("x", "IMG.jpg|5", Mark()))
    }

    @Test fun whatCannotBeReadNowStays() {
        kept.write("k", Mark(saved = 2), state)
        val stamp = kept.writeCopy("k") { it.write(1) }
        val f = fileOfKey("k")
        assertTrue(f.setReadable(false) && !f.canRead())
        assertTrue(kept.all().isEmpty())
        f.setReadable(true)
        assertEquals(mapOf("k" to Mark(2, copy = true, stamp = stamp)), kept.all())
        assertEquals(state, kept.read("k"))

        val s = File(dir, "s")
        assertTrue(s.setReadable(false))
        assertTrue(kept.all().isEmpty())
        s.setReadable(true)
        assertTrue("the copies outlive a folder that does not answer", kept.copy("k").exists())
    }

    @Test fun aPictureCutFromTheScreenByAnOlderVersionIsNone() {
        kept.write("k", Mark(saved = 1), state)
        File(dir, "c").mkdirs()
        val old = File(dir, "c/" + fileOf("k") + ".jpg").apply { writeText("grain") }
        assertFalse("it is made anew when it is asked for", kept.all().getValue("k").copy)
        assertFalse(old.exists())
        val stamp = kept.writeCopy("k") { it.write(1) }
        assertEquals(Mark(1, copy = true, stamp = stamp), kept.all().getValue("k"))
        kept.noCopy("k")
        assertFalse("developed on: the picture is out of date", kept.all().getValue("k").copy)
        assertEquals(state, kept.read("k"))
    }

    @Test fun damagedFilesAreNoFrames() {
        kept.write("good", Mark(), state)
        kept.write("cut", Mark(), state)
        fileOfKey("cut").let { it.writeText(it.readText().dropLast(9)) }
        kept.write("headless", Mark(), state)
        fileOfKey("headless").let { it.writeText(it.readText().drop(4)) }
        kept.write("empty", Mark(), state)
        fileOfKey("empty").writeText("")
        kept.write("moved", Mark(), state)
        fileOfKey("moved").copyTo(fileOfKey("other"))
        kept.write("stateless", Mark(), 5.0)
        File(dir, "s/left.json.new").writeText("x")
        File(dir, "c").mkdirs()
        File(dir, "c/" + fileOf("nobody") + ".jpg").writeText("x")

        assertEquals(setOf("good", "cut", "moved", "stateless"), kept.all().keys)
        assertEquals(state, kept.read("good"))
        for (key in listOf("cut", "headless", "empty", "other", "stateless")) assertNull(key, kept.read(key))
        assertFalse(File(dir, "s/left.json.new").exists())
        assertEquals(0, File(dir, "c").list()!!.size)
    }
}
