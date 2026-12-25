package app.darkslide.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeDeckTest {
    private val hole = Regex("\\{\\w+\\}")

    @Test fun nothingTheAppSaysSpeaksOfAWebPage() {
        val web = Regex("страниц|брауз|вкладк|макет|ссылк|сайт|webgl|chrome\\b|компьютер", RegexOption.IGNORE_CASE)
        for (id in UI.copy.ids()) assertFalse("$id: ${UI.t(id)}", web.containsMatchIn(UI.t(id)))
        for (f in FilmLab.films) for ((k, v) in f.label) assertFalse("${f.id} $k: $v", web.containsMatchIn(v))
    }

    @Test fun replacementsFitTheirSlotsAndUseOnlyTheMockupsVariables() {
        for ((id, text) in NativeDeck.texts) {
            assertEquals(id, text, UI.t(id))
            assertTrue(id, UI.has(id) && id in UI.copy.ids())
            val was = DeckData.deck[id] ?: continue
            assertNotEquals(id, was.second, text)
            val names = hole.findAll(was.second).map { it.value }.toSet()
            assertTrue(id, hole.findAll(text).all { it.value in names })
            // the variables are sizes of four digits
            val length = hole.replace(text, "0000").length
            assertTrue("$id: $length of ${was.first}", was.first == 0 || length <= was.first || id == "app.name")
            assertFalse(id, Regex("(^|[ \\n])[ВКСОУИАвксоуиа] | —| %").containsMatchIn(text))
        }
        assertEquals("Шрифты и\u00A0лицензии", UI.t("more.licences"))
    }

    /** The own photo's frame and history after the end of the process: native only, not in the recorded sequences. */
    @Test fun anOwnPhotoIsRevivedAndItsStoredStateIsNotUsedTwice() {
        val s = StateModel(Bus())
        s.load()
        s.openFrame("own", FrameSource(null, 40, 30))
        s.set("exposure", 0.7)
        s.set("grain", 66)
        val hot = Json.stringify(s.dump())
        val own = Json.stringify(s.dumpOwn())

        val next = StateModel(Bus())
        assertTrue(next.load(Json.parse(hot)).lostOwn)
        assertEquals("night", next.frameId)
        assertTrue(next.reviveOwn(Json.parse(own), FrameSource(null, 40, 30)))
        assertEquals("own", next.frameId)
        assertEquals(0.7, next.num("exposure"), 0.0)
        assertEquals(3, next.history().steps.size)
        next.openFrame("night")
        next.openFrame("own", FrameSource(null, 41, 31))
        assertEquals("a new photo follows the frame in hand", 31.0, next.num("grain"), 0.0)

        // without the snapshot of the frame the stored state is what the photo gets: the recipe, with neutral light
        val last = StateModel(Bus())
        last.load(Json.parse(hot))
        last.openFrame("own", FrameSource(null, 40, 30))
        assertEquals(66.0, last.num("grain"), 0.0)
        assertEquals(0.0, last.num("exposure"), 0.0)
    }
}
