package app.darkslide.views

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The licence texts are shown without their hard line breaks and ruled lines, and without losing a word. */
class LicenceTest {
    @Test fun nothingIsLost() {
        fun words(s: String) = s.split(Regex("\\s+")).filter { w -> w.isNotEmpty() && !(w.length > 9 && w.all { it == '-' }) }
        for (name in MoreView.FONTS + MoreView.LIBRARIES + MoreView.OWN) {
            val text = File("src/main/assets/licences/$name").readText()
            val paras = MoreView.paragraphs(text)
            assertEquals(words(text), words(paras.joinToString("\n")))
            if (name in MoreView.FONTS) assertTrue(paras.any { it.startsWith("DISCLAIMER\nTHE FONT SOFTWARE IS") && it.count { c -> c == '\n' } == 1 })
            else if (name == MoreView.LIBRARIES) assertEquals("Apache License Version 2.0, January 2004 http://www.apache.org/licenses/", paras.first())
            else assertEquals("GNU GENERAL PUBLIC LICENSE\nVersion 3, 29 June 2007", paras.first())
        }
    }
}
