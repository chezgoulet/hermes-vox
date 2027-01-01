package com.hermesvox.avatar

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The axolotl. A wide flat head with small lidless eyes, six gill stalks that carry the voice, four
 * limbs with four and five digits, and a clear fin along the tail. Along the spine, `s` runs from
 * the snout (0) to the tip of the tail (1); the animal is three units long.
 */
object Axolotl : AvatarForm {
    override val id = "axolotl"

    private const val LENGTH = 3.0
    private const val GILLS = 1
    private const val LIMBS = 7
    private const val DIGITS = 11

    // 0 the spine, 1-6 gills, 7-10 limbs, 11-28 digits
    override val curves = IntArray(29) { if (it == 0) 44 else if (it < LIMBS) 10 else if (it < DIGITS) 8 else 3 }
    override val tail = 36
    override val core = LIMBS
    override val abilities = Ability.values().toSet()

    private val halfWidth = Curve(v(0.0, 0.27), v(0.05, 0.34), v(0.105, 0.405), v(0.16, 0.385), v(0.215, 0.235), v(0.27, 0.2),
        v(0.38, 0.235), v(0.47, 0.22), v(0.55, 0.16), v(0.64, 0.105), v(0.78, 0.06), v(0.92, 0.03), v(1.0, 0.01))
    private val halfHeight = Curve(v(0.0, 0.07), v(0.05, 0.11), v(0.12, 0.155), v(0.2, 0.165), v(0.28, 0.175), v(0.38, 0.205),
        v(0.48, 0.185), v(0.56, 0.16), v(0.68, 0.115), v(0.82, 0.07), v(1.0, 0.015))
    private val finAbove = Curve(v(0.0, 0.0), v(0.24, 0.0), v(0.4, 0.05), v(0.58, 0.12), v(0.74, 0.19), v(0.88, 0.17), v(0.97, 0.08), v(1.0, 0.02))
    private val finBelow = Curve(v(0.0, 0.0), v(0.54, 0.0), v(0.64, 0.07), v(0.78, 0.13), v(0.9, 0.11), v(0.97, 0.05), v(1.0, 0.01))

    private fun snout(s: Double) = if (s < 0.05) sqrt(max(0.0, 1 - sq(1 - s / 0.05))) else 1.0
    private fun wide(s: Double) = halfWidth(s) * snout(s)
    private fun high(s: Double) = halfHeight(s) * (0.35 + 0.65 * snout(s))

    /** Which limb each digit is on, and where across the hand, -1 to 1. Hands have four, feet five. */
    private val digitLimb = IntArray(18)
    private val digitAcross = DoubleArray(18)

    init {
        var j = 0
        for (l in 0 until 4) {
            val n = if (l % 2 == 1) 5 else 4
            for (d in 0 until n) { digitLimb[j] = l; digitAcross[j++] = d / (n - 1.0) * 2 - 1 }
        }
    }

    // ---- posing -------------------------------------------------------------------------------
    private val GILL_SIDE = v(0.25, 0.29, 0.27)
    private val GILL_UP = v(0.115, 0.055, -0.02)
    private val GILL_LENGTH = v(0.68, 0.8, 0.62)
    private val GILL_TALK = v(0.36, 0.0, -0.42)
    private val GILL_REST = v(0.6, 0.2, -0.2)
    private val GILL_FLARE = v(-0.02, -0.02, -0.06)
    private val GILL_BACK = v(0.0, 0.1, 0.22)
    private val GILL_OWN = v(0.05, -0.06, 0.02, -0.06, 0.05, -0.03)

    override fun pose(p: Pose, rig: Rig) {
        spine(p, rig)
        for (k in 0 until 6) gill(p, rig, k)
        for (l in 0 until 4) limb(p, rig, l)
    }

