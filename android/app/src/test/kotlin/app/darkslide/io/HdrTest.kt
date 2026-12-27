package app.darkslide.io

import org.junit.Assert.assertArrayEquals
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HdrTest {
    @Test fun halfTheStopsIsTheSquareRootOfTheGain() {
        assertArrayEquals(floatArrayOf(2f, 3f, 1f), stops(floatArrayOf(4f, 9f, 1f), .5f), 1e-6f)
        assertArrayEquals(floatArrayOf(4f, 9f, 1f), stops(floatArrayOf(4f, 9f, 1f), 1f), 1e-6f)
        assertArrayEquals("a layer that darkens keeps its side of one", floatArrayOf(.5f, 1f, 2f), stops(floatArrayOf(.25f, 1f, 4f), .5f), 1e-6f)
    }

    @Test fun threeChannelsBecomeOneByTheirShareInTheBrightness() {
        assertArrayEquals("equal channels stay", floatArrayOf(4f, 4f, 4f), asOne(floatArrayOf(4f, 4f, 4f), true), 1e-5f)
        val one = asOne(floatArrayOf(8f, 2f, 1f), true)
        assertEquals("gains average as stops: 3 × .2126 + 1 × .7152 stops", Math.pow(2.0, 3 * .2126 + .7152).toFloat(), one[0], 1e-4f)
        assertEquals(one[0], one[1], 0f)
        assertEquals(one[0], one[2], 0f)
        assertEquals("other numbers average as they are", .2126f * 1f + .7152f * 2f + .0722f * 3f, asOne(floatArrayOf(1f, 2f, 3f), false)[0], 1e-6f)
    }

    /** A list of two pictures as the platform writes it: [first] bytes of the first, the second of [size] bytes [far] from the list. */
    private fun list(order: ByteOrder, first: Int, size: Int, far: Int): ByteArray {
        val b = ByteBuffer.allocate(8 + 2 + 3 * 12 + 4 + 32).order(order)
        b.put(if (order == ByteOrder.LITTLE_ENDIAN) byteArrayOf(0x49, 0x49, 0x2A, 0) else byteArrayOf(0x4D, 0x4D, 0, 0x2A)).putInt(8)
        b.putShort(3)
        b.putShort(0xB000.toShort()).putShort(7).putInt(4).put("0100".toByteArray())
        b.putShort(0xB001.toShort()).putShort(4).putInt(1).putInt(2)
        b.putShort(0xB002.toShort()).putShort(7).putInt(32).putInt(8 + 2 + 3 * 12 + 4)
        b.putInt(0)
        b.putInt(0x20030000).putInt(first).putInt(0).putShort(0).putShort(0)
        b.putInt(0).putInt(size).putInt(far).putShort(0).putShort(0)
        return b.array()
    }

    @Test fun theFirstPictureEndsWhereTheSecondBegins() {
        for (order in listOf(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) {
            // the list stood 200 bytes into the file; a block of 300 bytes was put before it since
            val l = list(order, first = 5000, size = 900, far = 4800)
            val fix = firstSize(l, at = 500, length = 6200)
            assertEquals("where the size of the first is written", 8 + 2 + 3 * 12 + 4 + 4, fix?.first)
            assertEquals("the second begins at 500 + 4800", 5300, fix?.second)
            assertNull("a list that says the truth is left alone", firstSize(list(order, 5300, 900, 4800), 500, 6200))
            assertNull("the second picture would end after the file", firstSize(l, 500, 6100))
            assertNull("the second picture would begin inside the list", firstSize(list(order, 5000, 900, 10), 500, 6200))
        }
        assertNull(firstSize(ByteArray(4), 0, 100))
        val three = list(ByteOrder.BIG_ENDIAN, 5000, 900, 4800).also { ByteBuffer.wrap(it).putInt(8 + 2 + 2 * 12 + 4, 48) }
        assertNull("a list of three pictures is not ours", firstSize(three, 500, 6200))
    }

    @Test fun theLevelsStartAtNone() = assertEquals(listOf(0, 50, 100), Hdr.LEVELS)
}
