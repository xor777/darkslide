package app.darkslide.film

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

internal fun asset(name: String): String {
    // unit tests run with the module folder as the working directory
    val f = sequenceOf(File("src/main/assets/film/$name"), File("film/src/main/assets/film/$name")).first { it.exists() }
    return f.readText(Charsets.UTF_8)
}

internal val catalogue: Catalogue by lazy { Catalogue.parse(asset("catalogue.json")) }

private fun doubles(v: Any?): DoubleArray = Json.arr(v).map { it as Double }.toDoubleArray()

class CatalogueTest {
    @Test fun `twenty films and seven print media in the mockup's order`() {
        assertEquals(20, catalogue.films.size)
        assertEquals(7, catalogue.papers.size)
        assertEquals("portra160", catalogue.films.first().id)
        assertEquals("doublex", catalogue.films.last().id)
        assertEquals(20, catalogue.films.map { it.id }.toSet().size)
        assertEquals(7, catalogue.papers.map { it.id }.toSet().size)
    }

    @Test fun `types and print media agree`() {
        for (f in catalogue.films) {
            assertTrue(f.id, f.short.isNotEmpty() && f.short.length <= 10)
            if (f.type == FilmType.SLIDE) {
                assertNull(f.id, f.paper)
                assertTrue(f.id, f.papers.isEmpty())
                assertNull(catalogue.paperFor(f, "v2383"))
            } else {
                assertNotNull(f.id, catalogue.paperById(f.paper))
                assertTrue(f.id, f.paper in f.papers)
                assertEquals(f.id, f.papers.size, catalogue.papersOf(f).size)
                assertEquals(f.id, f.paper, catalogue.paperFor(f, null)?.id)
                assertEquals(f.id, f.paper, catalogue.paperFor(f, "no such paper")?.id)
                assertEquals(f.id, f.papers.first(), catalogue.paperFor(f, f.papers.first())?.id)
                assertEquals(f.id, f.type == FilmType.BW, catalogue.paperById(f.paper)!!.bw)
            }
        }
        assertEquals(4, catalogue.films.count { it.type == FilmType.SLIDE })
        assertEquals(5, catalogue.films.count { it.type == FilmType.BW })
    }

    @Test fun `the numbers of CineStill 800T are the mockup's`() {
        val f = catalogue.filmById("cs800t")!!
        assertEquals("CineStill 800T", f.name)
        assertEquals("CS 800T", f.short)
        assertEquals(FilmType.NEGATIVE, f.type)
        assertEquals(800, f.iso)
        assertEquals("v2383", f.paper)
        assertArrayEquals(doubleArrayOf(0.506, 0.5, 0.494), f.look.gamma, 0.0)
        assertArrayEquals(doubleArrayOf(-0.2, -0.2, -0.2), f.look.speed, 0.0)
        assertArrayEquals(doubleArrayOf(0.95, 0.06, -0.01, -0.053, 1.013, 0.04, -0.031, 0.1, 0.931), f.look.sens, 0.0)
        assertEquals(0.89, f.look.coupleSat, 0.0)
        assertArrayEquals(doubleArrayOf(-0.02, 0.0, 0.025), f.look.cast, 0.0)
        assertArrayEquals(doubleArrayOf(2.0, 0.36, 0.05), f.look.halationTint, 0.0)
        assertEquals(1.15, f.look.grainSize, 0.0)
        assertEquals(FilmDefaults(0.31f, 1f, 0.8f, 1.4f, 0.18f), f.defaults)
        val p = catalogue.paperById("v2383")!!
        assertFalse(p.bw)
        assertTrue(p.gamma > 1 && p.range > 1)
    }

