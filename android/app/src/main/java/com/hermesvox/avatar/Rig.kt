package com.hermesvox.avatar

import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The posed skeleton of a form, and the tools a form poses it with. Every point of every curve has
 * a place and three directions: side, up and forward. That is twelve numbers, in [v].
 */
class Rig(form: AvatarForm) {
    val curves: IntArray = form.curves

    /** The first point of each curve. */
    val start = IntArray(curves.size)
    val points: Int

    init {
        var n = 0
        for (k in curves.indices) { start[k] = n; n += curves[k] }
        points = n
    }

    @JvmField internal val v = FloatArray(points * 12)

    /** What [at] read. */
    @JvmField val b = DoubleArray(12)

    /** Place point [i], looking along `t`, with `u` roughly up. */
    fun put(i: Int, px: Double, py: Double, pz: Double, tx: Double, ty: Double, tz: Double, ux: Double, uy: Double, uz: Double) {
        var n = 1 / sqrt(tx * tx + ty * ty + tz * tz).orOne()
        val fx = tx * n
        val fy = ty * n
        val fz = tz * n
        var sx = fy * uz - fz * uy
        var sy = fz * ux - fx * uz
        var sz = fx * uy - fy * ux
        n = 1 / sqrt(sx * sx + sy * sy + sz * sz).orOne()
        sx *= n
        sy *= n
        sz *= n
        val o = i * 12
        v[o] = px.toFloat(); v[o + 1] = py.toFloat(); v[o + 2] = pz.toFloat()
        v[o + 3] = sx.toFloat(); v[o + 4] = sy.toFloat(); v[o + 5] = sz.toFloat()
        v[o + 6] = (sy * fz - sz * fy).toFloat(); v[o + 7] = (sz * fx - sx * fz).toFloat(); v[o + 8] = (sx * fy - sy * fx).toFloat()
        v[o + 9] = fx.toFloat(); v[o + 10] = fy.toFloat(); v[o + 11] = fz.toFloat()
    }

    /** Read the spine at [s], 0 to 1, into [b]. */
    fun at(s: Double) {
        val g = s * (curves[0] - 1)
        val i = min(curves[0] - 2, g.toInt())
        val f = g - i
        for (k in 0 until 12) b[k] = lerp(v[i * 12 + k].toDouble(), v[i * 12 + 12 + k].toDouble(), f)
    }

    /** Slide the whole spine so that the point at [s] is the middle. Do this before adding limbs. */
    fun centreOn(s: Double) {
        at(s)
        for (i in 0 until curves[0]) for (k in 0 until 3) v[i * 12 + k] = (v[i * 12 + k] - b[k]).toFloat()
    }

    private fun trail(a: DoubleArray, s: Double): Double {
        if (s < 0.16) return 0.0
        val g = clamp((s - 0.16) / 0.12, 0.0, 6.999)
        return lerp(a[g.toInt()], a[g.toInt() + 1], g - g.toInt())
    }

    /** The sideways bend at [s] from everything the engine asks for: head, trail, tail, wag. */
    fun bendYaw(p: Pose, s: Double): Double {
        val tail = smooth(0.42, 1.0, s)
        return p.headYaw * (1 - smooth(0.08, 0.3, s)) + trail(p.trailYaw, s) + p.tailCurl * tail +
            p.wag * tail * 0.75 * sin(p.clock * 9.5 - s * 5)
    }

    /** The same, up and down. */
    fun bendPitch(p: Pose, s: Double) =
        p.headPitch * (1 - smooth(0.08, 0.3, s)) + trail(p.trailPitch, s) + p.tailLift * smooth(0.42, 1.0, s)

    /**
     * Let limb [l] reach for what the engine points it at, as far as [far] allows: from shoulder [a],
     * by elbow [e], to hand [h]. [side] points out of the body and [up] up.
     */
    fun reach(p: Pose, l: Int, a: DoubleArray, e: DoubleArray, h: DoubleArray, side: DoubleArray, up: DoubleArray, far: Double = 0.62) {
        val o = l * 4
        val w = p.hand[o + 3]
        if (w < 0.01) return
        val q = far(p.hand[o] - a[0], p.hand[o + 1] - a[1], p.hand[o + 2] - a[2]) + 1e-4
        val long = min(q, far)
        for (j in 0 until 3) {
            val g = a[j] + (p.hand[o + j] - a[j]) / q * long
            h[j] = lerp(h[j], g, w)
            e[j] = lerp(e[j], (a[j] + g) / 2 + side[j] * 0.11 * (1.3 - long / far) + side[j] * 0.05 - up[j] * 0.05, w)
        }
    }

    /** Turn the posed body to its heading and put it in the water. */
    internal fun place(p: Pose, out: FloatArray) {
        val cp = cos(p.pitch); val sp = sin(p.pitch)
        val cy = cos(p.yaw); val sy = sin(p.yaw)
        val ce = cos(p.elev); val se = sin(p.elev)
        var o = 0
        while (o < points * 12) {
            val x0 = v[o]
            val y0 = v[o + 1]
            val z = v[o + 2]
            val x = x0 * cp - y0 * sp
            val y = x0 * sp + y0 * cp
            val rx = x * cy + z * sy
            val rz = -x * sy + z * cy
            val ry = y * ce - rz * se
            val rq = y * se + rz * ce
            if (o % 12 == 0) {
                out[o] = (rx * p.size + p.x).toFloat()
                out[o + 1] = (ry * p.size + p.y).toFloat()
                out[o + 2] = (rq * p.size + p.z).toFloat()
            } else {
                out[o] = rx.toFloat(); out[o + 1] = ry.toFloat(); out[o + 2] = rq.toFloat()
            }
            o += 3
        }
    }

    private fun Double.orOne() = if (this == 0.0) 1.0 else this
}
