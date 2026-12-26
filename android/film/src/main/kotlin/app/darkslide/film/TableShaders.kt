package app.darkslide.film

import kotlin.math.min

/**
 * How the texture filter of a GPU treats the place between two texels of a table, and what the shaders do about it. A GPU
 * knows only so many places there. One that takes the nearest errs to both sides; one that cuts the rest off reads half a
 * step too little on average, and half a step added beforehand gives what the other reads.
 */
internal class TableFilter(
    /** How many places it knows. */
    val steps: Int,
    /** What the shaders add to a place, in texels. */
    val shift: Double,
    /** For tests: the shaders cut the rest off themselves, before the GPU sees the place. */
    val forced: Boolean = false,
    /** What was found, for info(). */
    val note: String = "",
) {
    /** For tests, see build() of the renderer. */
    enum class Force(val option: String) { CUT("cut"), CUT_NOT_SHIFTED("cut, not shifted") }

    /** What came back from flat tables or from cubes. [steps] is 0 when the GPU knows more of them than a half float tells apart. */
    class Ramp(val steps: Int, val cuts: Boolean, val failed: Boolean = false) {
        override fun toString() = if (failed) "unreadable" else if (steps == 0) "fine" else "$steps ${if (cuts) "cut" else "rounded"}"
    }

    companion object {
        /** The places FS_FILTER reads: from the middle of a texel that holds 0 to the middle of one that holds 1. */
        const val PLACES = 4096

        /**
         * [read] is what the filter gave at each of them (filterOf in engine.js). When that is no ramp from 0 to 1, or one of
         * fewer than 16 steps, the least a GPU may have, the reading is at fault and says nothing about the filter: taken at
         * its word, a target that stays black would be a filter of one step that cuts, and every table would be read half a
         * texel off.
         */
        fun ramp(read: FloatArray): Ramp {
            var least = 1.0
            var miss = 0.0
            for (i in 0 until PLACES) {
                val v = read[i].toDouble()
                val step = if (i > 0) v - read[i - 1] else 0.0
                if (step > 0) least = min(least, step)
                miss += (v - (i + 0.5) / PLACES) / PLACES
            }
            val steps = LookMaths.jsRound(1 / least).toInt()
            return when {
                !(read[0] < 1f / 16 && read[PLACES - 1] > 15f / 16) || steps < 16 -> Ramp(0, false, failed = true)
                steps > 1024 -> Ramp(0, false)
                else -> Ramp(steps, miss * steps < -0.25)
            }
        }

        /**
         * What follows for the shaders. Flat tables and cubes have never been seen to differ; should they, the shift is right
         * for the cubes, whose steps are the coarse ones. Where nothing could be measured there is none: at worst the tables
         * are then read half a step off.
         */
        fun of(flat: Ramp, cube: Ramp): TableFilter {
            val known = if (cube.failed) flat else cube
            return TableFilter(known.steps.takeIf { it > 0 } ?: 256, if (known.cuts) 0.5 / known.steps else 0.0, note = "flat $flat, cube $cube")
        }

        fun of(force: Force) = TableFilter(256, if (force == Force.CUT) 0.5 / 256 else 0.0, forced = true, note = "forced to cut")
    }
}

/** The texts of the shaders for films from measured profiles, put together (tableParts in engine.js). */
internal object TableShaders {
    /**
     * The constants of GLSL_TABLES, GLSL_KNEE and FS_DEVELOP_TABLES, one to a line; they stand behind GLSL_HEAD and the
     * defines and in front of everything else. Sizes and axes of the tables come from the mockup, like the shaders; the unit
     * tests hold them against those that [SpectralTables] builds by.
     */
    fun constants(shaders: ShaderSources, filter: TableFilter): String =
        shaders["TABLE_CONSTANTS"] + "const float FILTER_STEPS = ${filter.steps.toDouble()};\nconst float FILTER_SHIFT = ${filter.shift};\n"

    private fun head(shaders: ShaderSources, rgba8: Boolean, filter: TableFilter) =
        shaders["GLSL_HEAD"] + (if (rgba8) "#define GLOW_RGBA8\n" else "") + (if (filter.forced) "#define FILTER_CUT_HERE\n" else "") +
            constants(shaders, filter) + shaders["GLSL_HASH"] + shaders["GLSL_GLOW_CODEC"] + shaders["GLSL_SCENE"] + shaders["GLSL_TABLES"]

    fun develop(shaders: ShaderSources, rgba8: Boolean, filter: TableFilter) =
        head(shaders, rgba8, filter) + shaders["GLSL_KNEE"] + shaders["FS_DEVELOP_TABLES"]

    /** The glow source in the exposures of a film's layers; for half-float targets only. */
    fun glowSource(shaders: ShaderSources, filter: TableFilter) =
        head(shaders, false, filter) + "#define GLOW_LAYERS\n" + shaders["FS_GLOW_SOURCE"]

    /** Writes what the filter gives at [TableFilter.PLACES] places. */
    fun probe(shaders: ShaderSources, cube: Boolean) = shaders["GLSL_HEAD"] + (if (cube) "#define CUBE\n" else "") + shaders["FS_FILTER"]
}