    private fun spine(p: Pose, rig: Rig) {
        val t = p.t
        val n = curves[0]
        val step = LENGTH / (n - 1)
        var x = 0.0
        var y = 0.0
        var z = 0.0
        for (i in 0 until n) {
            val s = i / (n - 1.0)
            val th = p.curve * (s - 0.2) * (1 + s) + p.wave * (0.03 + 0.95 * s * s) * sin(t * 2 - s * 5.6) -
                p.wave * 0.07 * sin(t * 2 + 0.6) + rig.bendYaw(p, s)
            val ph = -p.lift * max(0.0, s - 0.2) + 0.05 * sin(t * 0.7 - s * 3) + rig.bendPitch(p, s)
            val r = p.roll * (1 - s * 0.6) + 0.07 * sin(t * 0.8 - s * 4)
            val c = cos(ph)
            val tx = cos(th) * c
            val ty = sin(ph)
            val tz = -sin(th) * c
            rig.put(i, x, y, z, tx, ty, tz, -sin(r) * sin(th), cos(r), -sin(r) * cos(th))
            x -= tx * step
            y -= ty * step
            z -= tz * step
        }
        rig.centreOn(p.centre)
    }

    /** Each stalk has its own rhythm, and now and then one flicks. The voice runs out along it. */
    private fun gill(p: Pose, rig: Rig, k: Int) {
        val t = p.t
        val side = if (k < 3) 1.0 else -1.0
        val m = k % 3
        val own = k * 1.9 + m
        val flick = ipow(max(0.0, sin(t * (0.31 + k * 0.043) + own * 2.3)), 40) * 0.55
        rig.at(0.172 + m * 0.013)
        val q = rig.b
        val bx = GILL_SIDE[m] * side
        val by = GILL_UP[m]
        var px = q[0] + q[3] * bx + q[6] * by
        var py = q[1] + q[4] * bx + q[7] * by
        var pz = q[2] + q[5] * bx + q[8] * by
        val step = (1 + 0.32 * p.voice) * GILL_LENGTH[m] * (1 + (k * 37 % 5 - 2) * 0.035) / 9
        for (i in 0 until 10) {
            val v = i / 9.0
            val said = if (p.voice > 0) p.sound.spoken(v * SOUND_LAG) else 0.0
            val el = p.voice * GILL_TALK[m] + GILL_REST[m] + p.flare * GILL_FLARE[m] + GILL_OWN[k] +
                sin(t * (0.9 + m * 0.13) + own) * 0.07 + sin(t * 1.35 - v * 2.6 + own) * 0.16 * v +
                p.voice * p.voiceAmount * said * (sin(p.clock * 12 - v * 10 + own) * 1.12 + sin(p.clock * 21 - v * 17 + own * 2) * 0.5) *
                min(1.0, v * 2) + (0.3 - m * 0.2) * v - (0.3 + p.flare * 0.2) * v * v - p.turning * 0.25 * v
            val sw = lerp(1.02, 0.36, p.flare) + (k * 29 % 7 - 3) * 0.03 + GILL_BACK[m] + v * lerp(0.55, 0.75, p.flare) +
                flick * (1 - v * 0.3) + sin(t * 1.1 - v * 2 + own * 1.7) * 0.11 * v
            val o = cos(el) * cos(sw) * side
            val u = sin(el)
            val f = -cos(el) * sin(sw)
            val gx = q[3] * o + q[6] * u + q[9] * f
            val gy = q[4] * o + q[7] * u + q[10] * f
            val gz = q[5] * o + q[8] * u + q[11] * f
            rig.put(rig.start[GILLS + k] + i, px, py, pz, gx, gy, gz, q[6], q[7], q[8])
            px += gx * step
            py += gy * step
            pz += gz * step
        }
    }

