package app.darkslide.film

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.expm1
import kotlin.math.floor
import kotlin.math.ln1p
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

// unit tests run with the module folder as the working directory
private val packBytes: ByteArray by lazy {
    sequenceOf(File("src/main/assets/film/spectral.bin"), File("film/src/main/assets/film/spectral.bin")).first { it.exists() }.readBytes()
}
private val pack: SpectralPack by lazy { SpectralPack.read(packBytes) }

private fun refused(what: () -> Unit): Boolean = try {
    what()
    false
} catch (e: IllegalArgumentException) {
    true
}

/** The answers of the JavaScript side; android/tools/gen-spectral-vectors.mjs describes the file. */
private object Vectors {
    private val bytes: ByteBuffer
    val header: Map<String, Any?>
    private val start: Int

    init {
        val named = System.getenv("SPECTRAL_VECTORS")
        val file = if (named.isNullOrEmpty()) Vectors::class.java.getResourceAsStream("/spectral-vectors.bin.gz")!! else File(named).inputStream()
        bytes = ByteBuffer.wrap(GZIPInputStream(file, 1 shl 16).use { it.readBytes() }).order(ByteOrder.LITTLE_ENDIAN)
        val length = bytes.getInt(0)
        header = Json.obj(Json.parse(String(bytes.array(), 4, length, Charsets.ISO_8859_1)))
        start = 4 + length
    }

    fun list(name: String) = Json.arr(header[name])
    fun double(at: Int, i: Int) = bytes.getDouble(start + at + i * 8)
    fun float(at: Int, i: Int) = bytes.getFloat(start + at + i * 4)
    fun int(at: Int, i: Int) = bytes.getInt(start + at + i * 4)
    fun half(at: Int, i: Int) = bytes.getShort(start + at + i * 2)
}

/** Half floats as numbers in a row, so that neighbours differ by 1 and both zeros are one. */
private fun rank(h: Short): Int = if (h < 0) -(h.toInt() and 0x7fff) else h.toInt()

/** What a shader makes of a colour from nothing but the tables and the uniforms. */
private class ShaderChain(private val set: TableSet, private val u: SpectralUniforms) {
    val linear = DoubleArray(3)
    val out = DoubleArray(3)

    fun run(rgb: DoubleArray) {
        val x = SpectralLook.logExposure(set.film, rgb[0], rgb[1], rgb[2])
        for (c in 0 until 3) x[c] += u.filmOff[c]
        val s = strip(set.strip.table, 0, x)
        if (u.slide) for (c in 0 until 3) s[c] = u.silver[c] - s[c]
        val d = strip(set.strip.table, 1, DoubleArray(3) { m -> x[m] - s[0] * u.couplers[m] - s[1] * u.couplers[3 + m] - s[2] * u.couplers[6 + m] })
        val p: DoubleArray
        if (u.slide) {
            val m = DoubleArray(3) { d[it] - u.grey[it] }.average()
            val t = (d.average() / 0.4).coerceIn(0.0, 1.0)
            val w = 1 + (u.spread - 1) * t * t * (3 - 2 * t)
            p = DoubleArray(3) { (u.grey[it] + m + w * (d[it] - u.grey[it] - m)).coerceIn(0.0, u.dmax[it]) }
        } else {
            val y = SpectralLook.readPrint(set.film, set.print!!, d)
            val v = DoubleArray(3) { y[it] + u.off[it] - u.grey[it] }
            val m = v.average()
            p = SpectralLook.readPaper(set.paper!!, DoubleArray(3) { u.grey[it] + u.grade * (m + u.spread * (v[it] - m) - 0.30103 * u.print) })
        }
        val xyz = SpectralLook.readCube(set.view, DoubleArray(3), u.dmax, p)
        val lin = SpectralLook.times(u.view, DoubleArray(3) { 10.0.pow(xyz[it]) })
        for (c in 0 until 3) lin[c] *= u.lamp
        val y = 0.2126 * lin[0] + 0.7152 * lin[1] + 0.0722 * lin[2]
        for (c in 0 until 3) linear[c] = lin[c] * max(u.finishScale * y + u.finishShift, 0.0) / max(y, 1e-6)
        Knee.apply(linear, set.chroma).copyInto(out)
    }

    private fun strip(t: Table, row: Int, x: DoubleArray) = SpectralLook.readStrip(t, row, SpectralTables.STRIP_LO, SpectralTables.STRIP_HI, x)
}

