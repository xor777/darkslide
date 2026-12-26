package app.darkslide.film

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max

/**
 * What light meets last: a paper, or a slide that is seen directly. Dyes come in the order cyan, magenta, yellow, which is
 * the order of the layers that hold them: red, green, blue. Arrays over wavelength have [SpectralPack.BANDS] numbers.
 */
internal sealed interface Medium {
    val name: String

    /** First and last wavelength with data, as indices; both count. */
    val band: IntArray
    val dyes: Array<DoubleArray>
    val base: DoubleArray

    /** The densest each layer gets. */
    val dmax: DoubleArray
    val view: ViewingLight

    /** Nodes along an edge of the table that leads from its density to colour. */
    val viewNodes: Int
}

/** Light a medium is looked at in, times the observer's curves for X, Y, Z; and the way from there to linear sRGB, by rows. */
internal class ViewingLight(val matrix: DoubleArray, val weights: Array<DoubleArray>)

internal class FilmProfile(
    override val name: String,
    /** A slide film. */
    val positive: Boolean,
    /** Its class in [SpectralLook.halation]. */
    val antihalation: String,
    override val band: IntArray,
    /** Dye density of mid grey, by which the enlarger's light is set. */
    val mid: DoubleArray,
    /** couplers[k][m]: how much the silver of layer k holds back layer m. */
    val couplers: Array<DoubleArray>,
    override val view: ViewingLight,
    override val dyes: Array<DoubleArray>,
    override val base: DoubleArray,
    /** Density of each layer at the nodes of log exposure, [SpectralPack.NODES] of them. */
    val curves: Array<DoubleArray>,
    /** The same measured at push +1, +2, when there are any. */
    val pushed: List<Array<DoubleArray>>,
    /** Colour to exposure of the layers, see [SpectralLook.logExposure]. */
    val exposure: Table,
) : Medium {
    override val dmax = SpectralTables.tops(curves)
    override val viewNodes get() = 33

    /** The densest each layer gets in any of the sets: the print cube must hold them all. */
    val reach = DoubleArray(3) { c -> pushed.fold(dmax[c]) { m, set -> max(m, set[c].max()) } }
}

internal class PaperProfile(
    override val name: String,
    override val band: IntArray,
    override val view: ViewingLight,
    override val viewNodes: Int,
    override val dyes: Array<DoubleArray>,
    override val base: DoubleArray,
    val sensitivity: Array<DoubleArray>,
    /** The curves: for each layer three normal distributions over log exposure. */
    val centers: Array<DoubleArray>,
    val sigmas: Array<DoubleArray>,
    val amplitudes: Array<DoubleArray>,
    /** Cyan, magenta and yellow filters, by the name of the film, that print its grey neutral. */
    val filters: Map<String, DoubleArray>,
) : Medium {
    override val dmax = DoubleArray(3) { amplitudes[it][0] + amplitudes[it][1] + amplitudes[it][2] }
}

/**
 * The measured films and papers: assets/film/spectral.bin, written by android/tools/gen-spectral.mjs from the profiles of
 * spektrafilm (Andrea Volpato, CC BY-SA 4.0). The mockup reads the same bytes in prototype/js/spectral.js, where the
 * format is described.
 */