    /** Slow paddling, trailing when it glides, reaching when there is something to touch. */
    private fun limb(p: Pose, rig: Rig, l: Int) {
        val t = p.t
        val sd = if (l < 2) 1.0 else -1.0
        val hind = l % 2 == 1
        rig.at(if (hind) 0.525 else 0.262)
        val q = rig.b
        val st = sin(t * 1.9 + l * 2.4) * 0.22 * (1 + 0.9 * p.paddle)
        val sp = p.flare
        val tk = p.tuck * if (hind) 0.8 else 1.0
        fun near(o: Double, u: Double, f: Double) = vec { q[it] + q[3 + it] * o * sd + q[6 + it] * u + q[9 + it] * f }
        val a = near(0.14, -0.09, 0.0)
        val e = near(0.36 + sp * 0.03, -0.15 - sp * 0.03 + st * 0.1, (if (hind) -0.05 else -0.08) + st * 0.22)
        val h = near(0.43 + sp * 0.07 - tk * 0.19, -0.29 + st * 0.1 + tk * 0.1, (if (hind) -0.24 else -0.16) + sp * 0.2 + st * 0.42 - tk * 0.3)
        val up = vec { q[6 + it] }
        val side = vec { q[3 + it] * sd }
        rig.reach(p, l, a, e, h, side, up)
        for (i in 0 until 8) {
            val v = i / 7.0
            val g = 1 - v
            val k0 = g * g
            val k1 = 2 * v * g
            val k2 = v * v
            rig.put(rig.start[LIMBS + l] + i, a[0] * k0 + e[0] * k1 + h[0] * k2, a[1] * k0 + e[1] * k1 + h[1] * k2, a[2] * k0 + e[2] * k1 + h[2] * k2,
                (e[0] - a[0]) * g + (h[0] - e[0]) * v, (e[1] - a[1]) * g + (h[1] - e[1]) * v, (e[2] - a[2]) * g + (h[2] - e[2]) * v,
                up[0], up[1], up[2])
        }
        val grip = p.hand[l * 4 + 3]
        for (j in digitLimb.indices) {
            if (digitLimb[j] != l) continue
            val g = digitAcross[j]
            val an = g * (0.95 + 0.3 * grip) + 0.5 + 0.5 * grip
            val long = 0.165 * (1 - 0.22 * g * g) * if (hind) 1.08 else 1.0
            val droop = 0.28 + 0.1 * sin(t * 1.1 + j) + grip * 0.35 * sq(sin(p.clock * 5 + j * 1.3))
            val d = vec { (side[it] * cos(an) + q[9 + it] * sin(an)) * 0.95 - up[it] * droop }
            for (i in 0 until 3) {
                val v = i / 2.0 * long
                rig.put(rig.start[DIGITS + j] + i, h[0] + d[0] * v, h[1] + d[1] * v, h[2] + d[2] * v, d[0], d[1], d[2], up[0], up[1], up[2])
            }
        }
    }

    // ---- growing ------------------------------------------------------------------------------
    private val EYE_SIDE = wide(0.07) * pow(cos(0.86), 0.78)
    private val EYE_UP = high(0.07) * pow(sin(0.86), 0.78)

    /** A dark or pale patch of skin: where along, where around, how big, and which. */
    private class Spot(val s: Double, val a: Double, val r: Double, val tone: Double)

