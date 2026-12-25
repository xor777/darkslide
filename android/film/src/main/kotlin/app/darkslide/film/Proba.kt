package app.darkslide.film

import android.graphics.Rect
import android.graphics.RectF
import kotlin.math.max
import kotlin.math.min

/**
 * Where the five pictures of the test strip «Проба» lie (js/proba.js), in pixels of the
 * SurfaceView. The pictures themselves come from FilmEngine.renderView.
 */
object Proba {
    const val COUNT = 5

    /**
     * Five upright bands of the visible photo with a line of the field (one CSS px) between them:
     * [image] is engine.imageRect(), [free] the free rect of the stage. Empty when too little is visible.
     */
    fun bands(image: RectF, free: RectF, density: Float): List<Rect> =
        bandEdges(
            doubleArrayOf(image.left.toDouble(), image.top.toDouble(), image.right.toDouble(), image.bottom.toDouble()),
            doubleArrayOf(free.left.toDouble(), free.top.toDouble(), free.right.toDouble(), free.bottom.toDouble()),
            density.toDouble(),
        ).map { Rect(it[0], it[1], it[2], it[3]) }

    /**
     * «Виньетка» shows only on a whole frame: the paddings that fit five small whole prints side by
     * side into [free]; use each as ViewPart(padding = ...) with no rect. The tile of a print
     * reaches from padding.left to the view's width minus padding.right.
     */
    fun prints(viewW: Int, viewH: Int, free: RectF, density: Float): List<Padding> =
        printPaddings(viewW, viewH, floatArrayOf(free.left, free.top, free.right, free.bottom), density)

    /** [left, top, right, bottom] of each band. */
    internal fun bandEdges(image: DoubleArray, free: DoubleArray, density: Double): List<IntArray> {
        fun r(v: Double) = LookMaths.jsRound(v).toInt()
        val x0 = r(max(image[0], free[0]))
        val y0 = r(max(image[1], free[1]))
        val x1 = min(r(image[2]), r(free[2]))
        val y1 = min(r(image[3]), r(free[3]))
        if (x1 - x0 < 10 * density || y1 - y0 < 2 * density) return emptyList()
        val g = max(1, r(density))
        val span = x1 - x0 + g
        return List(COUNT) { i ->
            intArrayOf(x0 + r(i * span / 5.0), y0, x0 + r((i + 1) * span / 5.0) - g, y1)
        }
    }

    internal fun printPaddings(viewW: Int, viewH: Int, free: FloatArray, density: Float): List<Padding> {
        val gap = 6 * density
        val edge = 8 * density
        val caption = (24 + 6) * density
        val tile = (free[2] - free[0] - 2 * edge - 4 * gap) / COUNT
        if (tile < 1) return emptyList()
        return List(COUNT) { i ->
            val left = free[0] + edge + i * (tile + gap)
            Padding(top = free[1] + edge, right = viewW - left - tile, bottom = viewH - free[3] + edge + caption, left = left)
        }
    }
}