/** The chroma knee: hue and lightness of CAM16-UCS stay, the chroma C becomes C / (1 + (C / Cmax)^6)^(1/6). */
private object Knee {
    private val C16 = arrayOf(
        doubleArrayOf(0.401288, 0.650173, -0.051461), doubleArrayOf(-0.250268, 1.204414, 0.045854), doubleArrayOf(-0.002079, 0.048952, 0.953127),
    )
    private val XYZ = arrayOf(doubleArrayOf(0.4124, 0.3576, 0.1805), doubleArrayOf(0.2126, 0.7152, 0.0722), doubleArrayOf(0.0193, 0.1192, 0.9505))
    private val FL = (1.0 / 321).pow(4).let { 0.2 * it * 320 + 0.1 * (1 - it).pow(2) * cbrt(320.0) }
    private val gain = doubleArrayOf(0.3127 / 0.329, 1.0, 0.3583 / 0.329).let { d65 ->
        val d = 1 - exp(-106 / 92.0) / 3.6
        DoubleArray(3) { d / dot(C16[it], d65) + 1 - d }
    }
    private val to = DoubleArray(9) { i -> gain[i / 3] * (0 until 3).sumOf { C16[i / 3][it] * XYZ[it][i % 3] } }
    private val from = SpectralLook.inverse(to)
    private val white = doubleArrayOf(0.3127 / 0.329, 1.0, 0.3583 / 0.329).let { d65 -> response(DoubleArray(3) { dot(C16[it], d65) * gain[it] }) }
    private val Aw = 2 * white[0] + white[1] + white[2] / 20
    private val K = (1.64 - 0.29.pow(0.2)).pow(0.73) * FL.pow(0.25)
    private val cz = 0.69 * (1.48 + sqrt(0.2))

    private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    private fun response(v: DoubleArray) = DoubleArray(3) {
        val q = (FL * abs(v[it])).pow(0.42)
        sign(v[it]) * 400 * q / (q + 27.13)
    }

    fun apply(rgb: DoubleArray, table: Table): DoubleArray {
        val r = response(SpectralLook.times(to, rgb))
        val a = r[0] - r[1] * 12 / 11 + r[2] / 11
        val b = (r[0] + r[1] - 2 * r[2]) / 9
        val rho = sqrt(a * a + b * b)
        val light = 2 * r[0] + r[1] + r[2] / 20
        if (rho < 1e-4 || light <= 0) return DoubleArray(3) { max(rgb[it], 0.0) }
        val h = atan2(b, a)
        val j = (light / Aw).pow(cz)
        val e = 0.25 * (cos(h + 2) + 3.8) * 50000 / 13 * 0.725 * 5.0.pow(0.2)
        val w = sqrt(j) * K
        val m = ln1p(0.0228 * (e * rho / (r[0] + r[1] + 1.05 * r[2] + 0.305)).pow(0.9) * w)
        val top = 0.0228 * max(largest(table, 170 * j / (1 + 0.7 * j), h), 1e-6)
        val left = m * (1 + min(m / top, 1e3).pow(6)).pow(-1 / 6.0)
        val t = (expm1(left) / (0.0228 * w)).pow(1 / 0.9)
        val c = a / rho
        val s = b / rho
        val g = 23 * (light + 0.305) * t / (23 * e + t * (11 * c + 108 * s))
        val ga = g * c
        val gb = g * s
        val back = doubleArrayOf(460 * light + 451 * ga + 288 * gb, 460 * light - 891 * ga - 261 * gb, 460 * light - 220 * ga - 6300 * gb)
        for (i in 0 until 3) {
            val v = back[i] / 1403
            back[i] = sign(v) / FL * (27.13 * abs(v) / (400 - abs(v))).pow(1 / 0.42)
        }
        return SpectralLook.times(from, back)
    }

    /** The table goes round in hue and holds its ends in lightness, 1..110. */
    private fun largest(t: Table, lightness: Double, h: Double): Double {
        val y = ((lightness - 1) / 109).coerceIn(0.0, 1.0) * (t.height - 1)
        val j = min(y.toInt(), t.height - 2)
        val x = (h + Math.PI) / (2 * Math.PI) * t.width
        val i = floor(x).toInt()
        val fx = SpectralLook.fraction(x - i)
        val fy = SpectralLook.fraction(y - j)
        val i0 = Math.floorMod(i, t.width)
        val i1 = (i0 + 1) % t.width
        fun row(k: Int) = (1 - fx) * t.at(k * t.width + i0, 0) + fx * t.at(k * t.width + i1, 0)
        return (1 - fy) * row(j) + fy * row(j + 1)
    }
}