    override fun grow(n: Int, rnd: () -> Double): Tissue {
        val spots = List(95) { Spot(rnd() * 0.95, rnd() * TAU, 0.018 + sq(rnd()) * 0.05, if (rnd() < 0.2) -1.0 else 1.0) }
        fun mottle(s: Double, a: Double): Double {
            var d = 0.0
            for (p in spots) {
                val x = (s - p.s) * 2.2
                val y = (((a - p.a) % TAU + TAU + PI) % TAU - PI) * 0.13
                val r = sqrt(x * x + y * y) / p.r
                if (r < 1.25 && abs(d) <= 1 - r * 0.7) d = p.tone * (1 - r * 0.7)
            }
            return d
        }

        /** A place along the body, crowded where the body is big. */
        fun along(limit: Double): Double {
            while (true) {
                val s = rnd() * limit
                if (rnd() * 1.1 < if (s < 0.055) 1.0 else (wide(s) + high(s)) * if (s < 0.2) 1.75 else 1.0) return s
            }
        }
        return Tissue.grow(n, rnd) { place, c ->
            val p = place * 0.964
            val th = rnd() * TAU
            val r1 = rnd()
            val r2 = rnd()
            val r3 = rnd()
            when {
                p < 0.385 -> skin(c, along(0.985), th, r1, r2, ::mottle)
                p < 0.48 -> {   // flesh: crowded at the middle, thinning outwards
                    c.kind = Kind.FLESH
                    val s = along(0.94)
                    val d = pow(r1, 0.6) * 0.93
                    around(c, s, th, d)
                    c.lit = 0.3 - 0.1 * d
                    c.deep = 0.3 + 0.4 * max(0.0, mottle(s, th))
                    c.col = if (s > 0.26 && s < 0.31 && d < 0.3) 0.8 else 0.05
                    if (c.col > 0.5) c.lit = 0.5
                    c.size = 3 + r2
                    c.occ = 0.3
                    c.soft = 0.03 + 0.14 * s * s
                    c.order = 1.05 - s
                }
                p < 0.555 -> fin(c, r1, r2, r3, rnd)
                p < 0.575 -> eye(c, th, r1, r2, r3)
                p < 0.6 -> mouth(c, r1, r2)
                p < 0.623 -> {   // a row of sense organs from the head to the tail, and around the eyes
                    c.kind = Kind.LINE
                    val head = r2 < 0.2
                    val j = floor(rnd() * 58) / 58
                    val s = if (head) 0.03 + floor(rnd() * 12) / 12 * 0.11 else 0.2 + j * 0.74
                    val el = if (head) 0.42 else 0.2 + 0.1 * sin(s * 9)
                    around(c, s, if (r1 < 0.5) el else PI - el, 1.02)
                    c.u += (rnd() - 0.5) * 0.003
                    c.b += (rnd() - 0.5) * 0.008
                    c.lit = 1.05; c.col = 1.25; c.size = 0.66; c.occ = 0.05
                    c.soft = 0.05 + 0.16 * s * s
                    c.order = 1.04 - s
                }
                p < 0.675 -> {   // gill stalks, some of them a wide soft glow
                    c.kind = Kind.GILL
                    c.curve = GILLS + floor(r1 * 6).toInt()
                    c.u = r2
                    val r = lerp(0.036, 0.01, r2) * sqrt(r3)
                    c.a = cos(th) * r; c.b = sin(th) * r; c.na = cos(th); c.nb = sin(th)
                    c.lit = 1.25; c.col = 0.35 + 0.65 * r2; c.deep = 0.1; c.size = 1.0; c.occ = 0.26
                    if (r1 * 6 % 1 > 0.66) { c.size = 6.5; c.lit = 0.085; c.occ = 0.0; c.col = 0.95; c.glow = true }
                    c.soft = 0.15 + 0.45 * r2
                    c.order = 0.95 - 0.45 * r2
                }
                p < 0.875 -> filament(c, r1, r2, rnd)
                else -> limbCell(c, th, r1, r2, r3, rnd)
            }
            c.order += 0.0625 * sin(c.u * 40 + c.a * 30)   // neighbours leave together, in waves
        }
    }

    /** On the body wall at [s], [th] round from the side, [d] of the way out from the middle. */
    private fun around(c: Cell, s: Double, th: Double, d: Double) {
        val x = cos(th)
        val y = sin(th)
        val e = if (s < 0.2) 0.78 else 0.95
        val w = wide(s)
        val h = high(s) * if (y < 0) 0.82 else 1.0
        c.u = s
        c.a = w * d * sign(x) * pow(abs(x), e)
        c.b = h * d * sign(y) * pow(abs(y), e)
        val na = x / max(w, 0.02)
        val nb = y / max(h, 0.02)
        val g = 1 / sqrt(na * na + nb * nb)
        val nf = if (s < 0.05) 1.9 * (1 - s / 0.05) + 0.6 else (wide(s + 0.01) - wide(s - 0.01)) / 0.06 * 0.8
        val m = 1 / sqrt(1 + nf * nf)
        c.na = na * g * m
        c.nb = nb * g * m
        c.nf = nf * m
    }