    @Test fun `a broken catalogue is refused`() {
        for (bad in listOf("", "{", "{\"films\":[]}", "{\"films\":[{}],\"papers\":[]}", "[1,2]")) {
            try {
                Catalogue.parse(bad)
                throw AssertionError("accepted: $bad")
            } catch (e: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test fun `the JSON reader reads what it must`() {
        val v = Json.obj(Json.parse(""" {"a": [1, -2.5e1, true, null, "x\"\u0416\n"], "b": {}} """))
        assertEquals(listOf(1.0, -25.0, true, null, "x\"Ж\n"), v["a"])
        assertEquals(emptyMap<String, Any?>(), v["b"])
        assertEquals("\"a\\\"\\n\"", Json.quote("a\"\n"))
    }
}

class ParamsTest {
    @Test fun `the defaults are the web engine's`() {
        val d = Json.obj(Json.obj(Json.parse(asset("catalogue.json")))["defaultParams"])
        assertEquals(Params.NAMES.toSet(), d.keys)
        assertEquals(13, Params.NAMES.size)
        val p = Params()
        for (name in Params.NAMES) assertEquals(name, (d[name] as Double).toFloat(), ParamsCodec.get(p, name)!!, 0f)
    }

    @Test fun `with and merged change what they name and nothing else`() {
        val p = Params()
        assertEquals(p.copy(exposure = 0.3f), p.with("exposure", 0.3f))
        assertSame(p, p.with("nothing", 1f))
        assertSame(p, p.with("grain", Float.NaN))
        assertEquals(p.copy(exposure = 0.3f, grain = 0.35f), p.merged("""{"exposure":0.3,"grain":0.35,"other":1,"tint":"x"}"""))
        assertEquals(p, Params().merged(p.toJson()))
        var q = p
        for ((i, name) in Params.NAMES.withIndex()) q = q.with(name, i / 16f)
        for ((i, name) in Params.NAMES.withIndex()) assertEquals(name, i / 16f, ParamsCodec.get(q, name)!!, 0f)
        assertEquals(q, Params().merged(q.toJson()))
    }

    @Test fun `a film's defaults are the engine's with the film's own texture`() {
        for (f in catalogue.films) {
            val p = ParamsCodec.defaultsFor(f)
            assertEquals(Params().copy(
                grain = f.defaults.grain, grainSize = f.defaults.grainSize, halation = f.defaults.halation,
                halationRadius = f.defaults.halationRadius, bloom = f.defaults.bloom,
            ), p)
        }
        assertEquals(Params(), ParamsCodec.defaultsFor(null))
    }

    @Test fun `the opening state is the mockup's`() {
        // CineStill 800T on Vision 2383, exposure +0,30, all else the film's own
        assertEquals("cs800t", Demo.FILM)
        assertEquals(Demo.PAPER, catalogue.filmById(Demo.FILM)!!.paper)
        val p = Demo.params(catalogue)
        assertEquals(0.3f, p.exposure, 0f)
        assertEquals(0.31f, p.grain, 0f)
        assertEquals(0.8f, p.halation, 0f)
        assertEquals(1.4f, p.halationRadius, 0f)
        assertEquals(0.18f, p.bloom, 0f)
    }

    @Test fun `setLook follows the rule of the contract`() {
        val s = EngineState(catalogue)
        assertEquals(Look("cs800t", "v2383"), s.look())
        assertTrue(s.setLook("portra400", null))
        assertEquals(Look("portra400", "v2383"), s.look())            // printed on it: the medium stays
        assertTrue(s.setLook("trix400", null))
        assertEquals(Look("trix400", "multigrade"), s.look())         // not printed on it: the usual one
        assertTrue(s.setLook("velvia50", "v2383"))
        assertEquals(Look("velvia50", null), s.look())
        assertFalse(s.setLook("no such film", null))
        assertTrue(s.setLook("gold200", null))
        assertEquals(Look("gold200", "edge"), s.look())
        assertTrue(s.setLook(null, "crystal"))
        assertEquals(Look("gold200", "crystal"), s.look())
        assertFalse(s.setLook(null, "crystal"))
    }
}

class LookMathsTest {
    private val fixture: Map<String, Any?> by lazy {
        Json.obj(Json.parse(javaClass.getResource("/model-fixture.json")!!.readText(Charsets.UTF_8)))
    }

    private fun params(o: Map<String, Any?>): Params {
        var p = Params()
        for ((k, v) in o) p = p.with(k, (v as Double).toFloat())
        return p
    }

    @Test fun `print light, white balance and the developed colour equal FilmLab_model`() {
        val patches = Json.arr(fixture["patches"]).map(::doubles)
        val cases = Json.arr(fixture["cases"]).map { Json.obj(it) }
        assertTrue(cases.size >= 100)
        var worst = 0.0
        for (c in cases) {
            val film = catalogue.filmById(c["film"] as String)!!
            val paper = catalogue.paperById(c["paper"] as String?)
            val p = params(Json.obj(c["params"]))
            val d = LookMaths.deriveLook(film, paper, p)
            val name = "${film.id} on ${paper?.id} with ${c["params"]}"
            val light = doubles(c["printLight"])
            for (i in 0 until 3) assertEquals(name, light[i], d.printLight[i], 2e-6)
            val wb = doubles(c["whiteBalance"])
            val mine = LookMaths.whiteBalance(p.temp.toDouble(), p.tint.toDouble())
            for (i in 0 until 3) assertEquals(name, wb[i], mine[i], 1e-6)
            val want = Json.arr(c["develop"]).map(::doubles)
            for ((k, e) in patches.withIndex()) {
                val got = LookMaths.develop(d, e)
                for (i in 0 until 3) {
                    worst = max(worst, abs(got[i] - want[k][i]))
                    assertEquals("$name patch $k", want[k][i], got[i], 2e-6)   // float parameters: 1e-7 off at most
                }
            }
        }
        assertTrue(worst < 2e-6)
    }

    @Test fun `scene light equals FilmLab_model`() {
        for (set in Json.arr(fixture["sceneLight"]).map { Json.obj(it) }) {
            val src = Json.obj(set["source"])
            val em = src["emissive"] == true
            val s = LookMaths.deriveSource(em, src["emissiveGain"] as Double?, src["expand"] as Double?, src["undoContrast"] as Double?)
            for (row in Json.arr(set["rows"]).map { Json.obj(it) }) {
                val got = LookMaths.sceneLight(s, doubles(row["rgb"]), if (em) doubleArrayOf(0.5, 0.25, 0.1) else null)
                assertArrayEquals(doubles(row["light"]), got, 1e-12)
            }
        }
    }

    @Test fun `the constants are those of engine_js`() {
        val c = Json.obj(Json.obj(Json.parse(asset("shaders.json")))["constants"])
        assertEquals(c["MAX_SOURCE_EDGE"], LookMaths.MAX_SOURCE_EDGE.toDouble())
        assertEquals(c["GLOW_LONG_EDGE"], LookMaths.GLOW_LONG_EDGE.toDouble())
        assertEquals(c["GLOW_LEVELS"], LookMaths.GLOW_LEVELS.toDouble())
        assertEquals(c["GLOW_RANGE_LIMIT"], LookMaths.GLOW_RANGE_LIMIT)
        assertEquals(c["SCRATCH_SIZE"], LookMaths.SCRATCH_SIZE.toDouble())
        assertEquals(c["SCRATCH_SIZE"], Tiles.TILE.toDouble())
        assertEquals(c["AREA_TEXELS"], LookMaths.AREA_TEXELS)
        assertArrayEquals(doubles(c["BLOOM_WEIGHTS"]), LookMaths.BLOOM_WEIGHTS, 0.0)
        assertEquals(c["HALATION_STAGE"], LookMaths.HALATION_STAGE)
        assertEquals(c["HALATION_SKIRT"], LookMaths.HALATION_SKIRT)
        assertEquals(c["DEFAULT_UNDO_CONTRAST"], 1.25)
        assertEquals(c["DEFAULT_EMISSIVE_GAIN"], 24.0)
        assertEquals(c["REV"], SpectralTables.REV.toDouble())
        assertEquals(c["NOISE_SIZE"], Noise.SIZE.toDouble())
        assertEquals(c["NOISE_SEED"], Noise.SEED.toDouble())
        assertEquals(c["KEPT_TABLES"], mapOf("film" to TableCache.STRIPS.toDouble(), "print" to TableCache.PRINTS.toDouble()))
    }

    @Test fun `the shaders are all there and say what they are`() {
        val s = ShaderSources.parse(asset("shaders.json"))
        for (n in listOf("VERTEX_SHADER", "GLSL_HEAD", "GLSL_HASH", "GLSL_GLOW_CODEC", "GLSL_SCENE",
            "FS_GLOW_SOURCE", "FS_GLOW_DOWN", "FS_GLOW_UP", "FS_DEVELOP", "FS_MIPMAP",
            "GLSL_TABLES", "GLSL_KNEE", "FS_DEVELOP_TABLES", "FS_FILTER", "TABLE_CONSTANTS")) assertTrue(n, s[n].isNotBlank())
        assertTrue(s["GLSL_HEAD"].startsWith("#version 300 es"))
        assertTrue(s["FS_DEVELOP"].contains("uniform vec4 uGrain"))
        assertTrue(s["FS_DEVELOP_TABLES"].contains("uniform vec4 uGrain"))
        assertTrue(s["FS_GLOW_SOURCE"].contains("#ifdef GLOW_LAYERS"))
    }

    @Test fun `the assets were generated from the mockup as it is now`() {
        // unit tests run with the module folder as the working directory
        val root = sequenceOf(File("../.."), File("..")).firstOrNull { File(it, "prototype/js/engine.js").exists() }
        assumeTrue("the mockup is not beside the module", root != null)
        val lines = asset("SOURCES.txt").lines().filter { "  prototype/" in it }
        assertEquals(5, lines.size)
        for (line in lines) {
            val (sum, name) = line.split("  ", limit = 2)
            val now = MessageDigest.getInstance("SHA-256").digest(File(root, name).readBytes()).joinToString("") { "%02x".format(it) }
            assertEquals("$name has changed: run android/tools/gen-assets.mjs", sum, now)
        }
    }

    @Test fun `halation weights sum to one and slide with the radius`() {
        for (r in doubleArrayOf(0.25, 0.5, 1.0, 1.4, 2.0, 4.0)) {
            val w = LookMaths.halationWeights(r)
            assertEquals(5, w.size)
            assertEquals(1.0, w.sum(), 1e-12)
        }
        // radius 1: the core between stage 0 and 1, the skirt on the next two (engine.js, halationWeights)
        assertArrayEquals(
            doubleArrayOf(0.25 / 1.56, (0.75 + 0.4 * 0.25) / 1.56, (0.4 * 0.75 + 0.16 * 0.25) / 1.56, 0.16 * 0.75 / 1.56, 0.0),
            LookMaths.halationWeights(1.0), 1e-12,
        )
    }

    @Test fun `grain is tied to the output size as in the web engine`() {
        val film = catalogue.filmById("cs800t")!!
        val p = Demo.params(catalogue)
        val per = 2200 / 1.15
        val big = LookMaths.grainSettings(film, p, 6000.0)
        assertEquals(per, big.cells, 1e-9)
        assertEquals(0.06 * 0.31f, big.rms, 1e-12)
        val small = LookMaths.grainSettings(film, p, 1000.0)
        assertEquals(1000.0, small.cells, 0.0)
        assertEquals(0.06 * 0.31f * 1000 / per, small.rms, 1e-12)
        val off = LookMaths.grainSettings(film, p.copy(grain = 0f), 1000.0)
        assertEquals(0.0, off.rms, 0.0)
        assertEquals(0.0, LookMaths.grainSettings(film, p, 0.0).rms, 0.0)
    }

    @Test fun `the glow pyramid starts at 512 px with edges that halve four times`() {
        assertArrayEquals(intArrayOf(384, 512), LookMaths.pyramidSize(1200, 1600))
        assertArrayEquals(intArrayOf(512, 336), LookMaths.pyramidSize(6000, 4000))
        assertArrayEquals(intArrayOf(512, 512), LookMaths.pyramidSize(100, 100))
        assertArrayEquals(intArrayOf(512, 16), LookMaths.pyramidSize(4000, 10))
    }

    @Test fun `the picture is fitted, centred and clamped as in the web engine`() {
        val r = LookMaths.deviceRect(1080, 1500, 1200, 1600, 1.0, 0.5, 0.5)
        assertArrayEquals(doubleArrayOf(0.0, 30.0, 1080.0, 1440.0), r, 1e-9)
        val wide = LookMaths.deviceRect(1080, 1500, 1620, 1080, 1.0, 0.5, 0.5)
        assertArrayEquals(doubleArrayOf(0.0, 390.0, 1080.0, 720.0), wide, 1e-9)
        assertEquals(8 / 0.9, LookMaths.maxZoom(1080, 1500, 1200, 1600, 1600), 1e-9)      // eight screen pixels per image pixel
        assertEquals(8.0, LookMaths.maxZoom(1080, 1500, 300, 400, 400), 0.0)                // never less than 8
        assertEquals(8 / (1080.0 / 4000), LookMaths.maxZoom(1080, 1500, 4000, 3000, 4000), 1e-9)
        assertArrayEquals(doubleArrayOf(1.0, 0.5, 0.5), LookMaths.clampView(1080, 1500, 1200, 1600, 1600, 0.2, 0.9, 0.1), 0.0)
        val z = LookMaths.clampView(1080, 1500, 1200, 1600, 1600, 2.0, 0.0, 1.0)
        assertEquals(2.0, z[0], 0.0)
        assertEquals(0.25, z[1], 1e-12)
        assertEquals(1 - 1500 / (2 * 1440.0 * 2), z[2], 1e-12)
    }

    @Test fun `the padding is kept free, and the view is clamped to what is left`() {
        val pad = Padding(top = 100f, right = 40f, bottom = 700f, left = 0f)
        // free: 1040 x 1600 at 0, 100 of 1080 x 2400; a 3 : 4 picture is held by its width
        val r = LookMaths.deviceRect(1080, 2400, 1200, 1600, 1.0, 0.5, 0.5, pad)
        assertArrayEquals(doubleArrayOf(0.0, 100 + LookMaths.jsRound((1600 - 1040 * 4 / 3.0) / 2), 1040.0, 1040 * 4 / 3.0), r, 1e-9)
        assertEquals(8 / (1040.0 / 1200), LookMaths.maxZoom(1080, 2400, 1200, 1600, 1600, pad), 1e-9)
        val z = LookMaths.clampView(1080, 2400, 1200, 1600, 1600, 2.0, 0.0, 1.0, pad)
        val at = LookMaths.deviceRect(1080, 2400, 1200, 1600, z[0], z[1], z[2], pad)
        assertEquals(0.0, at[0], 0.0)                                   // the left edge on the padding line
        assertEquals(1700.0, at[1] + at[3], 0.51)                       // the lower edge on the lower one
        // a padding that leaves nothing still leaves a pixel, and rubbish counts as none
        assertArrayEquals(doubleArrayOf(0.0, 2000.0, 1080.0, 1.0), LookMaths.freeArea(1080, 2400, Padding(2000f, 0f, 900f, 0f)), 0.0)
        assertEquals(Padding(0f, 0f, 3f, 0f), LookMaths.readPadding(Padding(-4f, Float.NaN, 3f, Float.POSITIVE_INFINITY)))
    }

    @Test fun `strength and compare are one cross-fade`() {
        assertEquals(0.0, LookMaths.originalShare(1.0, 0.0), 0.0)
        assertEquals(0.25, LookMaths.originalShare(1.0, 0.25), 0.0)
        assertEquals(0.4, LookMaths.originalShare(0.6, 0.0), 1e-12)
        assertEquals(1.0, LookMaths.originalShare(0.6, 1.0), 1e-12)
        assertEquals(1 - 0.6 * 0.5, LookMaths.originalShare(0.6, 0.5), 1e-12)
    }
}

class TilesTest {
    @Test fun `the export keeps the source's size unless it is told or forced to reduce it`() {
        assertArrayEquals(intArrayOf(6000, 4000), Tiles.exportSize(6000, 4000, 0, 16384))
        assertArrayEquals(intArrayOf(6000, 4000), Tiles.exportSize(6000, 4000, 9000, 16384))        // never enlarged
        assertArrayEquals(intArrayOf(1024, 683), Tiles.exportSize(6000, 4000, 1024, 16384))
        assertArrayEquals(intArrayOf(768, 1024), Tiles.exportSize(1200, 1600, 1024, 1600))
        assertArrayEquals(intArrayOf(4096, 2731), Tiles.exportSize(6000, 4000, 0, 4096))            // the texture limit
        assertArrayEquals(intArrayOf(1, 1000), Tiles.exportSize(2, 4000, 1000, 4096))
    }

    @Test fun `tiles cover every pixel once, row by row`() {
        for ((w, h) in listOf(6000 to 4000, 1024 to 1024, 1025 to 1, 1 to 1, 768 to 1024, 2048 to 3000, 4096 to 2731)) {
            val tiles = Tiles.tiles(w, h)
            assertEquals(ceil(w / 1024.0).toInt() * ceil(h / 1024.0).toInt(), tiles.size)
            assertEquals(tiles.size, Tiles.tileCount(w, h))
            var area = 0L
            var i = 0
            var y = 0
            while (y < h) {
                var x = 0
                while (x < w) {
                    val t = tiles[i++]
                    assertEquals(x, t.x)
                    assertEquals(y, t.y)
                    assertTrue(t.w in 1..1024 && t.h in 1..1024)
                    assertTrue(t.x + t.w <= w && t.y + t.h <= h)
                    area += t.w.toLong() * t.h
                    x += t.w
                }
                y += tiles[i - 1].h
            }
            assertEquals(w.toLong() * h, area)
        }
        // 24 megapixels: 6 x 4 tiles
        assertEquals(24, Tiles.tiles(6000, 4000).size)
        assertEquals(Tiles.Tile(5120, 3072, 880, 928), Tiles.tiles(6000, 4000).last())
    }

    @Test fun `a small tile size is honoured`() {
        val t = Tiles.tiles(10, 7, 4)
        assertEquals(6, t.size)
        assertEquals(Tiles.Tile(8, 4, 2, 3), t.last())
    }

    @Test fun `a sheet of thumbnails is as square as the list allows and starts its cells on even pixels`() {
        assertEquals(Tiles.Sheet(96, 5, 4), Tiles.sheet(20, 96, 1024, 2048))
        assertEquals(Tiles.Sheet(98, 1, 1), Tiles.sheet(1, 97, 1024, 2048))
        assertEquals(Tiles.Sheet(288, 7, 7), Tiles.sheet(100, 288, 1024, 2048))     // 49 to a sheet, three sheets
        assertEquals(Tiles.Sheet(1024, 2, 1), Tiles.sheet(2, 1024, 1024, 2048))
    }
}

class ProbaTest {
    @Test fun `five bands share the visible photo with a line of field between them`() {
        val b = Proba.bandEdges(doubleArrayOf(0.0, 30.0, 1080.0, 1470.0), doubleArrayOf(0.0, 100.0, 1080.0, 1400.0), 2.625)
        assertEquals(5, b.size)
        assertEquals(0, b.first()[0])
        assertEquals(1080, b.last()[2])
        for (i in 0 until 5) {
            assertEquals(100, b[i][1])
            assertEquals(1400, b[i][3])
            if (i > 0) assertEquals(3, b[i][0] - b[i - 1][2])
            assertTrue(b[i][2] - b[i][0] in 213..214)
        }
        assertTrue(Proba.bandEdges(doubleArrayOf(0.0, 0.0, 20.0, 1400.0), doubleArrayOf(0.0, 0.0, 1080.0, 1400.0), 2.625).isEmpty())
    }

    @Test fun `five prints stand side by side inside the free rect`() {
        val p = Proba.printPaddings(412, 915, floatArrayOf(0f, 60f, 412f, 600f), 1f)
        val tile = (412f - 16 - 24) / 5
        assertEquals(5, p.size)
        assertEquals(8f, p[0].left, 1e-3f)
        assertEquals(8f, p[4].right, 1e-3f)
        for (i in 0 until 5) {
            assertEquals(tile, 412 - p[i].left - p[i].right, 1e-3f)
            assertEquals(68f, p[i].top, 0f)
            assertEquals(915f - 600 + 38, p[i].bottom, 0f)
        }
    }
}

class HistogramTest {
    @Test fun `every pixel is counted once in each channel`() {
        val px = java.nio.ByteBuffer.wrap(byteArrayOf(0, 0, 0, -1, -1, -1, -1, -1, 128.toByte(), 4, 3, -1))
        val h = LookMaths.histogram(px, 3)
        for (c in h) assertEquals(3, c.sum())
        assertEquals(1, h[0][0]); assertEquals(1, h[0][63])
        assertEquals(1, h[1][32]); assertEquals(1, h[2][1]); assertEquals(2, h[3][0])
        assertEquals(1, h[0][30 shr 2])               // 0.2126 * 128 + 0.7152 * 4 + 0.0722 * 3 = 30.3
    }
}
