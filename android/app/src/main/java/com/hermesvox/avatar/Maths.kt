package com.hermesvox.avatar

import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

// The small vocabulary every form and object is written in. Plain functions on doubles: no Android,
// no allocation beyond the points themselves.

internal const val TAU = PI * 2

/** A point, or any short row of numbers. */
internal fun v(vararg c: Double): DoubleArray = c
internal inline fun vec(f: (Int) -> Double) = doubleArrayOf(f(0), f(1), f(2))
internal inline fun DoubleArray.each(f: (Double) -> Double) = DoubleArray(size) { f(this[it]) }

// Most indexes are worked out from time or a random number, so they arrive as whole doubles.
internal operator fun DoubleArray.get(i: Double): Double = this[i.toInt()]
internal operator fun DoubleArray.set(i: Double, value: Double) { this[i.toInt()] = value }
internal operator fun Array<DoubleArray>.get(i: Double): DoubleArray = this[i.toInt()]
internal operator fun Array<DoubleArray>.set(i: Double, value: DoubleArray) { this[i.toInt()] = value }
internal fun indexIn(a: DoubleArray, value: Double): Double = a.indexOfFirst { it == value }.toDouble()

internal fun clamp(x: Double, a: Double, b: Double) = if (x < a) a else if (x > b) b else x
internal fun lerp(a: Double, b: Double, f: Double) = a + (b - a) * f
internal fun fr(x: Double) = x - floor(x)

/** 0 to 1 with soft ends. */
internal fun ease(x: Double): Double { val q = clamp(x, 0.0, 1.0); return q * q * (3 - 2 * q) }
internal fun smooth(a: Double, b: Double, x: Double) = ease((x - a) / (b - a))

/** A hop: 0 at both ends, 1 in the middle. */
internal fun arc(f: Double) = 4 * f * (1 - f)
internal fun sq(x: Double) = x * x
internal fun ipow(x: Double, n: Int): Double { var r = 1.0; var b = x; var k = n
    while (k > 0) { if (k and 1 == 1) r *= b; b *= b; k = k shr 1 }; return r }
internal fun pow(x: Double, y: Double) = Math.pow(x, y)
internal fun far(a: Double, b: Double) = sqrt(a * a + b * b)
internal fun far(a: Double, b: Double, c: Double) = sqrt(a * a + b * b + c * c)
internal fun len(p: DoubleArray) = far(p[0], p[1], p[2])
internal fun hash(n: Double) = fr(sin(n * 127.1) * 43758.5453)

/** How long ago, on a clock that repeats every [every], [n] passed [at]. */
internal fun gone(n: Double, at: Double, every: Double) = ((n - at) % every + every) % every
internal fun turned(p: DoubleArray, a: Double): DoubleArray {
    val c = kotlin.math.cos(a)
    val s = sin(a)
    return v(p[0] * c + p[2] * s, p[1], -p[0] * s + p[2] * c)
}

/** The short way round from one heading to another. */
internal fun turnOf(a: Double) = ((a + PI) % TAU + TAU) % TAU - PI

/** A looping path through timed points `[second, x, y, z]`. */
internal fun route(every: Double, stops: Array<DoubleArray>) = PathAt { a ->
    val t = (a % every + every) % every
    val n = stops.size
    var i = 0
    while (i < n - 1 && stops[i + 1][0] <= t) i++
    fun time(k: Int) = stops[Math.floorMod(k, n)][0] + Math.floorDiv(k, n) * every
    val p = stops[Math.floorMod(i - 1, n)]
    val q = stops[i]
    val r = stops[(i + 1) % n]
    val s = stops[(i + 2) % n]
    val t0 = time(i - 1); val t1 = time(i); val t2 = time(i + 1); val t3 = time(i + 2)
    val h = t2 - t1
    val f = (t - t1) / h
    val f2 = f * f
    val f3 = f2 * f
    vec { j ->
        val m = (r[j + 1] - p[j + 1]) / (t2 - t0) * h
        val w = (s[j + 1] - q[j + 1]) / (t3 - t1) * h
        (2 * f3 - 3 * f2 + 1) * q[j + 1] + (f3 - 2 * f2 + f) * m + (3 * f2 - 2 * f3) * r[j + 1] + (f3 - f2) * w
    }
}

/** A table of `[at, value]` read with soft steps between its rows. */
internal class Curve(private vararg val t: DoubleArray) {
    operator fun invoke(s: Double): Double {
        for (i in 1 until t.size) if (s <= t[i][0]) {
            val a = t[i - 1]
            val b = t[i]
            return lerp(a[1], b[1], ease((s - a[0]) / (b[0] - a[0])))
        }
        return t[t.size - 1][1]
    }
}

/** A profile for [Kit.turn] through straight pieces. */
internal fun profile(pts: Array<DoubleArray>) = PathAt { q0 ->
    val q = clamp(q0, 0.0, 0.9999) * (pts.size - 1)
    val i = q.toInt()
    v(lerp(pts[i][0], pts[i + 1][0], q - i), lerp(pts[i][1], pts[i + 1][1], q - i))
}