    /** Mottled, darker on the back and paler below, with faint folds along the flank. */
    private fun skin(c: Cell, s: Double, th: Double, r1: Double, r2: Double, mottle: (Double, Double) -> Double) {
        around(c, s, th, 1 - r1 * r1 * 0.07)
        val m = mottle(s, th)
        val dark = max(0.0, m)
        val fold = if (s > 0.24 && s < 0.53) ipow(max(0.0, cos((s - 0.24) * TAU * 42)), 6) * abs(cos(th)) else 0.0
        c.deep = clamp(0.04 + 0.12 * c.nb + dark * 0.9 + fold * 0.3, 0.0, 1.0)
        c.lit = (1.45 - 1.0 * dark - 0.4 * fold) * if (m < 0) 1.7 else 1.0
        c.col = if (m < 0) 1.55 else if (s < 0.24 && s > 0.15) 0.22 * abs(c.na) else 0.02
        c.size = 0.74 + 0.5 * r2 * r2
        c.occ = 0.28
        c.soft = 0.04 + 0.16 * s * s
        c.order = 1.02 - s
        if (s < 0.1 && c.b > 0) {   // leave room for the eyes
            val q = far(abs(c.a) - EYE_SIDE, c.b - EYE_UP, (s - 0.07) * LENGTH)
            if (q < 0.028) { c.lit = 0.0; c.occ = 0.05 } else if (q < 0.06) c.deep *= 0.4
        }
        if (abs(c.b + 0.018) < 0.011 && s < 0.125 && abs(c.na) + c.nf > 0.5) c.lit *= 0.1
    }

    /** A thin clear sheet with rays. */
    private fun fin(c: Cell, r1: Double, r2: Double, r3: Double, rnd: () -> Double) {
        c.kind = Kind.FIN
        val above = r1 < 0.62
        val edge = if (above) finAbove else finBelow
        var s: Double
        do s = 0.24 + rnd() * 0.76 while (rnd() * 0.2 > edge(s))
        val ray = if (r3 < 0.45) Math.round(s * 90) / 90.0 else s
        c.u = clamp(ray + r2 * 0.012, 0.0, 1.0)
        c.b = (if (above) 1 else -1) * (high(s) * 0.82 + r2 * edge(s) * 1.25)
        c.a = (rnd() - 0.5) * 0.014
        c.na = 1.0
        c.lit = (0.95 - 0.45 * r2) * if (r2 > 0.94) 1.9 else 1.0
        c.col = 0.1 + 0.42 * r2 * s
        c.deep = 0.25; c.size = 0.68; c.occ = 0.05
        c.soft = 0.25 + 0.5 * r2
        c.order = 0.92 - s * 0.95 - r2 * 0.1
    }

    /** Small black beads with a thin pale rim, set wide. They look out, a little up and ahead. */
    private fun eye(c: Cell, th: Double, r1: Double, r2: Double, r3: Double) {
        c.kind = Kind.EYE
        val side = if (r1 < 0.5) 1.0 else -1.0
        val rim = r2 > 0.55
        val glint = r2 > 0.985
        around(c, 0.07, if (side > 0) 0.86 else PI - 0.86, 1.0)
        val ax = 0.72 * side
        val ay = 0.48
        val az = 0.5
        val ux = -az * side
        val uz = 0.72
        val ul = 1 / sqrt(ux * ux + uz * uz)
        val h = if (rim) 0.25 else r3 * 1.5 - 0.5
        val g = sqrt(max(0.0, 1 - h * h)) * if (rim) 1.12 else 0.86
        val x = cos(th) * g
        val y = sin(th) * g
        val gx = if (glint) 0.5 * side else ax * h + ux * ul * x + ay * uz * ul * y
        val gy = if (glint) 0.6 else ay * h + (az * ux - ax * uz) * ul * y
        val gz = if (glint) 0.3 else az * h + uz * ul * x - ay * ux * ul * y
        c.a += (gx + ax * 0.3) * 0.024
        c.b += (gy + ay * 0.3) * 0.024
        c.f = (gz + az * 0.3) * 0.024
        c.na = ax; c.nb = ay; c.nf = az
        c.lit = if (glint) 0.7 else if (rim) 0.75 else 0.0
        c.col = if (glint) 2.0 else if (rim) 1.3 else 0.0
        c.size = if (glint) 0.5 else if (rim) 0.42 else 1.2
        c.occ = if (rim) 0.1 else 0.95
        c.order = 1.4
    }