class SpectralPackTest {
    @Test fun `the pack is the one the vectors belong to`() {
        val sum = MessageDigest.getInstance("SHA-256").digest(packBytes).joinToString("") { "%02x".format(it) }
        assertEquals("run android/tools/gen-spectral-vectors.mjs", Vectors.header["pack"], sum)
    }

    @Test fun `fourteen films and six papers, whole`() {
        assertEquals(14, pack.films.size)
        assertEquals(4, pack.films.values.count { it.positive })
        assertEquals(6, pack.papers.size)
        assertEquals(listOf("kodak_portra_800"), pack.films.values.filter { it.pushed.isNotEmpty() }.map { it.name })
        for (f in pack.films.values) {
            assertTrue(f.name, f.curves.all { it.size == SpectralPack.NODES } && f.dyes.all { it.size == SpectralPack.BANDS })
            assertEquals(48 * 48 * 4, f.exposure.half.size)
            for (i in 0 until 48 * 48) assertEquals(Half.ONE, f.exposure.half[i * 4 + 3])
            if (!f.positive) for (p in pack.papers.values) assertTrue("${f.name} on ${p.name}", f.name in p.filters)
        }
        assertEquals(720 * 64, pack.chroma.half.size)
    }

    @Test fun `what is not a pack, or not all of one, is refused`() {
        assertTrue(refused { SpectralPack.read(ByteArray(0)) })
        assertTrue(refused { SpectralPack.read(ByteArray(16)) })
        assertTrue(refused { SpectralPack.read(packBytes.copyOf(100)) })
        assertTrue(refused { SpectralPack.read(packBytes.copyOf(packBytes.size - 1)) })
    }

    @Test fun `every half float comes back, and the nearest is taken`() {
        for (h in 0 until 0x7C00) {
            val v = Half.toDouble(h.toShort())
            assertEquals(h.toShort(), Half.of(v))
            if (h > 0) assertEquals((h or 0x8000).toShort(), Half.of(-v))
            if (h == 0x7BFF) break
            val next = Half.toDouble((h + 1).toShort())
            assertEquals(h.toShort(), Half.of(v + (next - v) * 0.4999))
            assertEquals((h + 1).toShort(), Half.of(v + (next - v) / 2))
        }
        assertTrue(refused { Half.of(65520.0) })
        assertTrue(refused { Half.of(Double.NaN) })
    }
}

/** The same numbers as in the mockup. The gates are 2e-6 before rounding, one step of half floats, 1e-3 in linear light. */
class SpectralVectorsTest {
    @Test fun `tables before and after rounding`() {
        var worst = 0.0
        var where = ""
        var steps = 0
        var flipped = 0
        var count = 0
        for (entry in Vectors.list("tables")) {
            val t = Json.obj(entry)
            val film = (t["film"] as String?)?.let(pack::film)
            val paper = (t["paper"] as String?)
            val a = (t["a"] as Double).toFloat()
            val b = (t["b"] as Double).toFloat()
            val name = "${t["kind"]} ${film?.name} $paper $a $b"
            val at = (t["at"] as Double).toInt()
            val n = (t["texels"] as Double).toInt()
            val table: Table
            val raw: DoubleArray
            when (t["kind"]) {
                "film" -> {
                    raw = DoubleArray(SpectralTables.STRIP * 6)
                    val s = SpectralTables.filmStrip(film!!, a, b, raw)
                    table = s.table
                    val numbers = doubleArrayOf(s.amount, s.spread, s.rises) + s.tops
                    for (i in 0 until 6) assertEquals(name, Vectors.double(at, i), numbers[i], 2e-6)
                    assertTrue(name, s.rises > 0)
                }
                "print" -> {
                    raw = DoubleArray(SpectralTables.PRINT_NODES.let { it * it * it } * 3)
                    table = SpectralTables.printCube(pack, film!!, pack.paper(paper!!), a, b, raw)
                }
                "paper" -> {
                    raw = DoubleArray(SpectralTables.STRIP * 3)
                    table = SpectralTables.paperStrip(pack.paper(paper!!), raw)
                }
                else -> {
                    val medium: Medium = pack.papers[paper] ?: pack.film(paper!!)
                    raw = DoubleArray(medium.viewNodes.let { it * it * it } * 3)
                    table = SpectralTables.viewCube(medium, raw)
                }
            }
            val values = at + 48
            val texels = values + n * 24
            val halves = texels + (n * 4 + 7) / 8 * 8
            for (i in 0 until n) {
                val texel = Vectors.int(texels, i)
                assertEquals(name, Half.ONE, table.half[texel * 4 + 3])
                for (c in 0 until 3) {
                    val d = abs(raw[texel * 3 + c] - Vectors.double(values, i * 3 + c))
                    if (!(d <= worst)) {
                        worst = d
                        where = "$name, texel $texel"
                    }
                    val step = abs(rank(table.half[texel * 4 + c]) - rank(Vectors.half(halves, i * 3 + c)))
                    steps = max(steps, step)
                    if (step > 0) flipped++
                    count++
                }
            }
        }
        val found = "before rounding $worst ($where); half floats: $steps steps at most, $flipped of $count differ"
        println(found)
        assertTrue(found, worst <= 2e-6)
        assertTrue(found, steps <= 1)
    }

