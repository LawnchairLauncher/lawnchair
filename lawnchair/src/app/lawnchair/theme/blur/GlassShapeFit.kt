/*
 * Copyright 2026, Lawnchair
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package app.lawnchair.theme.blur

import android.graphics.Matrix
import android.graphics.Path
import android.graphics.Region
import app.lawnchair.icons.shape.IconCornerShape
import app.lawnchair.icons.shape.IconShape
import app.lawnchair.icons.shape.PathShapeDelegate
import com.android.launcher3.graphics.ShapeDelegate
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Fits the compositor blur to an icon shape.
 *
 * The compositor can only blur rounded rectangles. Shapes whose corners are circular arcs map to
 * one rounded rectangle exactly. Any other shape is covered by several regions that all lie inside
 * it: the largest rounded square that fits, plus thin strips along the edges. The blur never
 * shows outside the shape, and the compositor blurs the window once for all regions.
 */
object GlassShapeFit {

    /** Values per region: left, top, right, bottom, then top-left, top-right, bottom-left and bottom-right radii. */
    const val STRIDE = 8

    private const val SIZE = 200
    private const val HALF = SIZE / 2f
    private const val BANDS = 32
    private const val OUTLINE_SAMPLES = 160

    private val regionCache = HashMap<Any, FloatArray>()
    private val pathCache = HashMap<Any, Path>()

    /**
     * Blur regions for [shape], [STRIDE] values each, as fractions of the icon's box. Radii are
     * fractions of the box size.
     */
    @JvmStatic
    fun regions(shape: ShapeDelegate): FloatArray = synchronized(regionCache) {
        regionCache.getOrPut(shape) { exactRegion(shape) ?: decompose(shape) }
    }

    /** The shape's outline in a 1 x 1 box. Callers must not modify it. */
    @JvmStatic
    fun unitPath(shape: ShapeDelegate): Path = synchronized(pathCache) {
        pathCache.getOrPut(shape) {
            shape.getPath(SIZE.toFloat()).apply {
                transform(Matrix().apply { setScale(1f / SIZE, 1f / SIZE) })
            }
        }
    }

    /** One exact region for shapes made of circular corners, or null. */
    private fun exactRegion(shape: ShapeDelegate): FloatArray? {
        if (shape is ShapeDelegate.RoundedSquare) {
            val r = shape.radiusRatio / 2f
            return floatArrayOf(0f, 0f, 1f, 1f, r, r, r, r)
        }
        val icon = (shape as? PathShapeDelegate)?.iconShape ?: return null
        val corners = when (icon) {
            is IconShape.SystemBased -> icon.findNearestShape()
            is IconShape.CornerBased -> icon
            else -> return null
        }
        val list = listOf(corners.topLeft, corners.topRight, corners.bottomLeft, corners.bottomRight)
        val circular = list.all {
            it.shape is IconCornerShape.Arc && it.shape !is IconCornerShape.Cupertino && it.scale.x == it.scale.y
        }
        if (!circular) return null
        // A corner of scale s spans s * 50 of the 100 unit mask.
        return floatArrayOf(0f, 0f, 1f, 1f) + FloatArray(4) { list[it].scale.x / 2f }
    }

    private fun decompose(shape: ShapeDelegate): FloatArray {
        val region = Region().apply { setPath(shape.getPath(SIZE.toFloat()), Region(0, 0, SIZE, SIZE)) }
        val inside = Array(SIZE) { y -> BooleanArray(SIZE) { x -> region.contains(x, y) } }
        val out = ArrayList<FloatArray>()

        val core = bestCore(inside)
        core?.let { (h, c) ->
            out += floatArrayOf(HALF - h, HALF - h, HALF + h, HALF + h, c, c, c, c)
        }

        val step = SIZE.toFloat() / BANDS
        val rows = (0..BANDS).map { (it * step).roundToInt() }
        // Columns are offset by half a band, so the two staircases interleave on diagonal edges.
        val cols = listOf(0) + (0 until BANDS).map { ((it + 0.5f) * step).roundToInt() } + SIZE
        val strips = ArrayList<FloatArray>()
        addStrips(inside, rows, horizontal = true, core, strips)
        addStrips(inside, cols.distinct(), horizontal = false, core, strips)
        out += mergeStrips(strips)

        val flat = FloatArray(out.size * STRIDE)
        out.forEachIndexed { i, r ->
            for (j in 0 until STRIDE) flat[i * STRIDE + j] = r[j] / SIZE
        }
        return flat
    }

