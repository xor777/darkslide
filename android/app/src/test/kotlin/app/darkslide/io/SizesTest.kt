package app.darkslide.io

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SizesTest {
    @Test fun sizesFit() {
        assertEquals(Dim(4096, 3072), fit(8000, 6000, maxEdge = 4096))
        assertEquals(Dim(3000, 2000), fit(3000, 2000, maxEdge = 4096, maxPixels = SAFE_PIXELS))
        val s = fit(8160, 6120, maxPixels = SAFE_PIXELS)
        assertTrue(s.w.toLong() * s.h <= SAFE_PIXELS && s.w.toLong() * s.h > SAFE_PIXELS * 0.999)
        assertTrue(previewIsEnough(true, 3000) && previewIsEnough(false, 0))
        assertFalse(previewIsEnough(true, 0))
    }

    @Test fun filesAreNumbered() {
        assertEquals("darkslide_velvia50_slide_0001.jpg", fileName("velvia50", null, nextNumber(0, emptyList()), false))
        val names = listOf("darkslide_cs800t_v2383_0007.jpg", "darkslide_v3_250d_edge_0012 (1).png", "IMG_9999.jpg")
        assertEquals("darkslide_cs800t_v2383_0013.png", fileName("cs800t", "v2383", nextNumber(3, names), true))
        assertEquals(41, nextNumber(40, names))
    }

    @Test fun refusedFilesAreNamed() {
        assertEquals("TIFF", typeName("image/tiff", "a.tif"))
        assertEquals("DNG", typeName("image/x-adobe-dng", null))
        assertEquals("PSD", typeName(null, "scan.psd"))
        assertNull(typeName(null, "1000000123"))
        assertTrue(isTaken("image/heic") && !isTaken("image/x-adobe-dng") && !isTaken(null))
    }

    @Test fun datesAreRead() {
        assertEquals(1755184865000L, takenAt("2025:08:14 18:21:05", "+03:00"))
        assertNull(takenAt("0000:00:00 00:00:00", null))
        assertNull(takenAt("    :  :     :  :  ", null))
    }

    @Test fun aDateWithoutAZoneIsInThePhonesOwn() {
        val was = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"))
            assertEquals(takenAt("2025:08:14 18:21:05", "+09:00"), takenAt("2025:08:14 18:21:05", null))
            assertEquals(1755184865000L, takenAt("2025:08:14 18:21:05", "+03:00"))
            TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"))       // summer and winter time by the date itself
            assertEquals(takenAt("2025:08:14 18:21:05", "+02:00"), takenAt("2025:08:14 18:21:05", ""))
            assertEquals(takenAt("2025:01:14 18:21:05", "+01:00"), takenAt("2025:01:14 18:21:05", null))
        } finally { TimeZone.setDefault(was) }
    }

    @Test fun exposureKeepsItsFraction() {
        for (order in listOf(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) {
            val b = ByteBuffer.allocate(64).order(order)
            b.put(if (order == ByteOrder.BIG_ENDIAN) "MM".toByteArray() else "II".toByteArray()).putShort(42).putInt(8)
            b.putShort(1).putShort(0x8769.toShort()).putShort(4).putInt(1).putInt(26).putInt(0)
            b.putShort(1).putShort(0x829A.toShort()).putShort(5).putInt(1).putInt(44).putInt(0)
            b.putInt(44, 1).putInt(48, 10000)
            assertTrue(setExposure(b.array(), 1, 8000))
            assertEquals(1 to 8000, rational(b.array().copyOfRange(44, 52), 1 / 8000.0))
        }
    }

    @Test fun pngComesBackAsItWas() {
        val w = 70
        val h = 131
        fun at(x: Int, y: Int) = (0xFF shl 24) or ((x * 37 + y * y) and 0xFF shl 16) or ((x * y) and 0xFF shl 8) or ((x xor y * 5) and 0xFF)
        val out = java.io.ByteArrayOutputStream()
        writePng(out, w, h) { px, y, n -> for (i in 0 until n) for (x in 0 until w) px[i * w + x] = at(x, y + i) }
        val back = javax.imageio.ImageIO.read(out.toByteArray().inputStream())
        assertEquals(Dim(w, h), Dim(back.width, back.height))
        for (y in 0 until h) for (x in 0 until w) assertEquals(at(x, y), back.getRGB(x, y))
    }
}