    @Test fun `from a colour to the screen`() {
        val colours = Vectors.list("colours").map { c -> Json.arr(c).map { it as Double }.toDoubleArray() }
        val cache = TableCache(pack)
        var worst = 0.0
        var linear = 0.0
        var numbers = 0.0
        var where = ""
        for (entry in Vectors.list("looks")) {
            val l = Json.obj(entry)
            fun value(k: String) = (l[k] as Double).toFloat()
            val choice = SpectralChoice(
                l["film"] as String, l["paper"] as String?, value("push"), value("chroma"), value("magenta"), value("yellow"),
                if (l["black"] == "frame") Black.FRAME else Black.PAPER, l["cast"] as Boolean,
            )
            val at = (l["at"] as Double).toInt()
            cache.get(choice).use { set ->
                val u = set.uniforms(value("grade"), value("print"))
                assertEquals(choice.toString(), choice.paper == null, u.slide)
                val flat = u.filmOff + u.silver + u.dmax + u.couplers + u.off + u.grey + u.grade + u.spread + u.print + u.lamp +
                    u.view + u.finishScale + u.finishShift
                for ((i, v) in flat.withIndex()) numbers = max(numbers, abs(v - Vectors.double(at, i)))
                val chain = ShaderChain(set, u)
                val answers = at + flat.size * 8
                for ((n, rgb) in colours.withIndex()) {
                    chain.run(rgb)
                    for (c in 0 until 3) {
                        linear = max(linear, abs(chain.linear[c] - Vectors.float(answers, n * 6 + c)))
                        val d = abs(chain.out[c] - Vectors.float(answers, n * 6 + 3 + c))
                        if (!(d <= worst)) {
                            worst = d
                            where = "$choice, colour $n"
                        }
                    }
                }
            }
        }
        val found = "uniforms $numbers; linear light $linear; on the screen $worst ($where)"
        println(found)
        assertTrue(found, numbers <= 1e-4)
        assertTrue(found, linear <= 1e-3)
        assertTrue(found, worst <= 1e-3)
    }

    @Test fun `halation by the class of the film`() {
        for (entry in Vectors.list("halation")) {
            val (cls, h, own, wanted) = Json.arr(entry)
            val v = SpectralLook.halation(cls as String, (h as Double).toFloat(), (own as Double).toFloat())
            assertArrayEquals("$cls $h $own", Json.arr(wanted).map { it as Double }.toDoubleArray(), v, 1e-12)
        }
    }
}

class TableCacheTest {
    private val portra = SpectralChoice("kodak_portra_400", "kodak_portra_endura")
    private val slide = SpectralChoice("kodak_ektachrome_100", null)

    @Test fun `equal choices share their tables, others only what does not differ`() {
        val cache = TableCache(pack)
        val one = cache.get(portra)
        cache.get(portra.copy(push = -0f, chroma = Float.NaN)).use {
            assertSame(one.strip, it.strip)
            assertSame(one.print, it.print)
        }
        cache.get(portra.copy(push = 1f)).use {
            assertNotSame(one.strip, it.strip)
            assertSame(one.print, it.print)
        }
        cache.get(portra.copy(yellow = 5f)).use {
            assertSame(one.strip, it.strip)
            assertNotSame(one.print, it.print)
            assertSame(one.view, it.view)
            assertSame(one.finish, it.finish)
        }
        cache.get(portra.copy(black = Black.FRAME)).use {
            assertSame(one.view, it.view)
            assertNotSame(one.finish, it.finish)
        }
        cache.get(portra.copy(film = "kodak_ektar_100", paper = "kodak_2383")).use {
            assertNotSame(one.view, it.view)
            assertNotSame(one.paper, it.paper)
        }
        cache.get(slide).use {
            assertEquals(null, it.print)
            assertEquals(null, it.paper)
        }
        one.close()
    }

