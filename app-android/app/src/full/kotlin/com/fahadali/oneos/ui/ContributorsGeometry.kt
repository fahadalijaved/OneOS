package com.fahadali.oneos.ui

import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * The maths of the Contributors bubbles (0.5.57), apart from the View so it can be tested without a device:
 * a hex spiral (the first person in the middle, then rings of 6, 12, 18 ...), the fisheye scale by distance
 * from the visible centre, and the hit test.
 */
internal object ContributorsGeometry {
    /** Smallest bubble scale, at and beyond the edge of the visible area. */
    const val MIN_SCALE = 0.62f

    /** Lowest opacity, at and beyond the edge. */
    const val MIN_ALPHA = 0.35f

    /** The middle bubble is drawn this much larger than the others at the centre. */
    const val CENTER_BOOST = 1.25f

    private val DIRECTIONS = arrayOf(1 to 0, 1 to -1, 0 to -1, -1 to 0, -1 to 1, 0 to 1)

    /** Axial hex coordinates (q, r) of the first [count] cells of the spiral around (0, 0). */
    fun spiral(count: Int): List<Pair<Int, Int>> {
        val cells = ArrayList<Pair<Int, Int>>(count)
        if (count <= 0) return cells
        cells += 0 to 0
        var ring = 1
        while (cells.size < count) {
            var q = DIRECTIONS[4].first * ring
            var r = DIRECTIONS[4].second * ring
            for (side in 0 until 6) {
                for (step in 0 until ring) {
                    if (cells.size < count) cells += q to r
                    q += DIRECTIONS[side].first
                    r += DIRECTIONS[side].second
                }
            }
            ring++
        }
        return cells
    }

    /** Pixel x of a pointy-top hex cell, [spacing] being the distance between neighbouring centres. */
    fun cellX(q: Int, r: Int, spacing: Float): Float = spacing * (q + r / 2f)

    fun cellY(r: Int, spacing: Float): Float = spacing * (SQRT3 / 2f) * r

    val SQRT3 = sqrt(3f)

    /** Smooth 0 to 1 between [e0] and [e1]. */
    fun smoothstep(e0: Float, e1: Float, x: Float): Float {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /** Fisheye scale: 1 at the centre, [MIN_SCALE] from [radius] outward, eased in between. */
    fun scaleAt(distance: Float, radius: Float): Float {
        if (radius <= 0f) return 1f
        val t = (distance / radius).coerceIn(0f, 1f)
        return MIN_SCALE + (1f - MIN_SCALE) * (1f - smoothstep(0f, 1f, t))
    }

    /** Opacity: full near the middle, fading a little toward the edge. */
    fun alphaAt(distance: Float, radius: Float): Float {
        if (radius <= 0f) return 1f
        return 1f - (1f - MIN_ALPHA) * smoothstep(0.55f, 1.15f, distance / radius)
    }

    /** True when (x, y) is inside the circle at (cx, cy) with [r]. */
    fun hit(x: Float, y: Float, cx: Float, cy: Float, r: Float): Boolean = hypot(x - cx, y - cy) <= r
}