internal class SpectralPack private constructor(
    val films: Map<String, FilmProfile>,
    val papers: Map<String, PaperProfile>,
    /** Light of the enlarger behind its heat filter. */
    val lamp: DoubleArray,
    /** What its cyan, magenta and yellow filters let through. */
    val dichroics: Array<DoubleArray>,
    /** The largest chroma sRGB holds: 720 hues by 64 lightnesses, one channel. */
    val chroma: Table,
) {
    fun film(name: String): FilmProfile = requireNotNull(films[name]) { "spectral: no film $name" }
    fun paper(name: String): PaperProfile = requireNotNull(papers[name]) { "spectral: no paper $name" }

    companion object {
        const val ASSET = "film/spectral.bin"

        /** 380..780 nm by 5. */
        const val BANDS = 81

        /** Log exposure of the profiles' curves: NODES places from FIRST, STEP apart. */
        const val NODES = 256
        const val FIRST = -3.0
        const val STEP = 7.0 / 255

        /** Throws IllegalArgumentException when the bytes are not a pack of this format. */
        fun read(bytes: ByteArray): SpectralPack = Reader(bytes).pack()
    }

    private class Reader(private val bytes: ByteArray) {
        private val header: Map<String, Any?>
        private val arrays: Map<String, Any?>
        private val start: Int

        init {
            require(bytes.size >= 8 && String(bytes, 0, 4, Charsets.ISO_8859_1) == "DSSP") { "spectral: not a pack" }
            val length = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(4)
            require(length in 0..bytes.size - 8) { "spectral: the header is cut off" }
            header = Json.obj(Json.parse(String(bytes, 8, length, Charsets.ISO_8859_1)))
            require(header["format"] == 1.0) { "spectral: the pack has format ${header["format"]}" }
            arrays = Json.obj(header["arrays"])
            start = (8 + length + 3) / 4 * 4
        }

        fun pack(): SpectralPack {
            val views = Json.obj(header["views"]).mapValues { (name, v) ->
                ViewingLight(rows(Json.obj(v)["matrix"]).flatMap { it.asIterable() }.toDoubleArray(), columns("view $name"))
            }
            val films = Json.obj(header["films"]).mapValues { (name, v) -> film(name, Json.obj(v), views) }
            val papers = Json.obj(header["papers"]).mapValues { (name, v) -> paper(name, Json.obj(v), views) }
            return SpectralPack(films, papers, floats("lamp"), columns("dichroics"), halves("chroma"))
        }

        private fun film(name: String, h: Map<String, Any?>, views: Map<String, ViewingLight>): FilmProfile {
            val sets = Json.arr(h["sets"]).map { columns("$name $it") }
            return FilmProfile(
                name, h["type"] == "positive", h["antihalation"] as String, band(h), numbers(h["mid"]), rows(h["couplers"]),
                views.getValue(h["view"] as String), columns("$name dyes"), floats("$name base"), sets[0], sets.drop(1),
                halves("$name exposure"),
            )
        }

        private fun paper(name: String, h: Map<String, Any?>, views: Map<String, ViewingLight>): PaperProfile {
            val model = Json.obj(h["model"])
            return PaperProfile(
                name, band(h), views.getValue(h["view"] as String), (h["viewNodes"] as? Double)?.toInt() ?: 33,
                columns("$name dyes"), floats("$name base"), columns("$name sensitivity"),
                rows(model["centers"]), rows(model["sigmas"]), rows(model["amplitudes"]),
                Json.obj(h["filters"]).mapValues { numbers(it.value) },
            )
        }

        private fun numbers(v: Any?) = Json.arr(v).map { it as Double }.toDoubleArray()
        private fun rows(v: Any?) = Json.arr(v).map(::numbers).toTypedArray()
        private fun band(h: Map<String, Any?>) = numbers(h["band"]).let { intArrayOf(it[0].toInt(), it[1].toInt()) }

        /** The place, the shape and the count of an array's values, [size] bytes each. */
        private fun find(name: String, type: String, size: Int): Triple<Int, IntArray, Int> {
            val a = Json.obj(arrays[name])
            require(a["type"] == type) { "spectral: $name is ${a["type"]}, not $type" }
            val shape = numbers(a["shape"]).map { it.toInt() }.toIntArray()
            val n = shape.fold(1) { p, q -> p * q }
            val at = start + (a["at"] as Double).toInt()
            require(at >= start && n >= 0 && at + n.toLong() * size <= bytes.size) { "spectral: $name is cut off" }
            return Triple(at, shape, n)
        }

        private fun byte(i: Int) = bytes[i].toInt() and 0xff

        /** float32 whose first bytes come first, then all the second ones, and so on. */
        private fun floats(name: String): DoubleArray {
            val (at, _, n) = find(name, "float", 4)
            return DoubleArray(n) {
                val i = at + it
                Float.fromBits(byte(i) or (byte(i + n) shl 8) or (byte(i + 2 * n) shl 16) or (byte(i + 3 * n) shl 24)).toDouble()
            }
        }

        /** The three columns of a table whose rows are triples. */
        private fun columns(name: String): Array<DoubleArray> {
            val flat = floats(name)
            return Array(3) { c -> DoubleArray(flat.size / 3) { flat[it * 3 + c] } }
        }

        /**
         * Half floats, stored a channel after the other as what a guess from the two values before in the row, 2 a - b,
         * misses by. Three channels get a fourth, 1, as every colour table has.
         */
        private fun halves(name: String): Table {
            val (at, shape, n) = find(name, "half", 2)
            val (height, width, channels) = shape
            val texel = if (channels == 3) 4 else channels
            val bits = ShortArray(height * width * texel) { Half.ONE }
            var o = at
            for (c in 0 until channels) for (y in 0 until height) {
                var one = 0
                var two = 0
                for (x in 0 until width) {
                    val code = byte(o) or (byte(o + n) shl 8)
                    val v = (2 * one - two + if (code and 1 != 0) -(code + 1) / 2 else code / 2) and 0xffff
                    bits[(y * width + x) * texel + c] = v.toShort()
                    two = if (x == 0) v else one
                    one = v
                    o++
                }
            }
            return Table(width, height, 1, texel, bits)
        }
    }
}
