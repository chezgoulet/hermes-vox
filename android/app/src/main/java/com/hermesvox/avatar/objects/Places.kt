package com.hermesvox.avatar.objects

import com.hermesvox.avatar.*
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

// Landmarks that an object, the avatar's path and its hands all have to agree on.

/** Nine places on the globe. */
internal val PLACES = Array(9) { i ->
    val y = 0.75 - i * 0.18
    val t = i * 2.4
    v(cos(t) * sqrt(1 - y * y), y, sin(t) * sqrt(1 - y * y))
}

/** What the radar finds. */
internal val BLIPS = arrayOf(v(-0.45, 0.3, 0.35), v(0.5, 0.2, 0.3), v(0.1, 0.42, -0.55), v(-0.62, 0.16, -0.3), v(0.68, 0.36, -0.25))

/** The stars of the constellation, and which ones are joined: each to its three nearest. */
internal val STARS = arrayOf(
    v(0.0, 0.05, 0.0), v(0.62, 0.42, 0.35), v(-0.55, 0.5, 0.3), v(0.9, -0.18, -0.2), v(-0.86, -0.05, -0.35), v(0.35, -0.68, 0.32),
    v(-0.42, -0.6, 0.28), v(0.12, 0.9, -0.25), v(-0.25, 0.3, -0.8), v(0.42, -0.1, 0.82), v(-0.7, -0.5, -0.62), v(0.5, 0.55, -0.66),
)
internal val LINKS: Array<DoubleArray> = ArrayList<DoubleArray>().also { out ->
    STARS.forEachIndexed { i, a ->
        STARS.indices.sortedBy { j -> far(a[0] - STARS[j][0], a[1] - STARS[j][1], a[2] - STARS[j][2]) }.subList(1, 4)
            .forEach { j -> if (out.none { it[0].toInt() == j && it[1].toInt() == i }) out += v(i.toDouble(), j.toDouble()) }
    }
}.toTypedArray()

/** The order the stars are visited in, and the days the calendar stops at. */
internal val STAR_ORDER = v(0.0, 9.0, 1.0, 11.0, 7.0, 2.0, 4.0, 10.0, 6.0, 5.0)
internal val DAYS = v(0.0, 2.0, 9.0, 11.0, 5.0, 13.0, 19.0, 18.0, 18.0, 18.0)

/** The map: its hills, the way through them, and the pin at the end. */
internal fun hill(x: Double, z: Double) = 0.36 * kotlin.math.exp(-(sq(x + 0.45) + sq(z + 0.35)) * 5) +
    0.26 * kotlin.math.exp(-(sq(x - 0.5) + sq(z + 0.15)) * 7) + 0.05 * sin(x * 5 + 1) * sin(z * 4) - 0.1
internal val TRAIL = Array(24) { i ->
    val q = i / 23.0
    val x = -0.85 + q * 1.15
    val z = 0.62 - q * 0.5 + 0.22 * sin(q * 7)
    v(x, hill(x, z) + 0.03, z)
}
internal val PIN = TRAIL[23]

/** How far the terminal has typed: overall, the line, the way along it, and the carriage return. */
internal class Typing {
    @JvmField var p = 0.0
    @JvmField var r = 0.0
    @JvmField var f = 0.0
    @JvmField var c = 0.0
    @JvmField var back = 0.0
    private var at = Double.NaN

    fun read(t: Double): Typing {
        if (t == at) return this   // every particle of a frame asks the same question
        at = t
        p = t * 1.15 % 11
        r = min(7.0, floor(p))
        f = p - r
        c = min(1.0, f / 0.7) * (8 + floor(hash(r + 3) * 24)) / 32
        back = ease((f - 0.7) / 0.3)
        return this
    }
}

internal fun lineOnPage(r: Double) = 0.5 - r * 0.2

/** Where the pen is: overall, the line, its place, where the ink ends, and how far it is lifted. */
internal class Pen {
    @JvmField var p = 0.0
    @JvmField var r = 0.0
    @JvmField var x = 0.0
    @JvmField var y = 0.0
    @JvmField var ink = 0.0
    @JvmField var up = 0.0
    private var at = Double.NaN

    fun read(t: Double): Pen {
        if (t == at) return this
        at = t
        p = t * 0.6 % 7.2
        r = min(5.0, floor(p))
        val f = p - r
        val wide = 1.24 * (0.72 + 0.28 * hash(r + 2))
        val b = ease((f - 0.8) / 0.2)
        ink = -0.62 + min(1.0, f / 0.8) * wide
        if (p < 6) {
            x = lerp(ink, -0.62, b)
            y = lerp(lineOnPage(r), lineOnPage(min(5.0, r + 1)), b)
            up = sin(b * PI) * 0.14
        } else {
            val q = (p - 6) / 1.2
            x = -0.62 + 0.92 * sin(q * PI)
            y = lerp(lineOnPage(5.0), lineOnPage(0.0), ease(q))
            up = 0.25 * sin(PI * q)
        }
        return this
    }
}

/** One corner of the tesseract at [t]: turned through four dimensions, then seen from the fourth. */
internal fun corner(i: Int, t: Double): DoubleArray {
    val p = DoubleArray(4) { (i shr it and 1) * 2.0 - 1 }
    fun turn(a: Int, b: Int, by: Double) {
        val c = cos(by)
        val s = sin(by)
        val x = p[a]
        p[a] = x * c - p[b] * s
        p[b] = x * s + p[b] * c
    }
    turn(0, 3, t * 0.45)
    turn(1, 2, t * 0.3)
    turn(0, 1, t * 0.2)
    val k = 1.12 / (2.6 - p[3])
    return v(p[0] * k, p[1] * k, p[2] * k)
}

/** A cog wheel. Group [g] is what turns it. */
internal fun cog(k: Kit, pt: Particle, w: Double, cx: Double, cy: Double, size: Double, teeth: Double, g: Int, col: Double) {
    fun rim(t: Double) = size * (1 + 0.16 * clamp(sin(t * teeth) * 3, -1.0, 1.0))
    k.add(w * 0.42, lit = 1.15, g = g, col = col, occ = 0.12) { a, b, _, _ ->
        val t = a * TAU
        val r = rim(t)
        pt.x = cx + cos(t) * r
        pt.y = cy + sin(t) * r
        pt.z = (if (b < 0.25) -1.0 else if (b > 0.75) 1.0 else b * 4 - 2) * 0.1
        pt.nx = cos(t)
        pt.ny = sin(t)
    }
    k.add(w * 0.38, g = g, col = col * 0.6) { a, b, _, _ ->
        val t = a * TAU
        val r = lerp(size * 0.38, rim(t), sqrt(b))
        val h = fr(t / TAU * 5)
        val hole = h > 0.18 && h < 0.82 && r > size * 0.48 && r < size * 0.76
        pt.x = cx + cos(t) * r
        pt.y = cy + sin(t) * r
        pt.z = 0.1
        pt.nz = 1.0
        pt.lit = if (hole) 0.0 else 0.6
        pt.occ = if (hole) 0.0 else 0.2
    }
    k.add(w * 0.2, lit = 1.2, g = g, col = col) { a, b, _, _ ->
        val t = a * TAU
        pt.x = cx + cos(t) * size * 0.36
        pt.y = cy + sin(t) * size * 0.36
        pt.z = (b * 2 - 1) * 0.13
        pt.nx = cos(t)
        pt.ny = sin(t)
    }
}