    @Test fun `the strips and print cubes used last are kept, up to the limits`() {
        val cache = TableCache(pack)
        fun push(i: Int) = portra.copy(push = i / 10f)
        for (i in 1..TableCache.STRIPS) cache.get(push(i)).close()
        cache.get(push(1)).close()                                       // used again, so 2 is the oldest
        cache.get(push(17)).close()
        val kept = cache.stripKeys().map { it.a }
        assertEquals(TableCache.STRIPS, kept.size)
        assertTrue(0.1f in kept && 0.2f !in kept && 1.7f in kept)

        for (i in 1..TableCache.PRINTS + 3) cache.get(portra.copy(magenta = i.toFloat())).close()
        assertEquals((4..TableCache.PRINTS + 3).map { it.toFloat() }, cache.printKeys().map { it.a })
    }

    @Test fun `tables in use are not dropped`() {
        val cache = TableCache(pack)
        fun push(i: Int) = portra.copy(push = i / 10f)
        val open = (0..TableCache.STRIPS + 3).map { cache.get(push(it)) }
        assertEquals(TableCache.STRIPS + 4, cache.stripKeys().size)
        cache.get(push(0)).use { assertSame(open[0].strip, it.strip) }
        open.drop(1).forEach { it.close() }
        assertEquals(TableCache.STRIPS, cache.stripKeys().size)
        for (i in -20..-1) cache.get(push(i)).close()
        cache.get(push(0)).use { assertSame(open[0].strip, it.strip) }
        // closing twice counts once: a second user would lose his tables otherwise
        val second = cache.get(push(0))
        open[0].close()
        open[0].close()
        for (i in -20..-1) cache.get(push(i)).close()
        cache.get(push(0)).use { assertSame(second.strip, it.strip) }
        second.close()
        for (i in -20..-1) cache.get(push(i)).close()
        assertTrue(cache.stripKeys().none { it.a == 0f })
    }

    @Test fun `a set is ready when only a strip is missing`() {
        val cache = TableCache(pack)
        assertFalse(cache.ready(portra))
        assertFalse(cache.ready(slide))
        cache.get(portra).close()
        cache.get(slide).close()
        assertTrue(cache.ready(portra) && cache.ready(portra.copy(push = 1f, chroma = -1f)) && cache.ready(slide.copy(push = 1f)))
        assertFalse(cache.ready(portra.copy(magenta = 1f)))
        assertFalse(cache.ready(portra.copy(paper = "kodak_2383")))
    }

    @Test fun `asking whether a set is ready does not count as using it`() {
        val cache = TableCache(pack)
        cache.get(portra.copy(magenta = 1f)).close()
        cache.get(portra.copy(magenta = 2f)).close()
        assertTrue(cache.ready(portra.copy(magenta = 1f)))
        assertEquals(listOf(1f, 2f), cache.printKeys().map { it.a })
    }

    @Test fun `wrong choices are refused and leave nothing behind`() {
        val cache = TableCache(pack)
        for (bad in listOf(
            portra.copy(film = "none"), portra.copy(paper = "none"), portra.copy(paper = null), slide.copy(paper = "kodak_2383"),
            portra.copy(magenta = -1e9f),
        )) assertTrue(bad.toString(), refused { cache.get(bad).close() })
        assertFalse(cache.ready(portra.copy(magenta = -1e9f)))
        assertTrue(cache.printKeys().isEmpty())
        cache.get(portra).close()
    }

    @Test fun `many threads get the same tables, each built once`() {
        val cache = TableCache(pack)
        val pool = Executors.newFixedThreadPool(8)
        try {
            val choices = listOf(portra, slide, portra.copy(push = 2f), portra.copy(film = "kodak_gold_200"))
            val sets = pool.invokeAll(List(64) { Callable { cache.get(choices[it % choices.size]) } }).map { it.get() }
            for ((i, set) in sets.withIndex()) {
                assertSame(sets[i % choices.size].strip, set.strip)
                assertSame(sets[i % choices.size].print, set.print)
                assertSame(sets[i % choices.size].finish, set.finish)
            }
            assertSame(sets[0].view, sets[2].view)
            assertSame(sets[0].view, sets[3].view)
            sets.forEach { it.close() }
        } finally {
            pool.shutdownNow()
        }
    }
}
