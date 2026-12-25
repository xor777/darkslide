package app.darkslide.film

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Sizes, placement and tiles: pure arithmetic shared by the screen and the export. */
internal object Tiles {
    /** The web engine's export tile. */
    const val TILE = 1024

    /** One tile of an output of outW x outH pixels: [x, y] is its top-left corner in the output. */
    data class Tile(val x: Int, val y: Int, val w: Int, val h: Int)

    /**
     * The size of an export: the source's own, reduced so that the long edge is at most [maxEdge]
     * (0: no limit) and at most [limit]; never enlarged, never below 1. Returns [width, height].
     */
    fun exportSize(srcW: Int, srcH: Int, maxEdge: Int, limit: Int): IntArray {
        val long = max(srcW, srcH)
        var edge = long
        if (maxEdge > 0) edge = min(edge, maxEdge)
        edge = min(edge, limit)
        if (edge >= long) return intArrayOf(srcW, srcH)
        val k = edge.toDouble() / long
        return intArrayOf(max(1, (srcW * k).roundToInt()), max(1, (srcH * k).roundToInt()))
    }

    /** The tiles of an output, row by row from the top, each at most [tile] along an edge. */
    fun tiles(outW: Int, outH: Int, tile: Int = TILE): List<Tile> {
        require(outW > 0 && outH > 0 && tile > 0)
        val out = ArrayList<Tile>()
        var y = 0
        while (y < outH) {
            val h = min(tile, outH - y)
            var x = 0
            while (x < outW) {
                val w = min(tile, outW - x)
                out.add(Tile(x, y, w, h))
                x += w
            }
            y += h
        }
        return out
    }

    /** A sheet of thumbnails: cells of [step] px, [cols] x [rows] of them at most. */
    data class Sheet(val step: Int, val cols: Int, val rows: Int)

    /** The sheet for [count] thumbnails (drawThumbs in engine.js): as square as the list allows, cells on even pixels. */
    fun sheet(count: Int, size: Int, edge: Int, limit: Int): Sheet {
        val step = min(edge, size + (size and 1))
        val most = max(1, limit / step)
        val cols = min(most, ceil(kotlin.math.sqrt(count.toDouble())).toInt())
        val rows = min(most, ceil(count / cols.toDouble()).toInt())
        return Sheet(step, cols, rows)
    }

    fun tileCount(outW: Int, outH: Int, tile: Int = TILE): Int =
        ceil(outW / tile.toDouble()).toInt() * ceil(outH / tile.toDouble()).toInt()
}
