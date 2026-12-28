package app.darkslide.films

import org.junit.Assert.assertEquals
import org.junit.Test

class PlacesTest {
    // two own recipes, three films of one kind, one of another: 64 + 6, 20 where the kind changes; the view 272 wide
    private val p = Places(listOf("own", "own", "neg", "neg", "neg", "bw"), 64, 6, 20)

    @Test fun aWiderGapWhereTheKindChanges() {
        assertEquals(listOf(0, 70, 154, 224, 294, 378), (0..5).map(p::left))
        assertEquals(442, p.length)
    }

    @Test fun scrollsJustEnough() {
        assertEquals(0, p.show(0, 0, 272))
        assertEquals("whole already", 40, p.show(2, 40, 272))
        assertEquals("its right edge comes in", 294 + 64 - 272, p.show(4, 0, 272))
        assertEquals("a gap beyond the view", 92, p.show(4, 92, 260))
        assertEquals("its left edge comes in", 70, p.show(1, 150, 272))
        assertEquals("the last one", 442 - 272, p.show(5, 0, 272))
        assertEquals("not on the strip", 30, p.show(-1, 30, 272))
    }

    @Test fun positionsReadBack() {
        for (scroll in listOf(0, 69, 70, 153, 154, 176)) p.at(scroll).let { (i, dx) -> assertEquals(scroll, p.left(i) + dx) }
    }

    /** 320 dp: the frames are 66 dp, the strip begins 24 dp from the edge and is seen as far as the other one. */
    @Test fun aNarrowWindowCutsNoFrameAtRest() {
        for (own in 0..3) {
            val kinds = listOf("last", "last") + List(own + 1) { "own" } + listOf("neg", "neg")
            val p = Places(kinds, 66, Lenta.GAP.toInt(), Lenta.WIDE.toInt(), Lenta.FIRST.toInt())
            for (i in kinds.indices) (24 + p.left(i)).let { x -> assertEquals("$own: $i", x < 320, x + 66 <= 320) }
        }
    }
}
