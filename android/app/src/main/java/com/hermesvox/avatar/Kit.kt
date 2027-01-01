package com.hermesvox.avatar

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Places one particle of a part, from four random numbers between 0 and 1. */
fun interface Place { fun place(a: Double, b: Double, c: Double, d: Double) }

/**
 * The part builder an object is made with. Each call adds a part; its first number is that part's
 * share of the particles. The options all mean what they mean on [Particle]; `fuzz` scatters.
 */
class Kit(private val pt: Particle) {
    private class Part(val to: Double, val lit: Double, val col: Double, val deep: Double, val size: Double,
        val occ: Double, val g: Int, val fuzz: Double, val place: Place)

    private val parts = ArrayList<Part>()
    private var sum = 0.0

    fun add(w: Double, lit: Double = 0.9, col: Double = 0.0, deep: Double = 0.0, size: Double = 0.8,
        occ: Double = 0.0, g: Int = 0, fuzz: Double = 0.0, place: Place) {
        sum += w
        parts += Part(sum, lit, col, deep, size, occ, g, fuzz, place)
    }

    /** A thin line through [pts], evenly spread. */
    fun line(w: Double, pts: Array<DoubleArray>, lit: Double = 0.9, col: Double = 0.0, size: Double = 0.8,
        g: Int = 0, fuzz: Double = 0.006) {
        val along = DoubleArray(pts.size - 1)
        var n = 0.0
        for (i in 1 until pts.size) {
            n += far(pts[i][0] - pts[i - 1][0], pts[i][1] - pts[i - 1][1], pts[i][2] - pts[i - 1][2])
            along[i - 1] = n
        }
        add(w, lit = lit, col = col, size = size, g = g, fuzz = fuzz) { a, b, _, _ ->
            val d = a * n
            var i = 0
            while (along[i] < d && i < along.size - 1) i++
            val s = if (i > 0) along[i - 1] else 0.0
            val f = (d - s) / (along[i] - s).let { if (it == 0.0) 1.0 else it }
            pt.x = lerp(pts[i][0], pts[i + 1][0], f)
            pt.y = lerp(pts[i][1], pts[i + 1][1], f)
            pt.z = lerp(pts[i][2], pts[i + 1][2], f)
            pt.u = a
            pt.v = b
        }
    }

    /** A flat sheet around [c], spanned by [p] and [q]. */
    fun plate(w: Double, c: DoubleArray, p: DoubleArray, q: DoubleArray, lit: Double = 0.5, col: Double = 0.0,
        deep: Double = 0.0, size: Double = 0.8, occ: Double = 0.14, g: Int = 0) {
        val nx = p[1] * q[2] - p[2] * q[1]
        val ny = p[2] * q[0] - p[0] * q[2]
        val nz = p[0] * q[1] - p[1] * q[0]
        val l = far(nx, ny, nz)
        add(w, lit = lit, col = col, deep = deep, size = size, occ = occ, g = g) { a, b, _, _ ->
            val s = a * 2 - 1
            val t = b * 2 - 1
            pt.x = c[0] + p[0] * s + q[0] * t
            pt.y = c[1] + p[1] * s + q[1] * t
            pt.z = c[2] + p[2] * s + q[2] * t
            pt.nx = nx / l
            pt.ny = ny / l
            pt.nz = nz / l
            pt.u = a
            pt.v = b
        }
    }

    private fun around(c: DoubleArray, axis: Char, p: Double, q: Double) {
        pt.x = c[0] + if (axis == 'x') 0.0 else p
        pt.y = c[1] + when (axis) { 'y' -> 0.0; 'x' -> p; else -> q }
        pt.z = c[2] + if (axis == 'z') 0.0 else q
    }

    fun ring(w: Double, c: DoubleArray, r: Double, axis: Char, lit: Double = 0.9, col: Double = 0.0,
        size: Double = 0.8, occ: Double = 0.0, g: Int = 0, fuzz: Double = 0.006) =
        add(w, lit = lit, col = col, size = size, occ = occ, g = g, fuzz = fuzz) { a, b, _, _ ->
            val t = a * TAU
            around(c, axis, cos(t) * r, sin(t) * r)
            pt.u = a
            pt.v = b
        }

    fun disc(w: Double, c: DoubleArray, r: Double, axis: Char, lit: Double = 0.5, col: Double = 0.0,
        deep: Double = 0.0, occ: Double = 0.12, g: Int = 0) =
        add(w, lit = lit, col = col, deep = deep, occ = occ, g = g) { a, b, _, _ ->
            val t = a * TAU
            val d = sqrt(b) * r
            around(c, axis, cos(t) * d, sin(t) * d)
            pt.nx = if (axis == 'x') 1.0 else 0.0
            pt.ny = if (axis == 'y') 1.0 else 0.0
            pt.nz = if (axis == 'z') 1.0 else 0.0
            pt.u = a
            pt.v = b
        }

    fun ball(w: Double, c: DoubleArray, r: Double, lit: Double = 1.0, col: Double = 0.0, size: Double = 0.8,
        occ: Double = 0.2, g: Int = 0) =
        add(w, lit = lit, col = col, size = size, occ = occ, g = g) { a, b, _, _ ->
            pt.orb(a, b)
            pt.x = c[0] + pt.nx * r
            pt.y = c[1] + pt.ny * r
            pt.z = c[2] + pt.nz * r
            pt.u = a
            pt.v = b
        }