    /** The largest centered rounded square inside the shape, as (half size, corner radius). */
    private fun bestCore(inside: Array<BooleanArray>): Pair<Float, Float>? {
        var best: Pair<Float, Float>? = null
        var bestArea = 0f
        var h = HALF
        while (h >= HALF * 0.3f) {
            var c = 0f
            while (c <= h) {
                val area = 4 * h * h - (4 - PI.toFloat()) * c * c
                if (area > bestArea && outlineInside(inside, h, c)) {
                    best = h to c
                    bestArea = area
                }
                c += 2f
            }
            h -= 2f
        }
        return best
    }

    /** Whether the outline of a centered rounded square lies inside the shape, 1 unit in. */
    private fun outlineInside(inside: Array<BooleanArray>, h: Float, c: Float): Boolean {
        val inner = h - c
        for (i in 0 until OUTLINE_SAMPLES) {
            val a = 2 * PI * i / OUTLINE_SAMPLES
            val dx = cos(a).toFloat()
            val dy = sin(a).toFloat()
            // Point on the rounded square boundary along this direction.
            val t = rayToRoundedSquare(dx, dy, h, c, inner)
            val x = HALF + dx * (t - 1f)
            val y = HALF + dy * (t - 1f)
            val xi = x.roundToInt().coerceIn(0, SIZE - 1)
            val yi = y.roundToInt().coerceIn(0, SIZE - 1)
            if (!inside[yi][xi]) return false
        }
        return true
    }

    private fun rayToRoundedSquare(dx: Float, dy: Float, h: Float, c: Float, inner: Float): Float {
        val ax = kotlin.math.abs(dx)
        val ay = kotlin.math.abs(dy)
        if (ax > 1e-6f) {
            val t = h / ax
            if (ay * t <= inner) return t
        }
        if (ay > 1e-6f) {
            val t = h / ay
            if (ax * t <= inner) return t
        }
        // Corner arc centered at (inner, inner) in the first quadrant.
        val b = ax * inner + ay * inner
        val disc = b * b - 2 * inner * inner + c * c
        return b + kotlin.math.sqrt(maxOf(0f, disc))
    }

    private fun insideCore(core: Pair<Float, Float>?, x: Float, y: Float): Boolean {
        val (h, c) = core ?: return false
        val px = kotlin.math.abs(x - HALF)
        val py = kotlin.math.abs(y - HALF)
        if (px > h || py > h) return false
        val inner = h - c
        if (px <= inner || py <= inner) return true
        val ex = px - inner
        val ey = py - inner
        return ex * ex + ey * ey <= c * c
    }

    /**
     * Adds strips along the shape: for each band, the column (or row) runs that are inside the
     * shape on every line of the band. Strips already covered by the core are skipped.
     */
    private fun addStrips(
        inside: Array<BooleanArray>,
        bounds: List<Int>,
        horizontal: Boolean,
        core: Pair<Float, Float>?,
        out: MutableList<FloatArray>,
    ) {
        for (k in 0 until bounds.size - 1) {
            val a0 = bounds[k]
            val a1 = bounds[k + 1]
            if (a1 <= a0) continue
            var runStart = -1
            for (b in 0..SIZE) {
                val all = b < SIZE && (a0 until a1).all { a ->
                    if (horizontal) inside[a][b] else inside[b][a]
                }
                if (all && runStart < 0) runStart = b
                if (!all && runStart >= 0) {
                    if (b - runStart >= 2) {
                        val r = if (horizontal) {
                            floatArrayOf(runStart.toFloat(), a0.toFloat(), b.toFloat(), a1.toFloat())
                        } else {
                            floatArrayOf(a0.toFloat(), runStart.toFloat(), a1.toFloat(), b.toFloat())
                        }
                        val covered = insideCore(core, r[0], r[1]) && insideCore(core, r[2], r[1]) &&
                            insideCore(core, r[0], r[3]) && insideCore(core, r[2], r[3])
                        if (!covered) out += floatArrayOf(r[0], r[1], r[2], r[3], 0f, 0f, 0f, 0f)
                    }
                    runStart = -1
                }
            }
        }
    }

    /** Joins strips that continue each other with the same extent, to keep the region count low. */
    private fun mergeStrips(strips: List<FloatArray>): List<FloatArray> {
        val merged = ArrayList<FloatArray>()
        val sorted = strips.sortedWith(compareBy({ it[0] }, { it[2] }, { it[1] }))
        for (s in sorted) {
            val last = merged.lastOrNull()
            if (last != null && last[0] == s[0] && last[2] == s[2] && last[3] == s[1]) {
                last[3] = s[3]
                continue
            }
            val lastV = merged.lastOrNull()
            if (lastV != null && lastV[1] == s[1] && lastV[3] == s[3] && lastV[2] == s[0]) {
                lastV[2] = s[2]
                continue
            }
            merged += s.copyOf()
        }
        return merged
    }
}