    /** One long level line around the snout. */
    private fun mouth(c: Cell, r1: Double, r2: Double) {
        val q = r1 * 2 - 1
        val s = 0.128 * q * q
        val dark = r2 < 0.6
        c.u = s
        c.a = if (s < 0.05) wide(0.05) * q / 0.625 * 0.99 else wide(s) * sign(q) * 1.005
        c.b = -0.02 - 0.07 * q * q + if (dark) 0.0 else 0.013
        c.a *= pow(1 - min(0.95, sq(c.b / (high(max(s, 0.03)) * 0.84))), 0.42)
        c.na = q; c.nf = 1 - abs(q); c.nb = 0.1
        c.f = if (s < 0.004) 0.004 else 0.002
        c.lit = if (dark) 0.0 else 1.5
        c.size = 0.7
        c.occ = if (dark) 0.6 else 0.1
        c.order = 1.3; c.deep = 0.1; c.col = 0.3
    }

    /** Two soft rows behind each stalk. Each one is a step of the sound. */
    private fun filament(c: Cell, r1: Double, r2: Double, rnd: () -> Double) {
        c.kind = Kind.GILL
        val k = GILLS + floor(r1 * 6).toInt()
        val side = if (k < 4) 1.0 else -1.0
        val j = floor(rnd() * SOUND_BARS).toInt()
        val row = if (j % 2 == 1) 1.0 else -1.0
        val v = pow(r2, 0.8)
        val long = 0.245 * pow(sin(PI * clamp(0.14 + (j + 0.5) / 25 * 0.8, 0.0, 1.0)), 0.75) * (0.8 + 0.4 * sq(sin(j * 12.9 + k)))
        val ang = 0.55 + 0.38 * sin(j * 7.3 + k * 2)
        val fork = if (v > 0.5) (if (rnd() < 0.5) -1 else 1) * (v - 0.5) * 0.22 else 0.0
        c.curve = k
        c.bar = j
        c.u = clamp((j + 0.5) / 25 + 0.01, 0.0, 1.0)
        c.a = side * cos(ang) * long * v * 0.8 + (rnd() - 0.5) * 0.006 + fork * long
        c.b = row * sin(ang + 0.35) * long * v + (rnd() - 0.5) * 0.006
        c.f = long * v * (0.45 + v * 0.35) + fork * long
        c.na = side * 0.5; c.nb = row * 0.7
        c.lit = 1.35 - 0.6 * v
        c.col = 0.85 + 0.2 * v
        c.size = 0.82 - 0.18 * v
        c.occ = 0.09
        c.soft = 0.45 + 0.55 * v
        c.order = 0.62 - 0.5 * v - 0.1 * c.u
    }

    private fun limbCell(c: Cell, th: Double, r1: Double, r2: Double, r3: Double, rnd: () -> Double) {
        val limb = r1 < 0.66
        c.u = r3
        val r: Double
        if (limb) {
            c.curve = LIMBS + floor(r2 * 4).toInt()
            r = lerp(0.078, 0.05, smooth(0.0, 0.7, r3)) * (if (r3 > 0.85) 1.35 else 1.0) * sqrt(0.45 + 0.55 * rnd())
        } else {
            c.curve = DIGITS + floor(r2 * 18).toInt()
            r = lerp(0.022, 0.012, r3)
        }
        c.a = cos(th) * r; c.b = sin(th) * r; c.na = cos(th); c.nb = sin(th)
        c.occ = if (limb) 0.24 else 0.12
        c.size = if (limb) 0.85 else 0.62
        c.lit = if (limb) 2.5 else 3.0
        c.col = if (limb) 0.1 + 0.3 * r3 else 0.55
        c.deep = 0.3 * r1
        c.soft = if (limb) 0.12 else 0.32
        c.order = if (limb) 0.52 - 0.2 * r3 else 0.28
        if (r1 * 37 % 1 < 0.34) {   // some of it plump, so that an arm has body
            c.kind = Kind.FLESH
            c.a *= 0.6; c.b *= 0.6
            c.size = if (limb) 2.5 + (if (r3 > 0.8) 0.8 else 0.0) else 1.5
            c.lit = if (limb) 0.62 else 0.8
            c.col = if (limb) 0.15 + 0.35 * r3 else 0.6
            c.deep = 0.05; c.occ = 0.26
        }
    }
}