    /** A turned shape, like a pot on a wheel: [profile] gives radius and height from 0 to 1. */
    fun turn(w: Double, lit: Double = 0.7, col: Double = 0.0, deep: Double = 0.0, occ: Double = 0.12, g: Int = 0,
        size: Double = 0.8, profile: PathAt) =
        add(w, lit = lit, col = col, deep = deep, size = size, occ = occ, g = g) { a, b, _, _ ->
            val t = a * TAU
            val (r, y) = profile(b)
            val (r2, y2) = profile(b + 0.01)
            val m = far(r2 - r, y2 - y).let { if (it == 0.0) 1.0 else it }
            pt.x = cos(t) * r
            pt.y = y
            pt.z = sin(t) * r
            pt.nx = cos(t) * (y2 - y) / m
            pt.nz = sin(t) * (y2 - y) / m
            pt.ny = -(r2 - r) / m
            pt.u = a
            pt.v = b
        }

    /** The twelve edges of a box around [c], with half-sizes [h]. */
    fun box(w: Double, c: DoubleArray, h: DoubleArray, lit: Double = 1.0, col: Double = 0.0, g: Int = 0) {
        val (x, y, z) = h
        val from = ArrayList<DoubleArray>()
        val to = ArrayList<DoubleArray>()
        for (s in SIDES) for (t in SIDES) {
            from += v(-x, s * y, t * z); to += v(x, s * y, t * z)
            from += v(s * x, -y, t * z); to += v(s * x, y, t * z)
            from += v(s * x, t * y, -z); to += v(s * x, t * y, z)
        }
        val long = DoubleArray(12) { len(v(from[it][0] - to[it][0], from[it][1] - to[it][1], from[it][2] - to[it][2])) }
        val n = long.sum()
        add(w, lit = lit, col = col, g = g, fuzz = 0.007) { a, b, _, _ ->
            var d = a * n
            var i = 0
            while (d > long[i] && i < 11) d -= long[i++]
            val f = d / long[i]
            pt.x = c[0] + lerp(from[i][0], to[i][0], f)
            pt.y = c[1] + lerp(from[i][1], to[i][1], f)
            pt.z = c[2] + lerp(from[i][2], to[i][2], f)
            pt.u = a
            pt.v = b
        }
    }

    /** Give every particle its place. [ids] holds five random numbers a particle. */
    internal fun bake(n: Int, ids: DoubleArray): Baked {
        val out = Baked(n)
        for (i in 0 until n) {
            val r = i * 5
            val w = ids[r] * sum
            var j = 0
            while (j < parts.size - 1 && parts[j].to < w) j++
            val o = parts[j]
            pt.x = 0.0; pt.y = 0.0; pt.z = 0.0; pt.nx = 0.0; pt.ny = 0.0; pt.nz = 0.0; pt.u = 0.0; pt.v = 0.0
            pt.lit = o.lit; pt.col = o.col; pt.deep = o.deep; pt.size = o.size; pt.occ = o.occ; pt.g = o.g
            o.place.place(ids[r + 1], ids[r + 2], ids[r + 3], ids[r + 4])
            pt.x += (ids[r + 3] - 0.5) * 2 * o.fuzz
            pt.y += (ids[r + 4] - 0.5) * 2 * o.fuzz
            pt.z += (fr(ids[r + 3] * 31) - 0.5) * 2 * o.fuzz
            out.keep(i, pt)
        }
        return out
    }

    private companion object { val SIDES = doubleArrayOf(-1.0, 1.0) }
}

/** An object with every particle in place, before its parts move. */
internal class Baked(n: Int) {
    private val f = FloatArray(n * 12)
    private val g = ByteArray(n)

    fun keep(i: Int, p: Particle) {
        val o = i * 12
        f[o] = p.x.toFloat(); f[o + 1] = p.y.toFloat(); f[o + 2] = p.z.toFloat()
        f[o + 3] = p.nx.toFloat(); f[o + 4] = p.ny.toFloat(); f[o + 5] = p.nz.toFloat()
        f[o + 6] = p.lit.toFloat(); f[o + 7] = p.col.toFloat(); f[o + 8] = p.deep.toFloat()
        f[o + 9] = p.size.toFloat() ; f[o + 10] = p.u.toFloat(); f[o + 11] = p.v.toFloat()
        occ[i] = p.occ.toFloat(); g[i] = p.g.toByte()
    }

    private val occ = FloatArray(n)

    fun load(i: Int, p: Particle) {
        val o = i * 12
        p.x = f[o].toDouble(); p.y = f[o + 1].toDouble(); p.z = f[o + 2].toDouble()
        p.nx = f[o + 3].toDouble(); p.ny = f[o + 4].toDouble(); p.nz = f[o + 5].toDouble()
        p.lit = f[o + 6].toDouble(); p.col = f[o + 7].toDouble(); p.deep = f[o + 8].toDouble()
        p.size = f[o + 9].toDouble(); p.u = f[o + 10].toDouble(); p.v = f[o + 11].toDouble()
        p.occ = occ[i].toDouble(); p.g = g[i].toInt()
    }
}
