package com.hermesvox.avatar.objects

import com.hermesvox.avatar.*
import kotlin.math.*

/**
 * The shapes Hermes Vox has always had, rebuilt in depth. Their motion follows [com.hermesvox.BeingShaders].
 */
internal class ClassicObjects(private val pt: Particle, private val sc: Scene) {

    private fun bump(x: Double, c: Double, w: Double) = exp(-sq((x - c) / w))
    private fun on(c: Double, a: Double, b: Double) = if (c > a && c < b) 1.0 else 0.0
    private fun mul(p: DoubleArray, k: Double) = v(p[0] * k, p[1] * k, p[2] * k)
    private fun add(p: DoubleArray, x: Double, y: Double, z: Double) = v(p[0] + x, p[1] + y, p[2] + z)
    private fun nearby(k: Double) = exp((-(sq(pt.x - sc.ax) + sq(pt.y - sc.ay) + sq(pt.z - sc.az))) * k)
    private fun fibre(a: Double, b: Double, c: Double, d: Double) {
        if (d < 0.6) {
            val k = floor(a * 140)
            pt.v = pow(b, 0.85)
            pt.u = k / 140 * TAU + 0.05 * sin(b * 13 + k * 1.7)
            pt.lit = 0.7 + 0.7 * (1 - b)
            pt.col = 0.1 + 0.6 * (1 - b)
            pt.g = 1
        } else if (d < 0.76) {
            pt.u = a * TAU
            pt.v = b
            pt.g = 2
            pt.lit = 1.3
            pt.col = 1.0
        } else if (d < 0.9) {
            pt.u = a * TAU
            pt.v = 1 + 0.02 * (b - 0.5)
            pt.g = 1
            pt.lit = 1.2
        } else {
            pt.u = a * TAU
            pt.v = (b - 0.5) * 0.03
            pt.g = 1
            pt.lit = 1.7
            pt.col = 1.4
        }
    }
    private fun iris(pr: Double, R: Double, x: Double, y: Double, dome: Double) {
        val r = if (pt.g == 2) R * (pr * 1.72 + 0.045 * sin(pt.u * 21)) else R * lerp(pr, 0.97, pt.v)
        pt.x = x + cos(pt.u) * r
        pt.y = y + sin(pt.u) * r
        pt.z = dome * sqrt(max(0.0, 1 - sq(r / R) * 0.8))
    }
    private fun lidU(x: Double) = 0.5 * pow(max(0.0, 1 - x * x / 0.9025), 0.8)
    private fun lidL(x: Double) = -0.34 * pow(max(0.0, 1 - x * x / 0.9025), 0.9)
    private var blink = 1.0
    private var gaze = v(0.0, 0.0)
    private var jf = 0.0
    private val JT = 1.45
    private var opn = 1.0
    private var dust = 9.0
    private var loud = 1.0
    private fun lev(x: Double, t: Double): Double {
        val e = 1 - 0.6 * sq(x / 1.25)
        return e * (0.16 + 0.36 * (0.5 + 0.5 * sin(x * 3.1 - t * 2.3)) + 0.2 * (0.5 + 0.5 * sin(x * 7 + t * 3.1)))
    }
    private fun noise(x: Double): Double {
        val i = floor(x)
        val f = ease(x - i)
        return lerp(hash(i), hash(i + 1), f) * 2 - 1
    }
    private fun bolt(q: Double, s: Double, A: DoubleArray, B: DoubleArray) {
        var d = 0.0
        var e = 0.0
        var m = 0.26
        var w = 3.0
        for (o0 in 0 until 4) {
            val o = o0.toDouble()
            d += m * noise(q * w + s * 17 + o * 5.3)
            e += m * noise(q * w + s * 23 + o * 3.1 + 50)
            m *= 0.5
            w *= 2.3
        }
        val k = sin(PI * q)
        pt.x = lerp(A[0], B[0], q) + d * k
        pt.y = lerp(A[1], B[1], q)
        pt.z = lerp(A[2], B[2], q) + e * k * 0.7
    }
    private val BP = 1.6
    private fun hit(n: Double) = v((hash(n + 7) - 0.5) * 1.5, -0.95, (hash(n + 3) - 0.5) * 0.7)
    private fun orbit(k: Double, a: Double, t: Double): DoubleArray {
        val x = cos(a) * 1.02
        val y = sin(a) * (0.34 + 0.06 * sin(t * 0.4 + k))
        val c = k * PI / 3 + 0.25
        val X = x * cos(c) - y * sin(c)
        val Y = x * sin(c) + y * cos(c)
        return v(X, Y, sin(a) * 0.85)
    }
    private val LT = 2.1
    private fun pond(n: Double) = v(cos(n * 2.15) * 0.62, sin(n * 2.15) * 0.62)
    private val ST = 1.25
    private var by = 0.0
    private var sq = 1.0
    private fun HX(y: Double, t: Double) = y / 1.05 * TAU * 0.95 + t * 0.6
    private val HL = 5.4
    private fun knot(a: Double): DoubleArray {
        val r = 0.66 + 0.32 * cos(3 * a)
        return v(r * cos(2 * a), r * sin(2 * a), 0.4 * sin(3 * a))
    }
    private fun pend(T: Double, t: Double): DoubleArray {
        val a = 2.01
        val b = 2.99
        return turned(v(0.66 * sin(a * T + 0.3) + 0.32 * sin(b * T + 1.3), 0.6 * sin(3 * T) + 0.28 * sin(a * T + 2.1), 0.45 *
            sin(T * 1.5 + 0.7)), t * 0.12)
    }
    private fun fly(a: Double) = v(0.5 * sin(a * 0.9), 0.1 + 0.28 * sin(a * 1.7), 0.45 * cos(a * 0.9))
    private val drops = ArrayList<DoubleArray>()
    private val corners = Array(16) { v(0.0, 0.0, 0.0) }
    private fun newest() = if (drops.isEmpty()) v(0.0, 0.0, 9.0) else drops[drops.size - 1]

    /** At rest, or explaining something. A breathing cloud, closest to today’s app. It chases its own tail in the glow. */
    val aura = AvatarObject(
        id = "aura",
        elev = 0.55, size = 0.36,
        act = act@{ a ->
            val r = 0.36 + 0.16 * sin(a * 0.5)
            v(cos(a * 2.1) * r, 0.12 * sin(a * 1.3), sin(a * 2.1) * r)
        },
        build = { k ->
            k.add(1.0, occ = 0.05) { a, b, c, d ->
                pt.u = pow(a, 0.66) * 1.12
                pt.v = b * TAU
                pt.y = (c - 0.5) * 0.75 * (1 - pt.u * 0.6)
                pt.x = d * 5
                pt.orb(c, d)
                pt.lit = 1.7 * exp((-pt.u) * pt.u * 2.6) + 0.4
                pt.col = if (d < 0.26) 0.95 else pt.u * 0.15
            }
        },
        move = move@{ t ->
            val r = pt.u * (1 + 0.07 * sin(t * 1.2))
            val a = pt.v + t * 0.62 * (1.35 - pt.u)
            val w = pt.x
            val x = cos(a) * r
            val z = sin(a) * r
            pt.x = x + 0.15 * r * sin(z * 3.3 + t * 0.5 + w)
            pt.z = z + 0.15 * r * cos(x * 2.9 - t * 0.4 + w)
            pt.y += 0.1 * r * sin(a * 2 + t * 0.8)
        },
        touch = touch@{ a, p ->
            Touch(at = v((-p[0]) * 0.8, p[1], (-p[2]) * 0.8), hands = if (fr(a / 3) > 0.6) 1.0 else 0.0, curl = 1.1,
                wag = 0.7, sniff = on(fr(a / 5), 0.7, 0.9))
        },
    )

    /** Listening, in today’s app. The pupil widens as it takes you in. It dives through the pupil and sneaks back round the edge. */
    val iris = AvatarObject(
        id = "iris",
        elev = 0.05, size = 0.33,
        act = route(7.0, arrayOf(v(0.0, 0.0, 0.0, 1.0), v(0.9, 0.0, 0.0, 0.1), v(1.6, 0.3, 0.1, -0.6), v(2.6, 1.15, 0.5,
            -0.2), v(3.6, 0.7, 0.9, 0.5), v(4.6, -0.7, 0.6, 0.6), v(5.6, -0.9, -0.5, 0.6), v(6.3, -0.3, -0.5, 0.95))),
        build = { k ->
            k.add(0.95) { a, b, c, d -> fibre(a, b, c, d) }
            k.add(0.05, lit = 0.7) { a, _, _, _ ->
                pt.u = a * TAU
                pt.v = 1.03
                pt.g = 1
            }
        },
        move = move@{ t ->
            val n = exp((-(sq(sc.ax) + sq(sc.ay))) * 5) * (if (sc.az > (-0.5)) 1.0 else 0.0)
            iris(0.27 + 0.04 * sin(t * 1.2) + 0.1 * n, 1.0, 0.0, 0.0, 0.22)
            pt.rotZ(t * 0.04)
        },
        touch = touch@{ a, _ ->
            val c = a % 7
            if (c > 5.9 || c < 0.5) {
                Touch(at = v(0.0, 0.0, 0.1), sniff = on(c, 6.1, 7.0), hands = if (c < 0.5) 1.0 else 0.4, feet = 0.0,
                    wag = if (c < 0.5) 1.3 else 0.0)
            } else {
                Touch(at = v(0.0, 0.0, 0.0), hands = on(c, 2.7, 4.0) * 0.9, one = 1.0, curl = 0.6 * sin(a * 2))
            }
        },
    )

    /** Looking closely. It looks around, and blinks. It teases the eye, which follows it, until a bump makes it blink. */
    val eye = AvatarObject(
        id = "eye",
        elev = 0.05, size = 0.3,
        act = route(6.5, arrayOf(v(0.0, 0.9, 0.35, 0.6), v(1.0, 0.1, 0.75, 0.5), v(2.0, -0.95, 0.2, 0.6), v(2.8, -0.5, -0.3,
            0.75), v(3.3, 0.0, 0.03, 0.42), v(3.8, 0.5, -0.35, 0.8), v(5.0, 1.1, -0.45, 0.3), v(5.8, 1.2, 0.0, 0.4))),
        tick = {
            val c = sc.age % 6.5
            blink = 1 - exp(-sq((c - 3.4) / 0.17)) - 0.9 * exp(-sq((c - 0.9) / 0.1))
            gaze = v(clamp(sc.ax * 0.3, -0.28, 0.28), clamp(sc.ay * 0.25, -0.14, 0.16))
        },
        build = { k ->
            k.add(0.2, g = 3, lit = 1.3, col = 0.1) { a, b, _, _ ->
                pt.u = (a * 2 - 1) * 0.95
                pt.v = (b - 0.5) * 0.03
            }
            k.add(0.12, g = 4, lit = 1.0) { a, b, _, _ ->
                pt.u = (a * 2 - 1) * 0.95
                pt.v = (b - 0.5) * 0.02
            }
            k.add(0.09, g = 5, lit = 1.0) { a, b, _, _ ->
                pt.u = ((floor(a * 24) + 0.5) / 24 * 2 - 1) * 0.86
                pt.v = b
            }
            k.add(0.51) { a, b, c, d -> fibre(a, b, c, d) }
            k.add(0.05, g = 6, lit = 2.0, col = 1.9) { a, b, _, _ ->
                pt.u = a * TAU
                pt.v = sqrt(b)
            }
            k.add(0.06, g = 7, lit = 0.28, deep = 0.3) { a, b, _, _ ->
                pt.u = (a * 2 - 1) * 0.93
                pt.v = b
            }
        },
        move = move@{ _ ->
            val m = 0.05
            fun z(x: Double) = 0.3 * (1 - x * x)
            if (pt.g.toDouble() < 3) {
                iris(0.3, 0.36, gaze[0], gaze[1], 0.1)
                pt.z += 0.2
                if (pt.y > lerp(m, lidU(pt.x), blink) - 0.01 || pt.y < lerp(m, lidL(pt.x), blink) + 0.01) {
                    pt.lit = 0.0
                }
            } else if (pt.g == 3 || pt.g == 4) {
                val x = pt.u
                val v = pt.v
                pt.x = x
                pt.y = lerp(m, if (pt.g == 3) lidU(x) else lidL(x), blink) + v
                pt.z = z(x)
            } else if (pt.g == 5) {
                val x = pt.u
                val q = pt.v
                pt.x = x + x * 0.15 * q
                pt.y = lerp(m, lidU(x), blink) + 0.15 * q * (0.2 + 0.8 * blink)
                pt.z = z(x) + 0.1 * q
                pt.lit *= 1 - q * 0.5
            } else if (pt.g == 6) {
                val r = pt.v * 0.035
                pt.x = gaze[0] - 0.09 + cos(pt.u) * r
                pt.y = gaze[1] + 0.1 + sin(pt.u) * r
                pt.z = 0.36
                if (blink < 0.5) {
                    pt.lit = 0.0
                }
            } else {
                val x = pt.u
                pt.x = x
                pt.y = lerp(lerp(m, lidL(x), blink), lerp(m, lidU(x), blink), pt.v)
                pt.z = z(x) - 0.02
            }
        },
        touch = touch@{ a, _ ->
            val c = a % 6.5
            Touch(at = v(0.0, 0.03, 0.22), hands = on(c, 3.0, 3.5) + on(c, 0.8, 1.5) * 0.8, one = if (on(c, 3.0,
                3.5) != 0.0) 0.0 else 1.0, pat = on(c, 0.8, 1.5), sniff = on(c, 2.3, 3.1), wag = on(c, 3.3, 4.5) * 1.3,
                nod = bump(c, 3.6, 0.15) * 0.5)
        },
    )

    /** Gathering its thoughts. It licks upward, white hot at the root. It rides the hot air up, then dives for another go. */
    val flame = AvatarObject(
        id = "flame",
        elev = 0.15, size = 0.33,
        act = act@{ a ->
            val c = a % 5
            val q = a * 1.9
            val g = if (c < 3) c / 3 else 1 - ease((c - 3) / 2)
            val r = if (c < 3) 0.5 - 0.15 * g else 0.35 + 0.5 * sin((c - 3) / 2 * PI) + 0.075 * (c - 3)
            v(cos(q) * r, -0.7 + 1.75 * g, sin(q) * r)
        },
        build = { k ->
            k.add(0.88, g = 1, occ = 0.03) { a, b, c, d ->
                pt.u = b
                pt.v = sqrt(a)
                pt.x = c * TAU
                pt.z = d
            }
            k.add(0.12, g = 2, size = 0.6) { a, b, c, d ->
                pt.u = b
                pt.x = a
                pt.z = d
                pt.v = c
            }
        },
        move = move@{ t ->
            if (pt.g == 1) {
                val a = pt.x
                val h = fr(pt.u + t * (0.42 + 0.25 * pt.z))
                val w = 0.6 * pow(max(0.0, sin(PI * pow(h, 0.6))), 1.05) * (1 - 0.5 * h)
                val r = w * pt.v
                val s = 0.2 * h * h * sin(t * 2.9 - h * 4.5) + 0.06 * h * sin(t * 8.3 - h * 11 + pt.z * 3) + h * h * sc.ax *
                    0.18
                pt.x = cos(a) * r + s
                pt.z = sin(a) * r + 0.12 * h * h * sin(t * 2.3 - h * 4) + h * h * sc.az * 0.18
                pt.y = -0.95 + h * 1.95
                val core = 1 - pt.v
                pt.lit = (1.7 - 1.1 * h) * (0.45 + 0.9 * core) * min(1.0, h * 9 + 0.2)
                pt.col = clamp(0.72 + 1.5 * core * (1 - h * 1.5) - 0.25 * h, 0.35, 1.7)
            } else {
                val q = fr(pt.u + t * (0.2 + 0.2 * pt.z))
                val w = pt.z * 6
                pt.z = 0.25 * cos(q * 5 + w) * q
                pt.x = (pt.x - 0.5) * 0.4 + 0.3 * sin(q * 5 + w) * q
                pt.y = 0.1 + q * 1.2
                pt.lit = (1 - q) * 1.6 * min(1.0, q * 10)
                pt.col = 1.2
            }
        },
        touch = touch@{ a, p ->
            val c = a % 5
            if (c < 3) {
                Touch(at = v(0.0, p[1] - 0.1, 0.0), hands = 1.0, feet = 0.5, pat = 0.5, lift = 0.3, curl = 0.4 * sin(a * 3),
                    nod = bump(c, 1.6, 0.12) * 0.6)
            } else {
                Touch(at = v(0.0, -0.7, 0.0), wag = 1.2, sniff = on(c, 4.2, 4.9))
            }
        },
    )

    /** Thinking hard, or starting over. Two arms wind slowly round a bright core. It surfs an arm into the core and gets slung back out. */
    val galaxy = AvatarObject(
        id = "galaxy",
        elev = 0.7, size = 0.34,
        act = act@{ a ->
            val r = 0.2 + 0.85 * pow(0.5 + 0.5 * cos(a * 0.9), 0.8)
            val q = (-a) * 1.1 + ln(r) * 1.4
            v(cos(q) * r, 0.12 + 0.1 * sin(a * 1.8), sin(q) * r)
        },
        build = { k ->
            k.add(0.2, lit = 1.5, col = 1.2, g = 2) { a, b, c, _ ->
                pt.orb(a, b)
                val r = 0.22 * pow(c, 0.7)
                pt.x = pt.nx * r
                pt.y = pt.ny * r * 0.7
                pt.z = pt.nz * r
            }
            k.add(0.8, g = 1, occ = 0.03) { a, b, c, d ->
                val r = 0.14 + pow(b, 0.75) * 0.98
                pt.u = r + (d - 0.5) * 0.07
                pt.v = floor(a * 2) * PI + ln(r) * 2.6 + (c - 0.5) * (0.3 + 0.4 * r)
                pt.y = (fr(d * 9) - 0.5) * 0.09 * (1.3 - r)
                pt.lit = (1.5 - r * 0.8) * (0.6 + 0.7 * fr(c * 9.1))
                pt.col = if (fr(d * 7.3) < 0.25) 1.0 else 0.05
                if (fr(c * 37) > 0.88) {
                    pt.orb(c, d)
                }
            }
        },
        move = move@{ t ->
            if (pt.g == 2) {
                pt.rotY(t * 0.6)
            } else {
                val a = pt.v - t * 0.32 / (pt.u + 0.35)
                pt.x = cos(a) * pt.u
                pt.z = sin(a) * pt.u
            }
        },
        touch = touch@{ a, p ->
            Touch(at = mul(p, 0.72), hands = 0.9, feet = 0.4, one = 1.0, curl = 0.6 * sin(a * 2.6), sniff = on(fr(a / 7),
                0.45, 0.6), wag = 0.3)
        },
    )

    /** A calm, floating mood. The bell pulses and the tentacles follow. It uses the bell as a trampoline. */
    val jellyfish = AvatarObject(
        id = "jellyfish",
        elev = 0.22, size = 0.32,
        act = act@{ a ->
            val f = fr(a / JT)
            v(0.28 * cos(a * 0.8), 0.66 + 0.5 * arc(f), 0.28 * sin(a * 0.8))
        },
        tick = {
            val f = fr(sc.age / JT) * JT
            jf = exp((-f) * 3.5) * cos(f * 9)
        },
        build = { k ->
            k.add(0.42, g = 1, occ = 0.1) { a, b, c, _ ->
                pt.u = pow(a, 0.6) * PI / 2
                pt.v = b * TAU
                if (c < 0.22) {
                    pt.v = (floor(b * 8) + 0.5) / 8 * TAU
                }
                pt.lit = 0.8 + 0.8 * (if (a > 0.8) 1.0 else 0.0) + (if (c < 0.22) 0.6 else 0.0)
                pt.col = clamp((pt.u - 0.8) * 1.1, 0.0, 1.0)
            }
            k.add(0.4, g = 2, col = 0.8, size = 0.65) { a, b, _, _ ->
                pt.u = floor(a * 18)
                pt.v = pow(b, 0.9)
            }
            k.add(0.18, g = 3, col = 1.0, lit = 1.1, size = 0.7) { a, b, c, _ ->
                pt.u = floor(a * 4)
                pt.v = b
                pt.x = c
            }
        },
        move = move@{ t ->
            val pu = 0.5 + 0.5 * sin(t * 2.2)
            val c = 1 - 0.12 * pu - 0.2 * jf
            val yy = 0.55 + 0.05 * sin(t * 1.1) - 0.1 * max(0.0, jf)
            if (pt.g == 1) {
                val th = pt.u
                val ph = pt.v
                pt.nx = sin(th) * cos(ph)
                pt.ny = cos(th)
                pt.nz = sin(th) * sin(ph)
                pt.x = pt.nx * 0.68 / sqrt(c)
                pt.z = pt.nz * 0.68 / sqrt(c)
                pt.y = yy - (1 - cos(th)) * 0.62 * c + 0.03 * sin(ph * 16) * ease((th - 1.2) * 3)
            } else if (pt.g == 2) {
                val k = pt.u
                val q = pt.v
                val r = 0.64 / sqrt(c) * (1 - 0.35 * q)
                val a = k / 18 * TAU
                pt.x = cos(a) * r + 0.13 * q * sin(q * 5.5 - t * 2.6 + k)
                pt.z = sin(a) * r + 0.1 * q * cos(q * 4.5 - t * 2.1 + k * 1.3)
                pt.y = yy - 0.62 * c - q * 1.1
                pt.lit = 1.2 * (1 - q)
            } else {
                val k = pt.u
                val q = pt.v
                val j = pt.x
                pt.x = 0.11 * sin(k * 1.57) + 0.08 * sin(q * 9 - t * 1.8 + k) + 0.05 * sin(q * 30 + j * 6)
                pt.z = 0.11 * cos(k * 1.57) + 0.07 * cos(q * 8 - t * 1.5 + k)
                pt.y = yy - 0.35 - q * 0.85
                pt.lit *= 1 - q * 0.7
            }
        },
        touch = touch@{ a, p ->
            val f = fr(a / 1.45)
            Touch(at = v(p[0] * 0.8, 0.5, p[2] * 0.8), feet = if (f < 0.15 || f > 0.75) 1.0 else 0.0, hands = if (f > 0.82 ||
                f < 0.1) 1.0 else 0.0, lift = bump(f, 0.45, 0.2), wag = bump(f, 0.08, 0.1) * 1.5, sniff = on(f, 0.9, 1.0))
        },
    )

    /** A flinch when something fails. A shock, then it gathers itself. It pokes the ball of light, and regrets it. */
    val burst = AvatarObject(
        id = "burst",
        elev = 0.3, size = 0.32,
        act = route(4.0, arrayOf(v(0.0, -1.0, 0.45, 0.6), v(0.5, -0.75, 0.2, 0.5), v(1.0, -0.27, 0.03, 0.16), v(1.25, -0.8,
            0.2, 0.5), v(1.9, -1.25, 0.55, 0.5), v(3.0, -1.15, 0.6, 0.7))),
        build = { k ->
            k.add(0.45, g = 1, lit = 1.3, occ = 0.04) { a, b, c, _ ->
                pt.orb(a, b)
                pt.u = 0.9 + 0.25 * c
            }
            k.add(0.55, g = 2, lit = 1.2, col = 1.0) { a, b, c, _ ->
                pt.orb(a, b)
                pt.u = 0.15 + c
            }
        },
        move = move@{ t ->
            val c = t % 4
            val s = c - 1
            val b = if (s > 0) 1 - exp((-s) * 1.7) else 0.0
            val back = ease((c - 2.7) / 1.2)
            val r0 = 0.27 * (1 + 0.05 * sin(t * 9) * ease(c))
            val R = lerp(r0 * min(1.0, pt.u), pt.u * 1.25, b * (1 - back))
            pt.x = pt.nx * R
            pt.y = pt.ny * R
            pt.z = pt.nz * R
            pt.lit *= if (s > 0) max(0.22, 1.9 * exp((-s) * 1.3)) + back * 0.7 else 1.0
            if (s > 0 && s < 1) {
                pt.col = max(pt.col, 1.4 * (1 - s))
            }
        },
        touch = touch@{ a, p ->
            val c = a % 4
            if (c < 1) {
                Touch(at = v(0.0, 0.0, 0.0), sniff = on(c, 0.2, 0.85), hands = on(c, 0.7, 1.0), one = 1.0, wag = 0.3)
            } else {
                Touch(at = if (c < 2.5) add(p, -0.2, 0.1, 0.25) else v(0.0, 0.0, 0.0), hands = on(c, 1.0, 2.3), nod = bump(c,
                    1.2, 0.15) * 0.8, curl = bump(c, 1.5, 0.4) * 1.2, wag = on(c, 1.0, 1.8) * 1.5, sniff = on(c, 3.0, 4.0))
            }
        },
    )

    /** Streaming a reply. One strip with a half twist,
        and light running along it. It slides along the ribbon and comes back on the other side. */
    val ribbon = AvatarObject(
        id = "ribbon",
        elev = 0.62, size = 0.34,
        act = act@{ a ->
            val q = a * 1.25
            val h = q / 2
            val m = 0.2
            v(cos(q) * (0.8 - sin(h) * m), cos(h) * m, sin(q) * (0.8 - sin(h) * m))
        },
        build = { k ->
            k.add(1.0, occ = 0.13) { a, b, _, _ ->
                val v = b * 2 - 1
                val q = a * TAU
                val w = sign(v) * pow(abs(v), 0.45)
                val h = q / 2
                val r = 0.8 + cos(h) * w * 0.32
                pt.x = cos(q) * r
                pt.z = sin(q) * r
                pt.y = sin(h) * w * 0.32
                pt.nx = (-sin(h)) * cos(q)
                pt.ny = cos(h)
                pt.nz = (-sin(h)) * sin(q)
                if (pt.ny < 0) {
                    pt.nx *= -1.0
                    pt.ny *= -1.0
                    pt.nz *= -1.0
                }
                pt.u = q
                pt.v = abs(w)
                pt.lit = 0.55 + 1.1 * ease((abs(w) - 0.75) * 4)
            }
        },
        move = move@{ t ->
            val f = 0.5 + 0.5 * sin(pt.u * 3 - t * 2.4)
            pt.lit *= 0.6 + 0.9 * f * f
            pt.col = 0.7 * f * pt.v
        },
        touch = touch@{ a, _ ->
            val q = a * 1.25
            val r = 0.8
            Touch(at = v(cos(q + 0.18) * r, 0.0, sin(q + 0.18) * r), hands = 0.9, feet = 1.0, curl = 0.6 * sin(a * 2.4),
                sniff = on(fr(a / 4), 0.6, 0.8))
        },
    )

    /** Condensing a long chat, or loading a model. Everything nearby spirals in. It slingshots round the edge,
        as close as it dares. */
    val blackhole = AvatarObject(
        id = "blackhole",
        elev = 0.24, size = 0.32,
        act = act@{ a ->
            val M = a * 1.25
            val e = 0.5
            val q = M + 2 * e * sin(M) + 1.25 * e * e * sin(2 * M)
            val r = 0.88 * (1 - e * e) / (1 + e * cos(q))
            v(cos(q) * r, 0.2 * sin(q), sin(q) * r)
        },
        build = { k ->
            k.ball(0.12, v(0.0, 0.0, 0.0), 0.33, lit = 0.0, occ = 0.8, size = 1.6)
            k.add(0.5, g = 1, occ = 0.05) { a, b, _, _ ->
                pt.u = lerp(0.44, 1.25, a * a)
                pt.v = b * TAU
                pt.lit = 1.9 - pt.u
                pt.col = clamp(1.5 - (pt.u - 0.42) * 2.2, 0.0, 1.4)
                pt.y = (fr(a * 91) - 0.5) * 0.03
            }
            k.add(0.14, col = 0.9) { a, b, _, _ ->
                val t = a * PI
                val r = lerp(0.4, 0.56, pow(b, 1.8))
                pt.x = cos(t) * r
                pt.y = sin(t) * r
                pt.lit = 1.5 - (r - 0.4) * 5
            }
            k.add(0.05, col = 0.9, lit = 0.7) { a, b, _, _ ->
                val t = a * PI
                val r = 0.4 + 0.06 * b
                pt.x = cos(t) * r
                pt.y = (-sin(t)) * r
            }
            k.ring(0.07, v(0.0, 0.0, 0.0), 0.365, 'z', lit = 1.7, col = 1.5)
            k.add(0.12, g = 2, col = 0.7, size = 0.7) { a, b, _, _ ->
                pt.u = a
                pt.v = b * TAU
            }
        },
        move = move@{ t ->
            if (pt.g == 1) {
                val a = pt.v + t * 1.2 * pow(0.44 / pt.u, 1.5)
                pt.x = cos(a) * pt.u
                pt.z = sin(a) * pt.u
                pt.lit *= 1 + 0.5 * sin(a + 1)
            } else if (pt.g == 2) {
                val q = fr(pt.u + t * 0.2)
                val r = lerp(1.3, 0.36, pow(q, 0.8))
                val a = pt.v + q * 7
                pt.x = cos(a) * r
                pt.z = sin(a) * r
                pt.y = 0.12 * (1 - q) * sin(a * 2)
                pt.lit = 1.2 * sin(q * PI)
            }
        },
        touch = touch@{ _, p ->
            val r = len(p)
            Touch(at = v(0.0, 0.0, 0.0), hands = if (r < 0.75) 1.0 else 0.0, one = 1.0, wag = if (r < 0.8) 1.5 else 0.3,
                sniff = on(r, 0.95, 1.4), curl = 0.4)
        },
    )

    /** Finished, all is well. It opens when the work is done. It circles like a bee, dives in, and scatters the pollen. */
    val bloom = AvatarObject(
        id = "bloom",
        elev = 0.7, size = 0.31,
        act = route(7.0, arrayOf(v(0.0, 0.95, 0.45, 0.3), v(1.0, 0.2, 0.55, 0.95), v(2.0, -0.9, 0.45, 0.35), v(3.0, -0.4,
            0.55, -0.7), v(3.8, 0.2, 0.6, -0.3), v(4.4, 0.02, 0.2, 0.0), v(4.9, 0.0, 0.22, 0.05), v(5.5, 0.35, 0.7, 0.1),
            v(6.3, 0.95, 0.6, -0.25))),
        tick = {
            val c = sc.age % 7
            opn = 1 - 0.55 * exp(-sq((c - 4.6) / 0.45))
            dust = c - 5
        },
        build = { k ->
            k.add(0.78, g = 1, occ = 0.09) { a, b, c, d ->
                val inn = a > 0.68
                val n = if (inn) 6.0 else 8.0
                val i = floor(fr(a * 7.13) * n)
                val e = d < 0.4
                pt.u = i / n * TAU + (if (inn) PI / n else 0.0)
                pt.v = b
                pt.x = if (e) (if (c < 0.5) -1.0 else 1.0) else if (d < 0.5) 0.0 else (c * 2 - 1) * 0.95
                pt.z = if (inn) 1.0 else 0.0
                pt.lit = if (e) 1.3 else if (d < 0.5) 1.1 else 0.6
                pt.col = if (inn) 0.95 else 0.25 * b
            }
            k.add(0.1, col = 1.3) { a, b, c, d ->
                val q = (floor(a * 14) + 0.5) / 14 * TAU
                val r = 0.06 + b * 0.12
                val h = if (b > 0.85) 0.015 else 0.003
                pt.x = cos(q) * r + (c - 0.5) * h * 2
                pt.z = sin(q) * r + (d - 0.5) * h * 2
                pt.y = 0.05 + b * 0.26
                pt.lit = if (b > 0.85) 2.0 else 0.9
            }
            k.add(0.05, g = 2, col = 1.5, size = 0.6) { a, b, _, _ ->
                pt.u = a * TAU
                pt.v = b
                pt.x = fr(a * 17)
            }
            k.line(0.07, arrayOf(v(0.0, 0.0, 0.0), v(0.04, -0.35, 0.02), v(-0.03, -0.7, 0.0), v(0.0, -1.0, 0.03)), lit = 1.0,
                fuzz = 0.02)
        },
        move = move@{ t ->
            if (pt.g == 1) {
                val inn = pt.z
                val q = pt.v
                val L = if (inn != 0.0) 0.6 else 1.0
                val w = (if (inn != 0.0) 0.2 else 0.3) * pow(max(0.0, sin(PI * pow(q, 0.8))), 0.85) * pt.x
                val up = lerp(1.35, if (inn != 0.0) 0.75 else 0.3, opn) + 0.05 * sin(t + pt.u * 3)
                val bend = up - q * 0.5 * opn
                val r = q * L * cos(bend)
                val y = q * L * sin(bend) * 0.9 + abs(pt.x) * 0.07
                val c = cos(pt.u)
                val s = sin(pt.u)
                pt.x = c * r - s * w
                pt.z = s * r + c * w
                pt.y = y
                pt.nx = (-c) * sin(bend)
                pt.ny = cos(bend)
                pt.nz = (-s) * sin(bend)
            } else if (pt.g == 2) {
                val s = dust
                if (s < 0 || s > 2) {
                    pt.lit = 0.0
                }
                val r = (0.1 + 0.6 * pt.v) * sqrt(max(0.0, s))
                pt.y = 0.25 + 0.9 * s * pt.x - 0.35 * s * s
                pt.x = cos(pt.u) * r
                pt.z = sin(pt.u) * r
                pt.lit *= 2 - s
            }
        },
        touch = touch@{ a, _ ->
            val c = a % 7
            Touch(at = v(0.0, 0.2, 0.0), sniff = on(c, 3.4, 4.75) + bump(fr(c), 0.9, 0.12) * on(c, 0.0, 3.0), hands = on(c,
                3.9, 4.9), feet = on(c, 4.2, 4.9), nod = bump(c, 4.85, 0.12) * 0.9 - bump(c, 5.08, 0.12) * 1.3,
                lift = bump(c, 5.1, 0.2) * 0.9, wag = on(c, 4.0, 5.0) * 0.6)
        },
    )

    /** Speaking, in today’s app. Bars of sound, three rows deep. It surfs the crest from end to end. */
    val soundwave = AvatarObject(
        id = "soundwave",
        elev = 0.2, yaw = -0.25, size = 0.33,
        act = act@{ a ->
            val x = 1.15 * sin(a * 0.95)
            v(x, lev(x, a) + 0.11, 0.3 * cos(a * 0.95))
        },
        tick = {
            loud = if (sc.talk) 0.12 + 1.25 * sc.amp else 1.0
        },
        build = { k ->
            k.add(0.82, g = 1, lit = 1.0) { a, b, c, d ->
                pt.u = floor(a * 40)
                pt.v = b * 2 - 1
                pt.z = (floor(c * 3) - 1) * 0.32
                pt.x = (d - 0.5) * 0.03
            }
            k.add(0.18, g = 2, lit = 1.5, col = 1.1) { a, b, _, _ ->
                pt.x = a * 2.6 - 1.3
                pt.y = (b - 0.5) * 0.02
            }
        },
        move = move@{ t ->
            if (pt.g == 1) {
                val x = -1.25 + (pt.u + 0.5) / 40 * 2.5
                val h = lev(x, t - abs(pt.z) * 0.9) * (if (pt.z != 0.0) 0.7 else 1.0) * loud
                pt.y = pt.v * h
                pt.x += x
                pt.lit *= (if (pt.z != 0.0) 0.55 else 1.0) * (0.7 + 0.8 * (if (abs(pt.v) > 0.82) 1.0 else 0.0))
                pt.col = if (abs(pt.v) > 0.82) 0.95 else 0.15
            } else {
                val x = pt.x
                pt.y += 0.22 * (sin(x * 7 - t * 6) * 0.6 + sin(x * 13 + t * 4.3) * 0.3) * (1 - x * x / 1.8)
                pt.z = 0.36
            }
        },
        touch = touch@{ a, p ->
            Touch(at = v(p[0], p[1] - 0.2, p[2]), feet = 1.0, hands = 0.35, curl = 0.8 * sin(a * 2.7), lift = 0.2,
                nod = 0.12 * sin(a * 6))
        },
    )

    /** A sudden result. It strikes, flashes twice, and strikes again. It dodges every strike, just in time. */
    val lightning = AvatarObject(
        id = "lightning",
        elev = 0.2, size = 0.33,
        act = act@{ a ->
            val n = floor(a / BP)
            val f = fr(a / BP)
            val A = hit(n)
            val B = hit(n + 1)
            val g = ease((f - 0.45) / 0.5)
            fun at(H: DoubleArray) = v(H[0] + (if (H[0] > 0) -0.55 else 0.55), -0.55, H[2] * 0.5 + 0.3)
            val p = at(A)
            val q = at(B)
            v(lerp(p[0], q[0], g), -0.55 + 0.55 * sin(g * PI), lerp(p[2], q[2], g) + 0.25 * sin(g * PI))
        },
        build = { k ->
            k.add(0.5, g = 1, lit = 1.3) { a, b, _, _ ->
                pt.u = a
                pt.x = b
            }
            k.add(0.24, g = 2, lit = 1.0, size = 0.65) { a, b, _, _ ->
                pt.u = a
                pt.v = floor(b * 3)
            }
            k.add(0.16, g = 3, lit = 0.9, occ = 0.1, deep = 0.3) { a, b, _, _ ->
                pt.orb(a, b)
                pt.x = pt.nx * 0.95
                pt.z = pt.nz * 0.5
                pt.y = 0.95 + pt.ny * 0.13
            }
            k.add(0.1, g = 4, lit = 1.2, col = 1.0) { a, b, _, _ ->
                pt.u = a * TAU
                pt.v = b
            }
        },
        move = move@{ t ->
            val n = floor(t / BP)
            val f = fr(t / BP)
            val fl = (if (f < 0.05) 1.0 else exp((-(f - 0.05)) * 5)) + 0.8 * exp(-sq((f - 0.16) * 30))
            val A = v((hash(n) - 0.5) * 0.7, 0.95, 0.0)
            val B = hit(n)
            if (pt.g == 1) {
                bolt(pt.u, n, A, B)
                pt.lit *= 0.22 + 1.7 * fl
                pt.col = 1.5 * min(1.0, fl)
            } else if (pt.g == 2) {
                val b = pt.v
                val q = pt.u
                val t0 = 0.22 + 0.2 * b
                bolt(t0, n, A, B)
                val s = v(pt.x, pt.y, pt.z)
                val e = v(s[0] + (hash(n * 3 + b) - 0.5) * 1.1, s[1] - 0.5, s[2] + (hash(n * 5 + b) - 0.5) * 0.8)
                bolt(q, n + b * 9 + 1, s, e)
                pt.lit *= (0.15 + 1.1 * fl) * (1 - q * 0.7)
                pt.col = fl
            } else if (pt.g == 3) {
                pt.lit *= 0.5 + 1.2 * fl
            } else {
                val r = f * 0.6 * (0.9 + 0.1 * pt.v)
                pt.x = B[0] + cos(pt.u) * r
                pt.z = B[2] + sin(pt.u) * r
                pt.y = B[1]
                pt.lit *= 1.4 * exp((-f) * 4)
            }
        },
        touch = touch@{ a, _ ->
            val n = floor(a / 1.6)
            val f = fr(a / 1.6)
            val H = hit(n + (if (f > 0.4) 1.0 else 0.0))
            Touch(at = if (f < 0.4) v(H[0], -0.9, H[2]) else v(H[0] * 0.4, 0.95, 0.0), feet = on(f, 0.3, 0.55),
                hands = if (f < 0.25) 1.0 else 0.0, wag = on(f, 0.4, 0.95) * 1.6, nod = bump(f, 0.05, 0.05) * 0.8,
                sniff = on(f, 0.25, 0.4))
        },
    )

    /** Choosing between options. Electrons trail light around a packed core. It becomes the fourth electron and races the others. */
    val atom = AvatarObject(
        id = "atom",
        elev = 0.15, size = 0.31,
        act = act@{ a ->
            orbit(1.5, a * 2.1, a)
        },
        build = { k ->
            k.add(0.3, lit = 1.3, occ = 0.2, g = 1) { a, b, c, _ ->
                val n = floor(a * 14)
                val z = 1 - 2 * (n + 0.5) / 14
                val q = n * 2.39996
                val r = sqrt(1 - z * z)
                pt.orb(b, c)
                pt.x = r * cos(q) * 0.13 + pt.nx * 0.065
                pt.y = r * sin(q) * 0.13 + pt.ny * 0.065
                pt.z = z * 0.13 + pt.nz * 0.065
                pt.col = if (n % 2 != 0.0) 0.05 else 1.0
            }
            k.add(0.3, g = 2, lit = 0.5, size = 0.6) { a, b, _, _ ->
                pt.u = floor(a * 3)
                pt.v = b * TAU
            }
            k.add(0.4, g = 3, lit = 1.0) { a, b, c, _ ->
                pt.u = floor(a * 3)
                pt.v = pow(b, 1.6)
                pt.x = c
            }
        },
        move = move@{ t ->
            if (pt.g == 1) {
                val s = 1 + 0.08 * sin(t * 5)
                pt.x *= s
                pt.y *= s
                pt.z *= s
                pt.rotY(t * 0.8)
            } else if (pt.g == 2) {
                val p = orbit(pt.u, pt.v, t)
                pt.x = p[0]
                pt.y = p[1]
                pt.z = p[2]
            } else {
                val k = pt.u
                val q = pt.v
                val j = pt.x * 40
                val p = orbit(k, t * (1.6 + 0.35 * k) + k * 2.1 - q * 1.4, t)
                val h = 0.03 * (if (q < 0.03) 1.0 else 0.0) + 0.008
                pt.x = p[0] + cos(j) * h
                pt.y = p[1] + sin(j) * h
                pt.z = p[2] + sin(j * 1.7) * h
                pt.lit = sq(1 - q) * 2.2 + 0.1
                pt.col = 1.3 * (1 - q)
            }
        },
        touch = touch@{ a, p ->
            val q = orbit(1.0, a * 1.95 + 2.1, a)
            Touch(at = q, hands = if (far(q[0] - p[0], q[1] - p[1], q[2] - p[2]) < 0.7) 1.0 else 0.2, one = 1.0, wag = 0.9,
                sniff = on(fr(a / 5), 0.5, 0.65))
        },
    )

    /** Reaching a server far away. Rings spread across still water. It leaps like a dolphin, and every splash makes rings. */
    val ripples = AvatarObject(
        id = "ripples",
        elev = 0.52, size = 0.36,
        act = act@{ a ->
            val n = floor(a / LT)
            val f = fr(a / LT)
            val A = pond(n)
            val B = pond(n + 1)
            val g = clamp((f - 0.3) / 0.6, 0.0, 1.0)
            v(lerp(A[0], B[0], f), if (g > 0 && g < 1) -0.14 + 0.85 * sin(g * PI) else -0.14 - 0.08 * sin(min(1.0, f / 0.3) *
                PI), lerp(A[1], B[1], f))
        },
        tick = {
            val n = floor(sc.age / LT)
            drops.clear()
            for (j0 in 0 until 3) {
                val j = j0.toDouble()
                for (q in v(0.335, 0.865)) {
                    val i = n - 2 + j
                    val s = sc.age - (i + q) * LT
                    if (s > 0 && s < 4) {
                        val A = pond(i)
                        val B = pond(i + 1)
                        drops += v(lerp(A[0], B[0], q), lerp(A[1], B[1], q), s)
                    }
                }
            }
        },
        build = { k ->
            k.add(0.88, g = 1, occ = 0.07, deep = 0.25) { a, b, _, _ ->
                val r = sqrt(b) * 1.15
                val t = a * TAU
                pt.x = cos(t) * r
                pt.z = sin(t) * r
                pt.ny = 1.0
                pt.lit = 0.5 * (1.25 - r * 0.7)
            }
            k.add(0.07, g = 2, lit = 1.6, col = 1.2, size = 0.6) { a, b, c, _ ->
                pt.u = a * TAU
                pt.v = b
                pt.x = c
            }
            k.ring(0.05, v(0.0, 0.0, 0.0), 1.16, 'y', lit = 0.7)
        },
        move = move@{ t ->
            if (pt.g == 1) {
                var h = 0.012 * sin(pt.x * 6 + t * 1.4) + 0.01 * sin(pt.z * 8 - t)
                var g = 0.0
                for (o in drops) {
                    val s = o[2]
                    val d = far(pt.x - o[0], pt.z - o[1])
                    val q = d - s * 0.5
                    val w = exp(-sq(q * 6)) * exp((-s) * 0.75)
                    h += 0.12 * cos(q * 20) * w
                    g += w
                }
                pt.y = h
                pt.lit *= 1 + 12 * max(0.0, h)
                pt.col = clamp(g * 0.8 * (if (h > 0.02) 1.0 else 0.2), 0.0, 1.0)
            } else if (pt.g == 2) {
                val e = newest()
                if (e[2] > 0.8) {
                    pt.lit = 0.0
                    pt.x = 0.0
                    return@move
                }
                val s = e[2]
                val r = (0.1 + 0.35 * pt.v) * s
                pt.y = (1.1 + 0.8 * pt.x) * s - 2.4 * s * s
                pt.x = e[0] + cos(pt.u) * r
                pt.z = e[1] + sin(pt.u) * r
                if (pt.y < 0) {
                    pt.lit = 0.0
                }
            }
        },
        touch = touch@{ a, p ->
            val g = clamp((fr(a / 2.1) - 0.3) / 0.6, 0.0, 1.0)
            Touch(at = add(p, 0.0, if (g > 0.5) -0.6 else 0.6, 0.0), hands = if (g > 0.55) 1.0 else 0.0,
                wag = if (g < 0.35) 1.6 else 0.2, lift = bump(g, 0.5, 0.2) * 0.9, sniff = if (g == 0.0) 0.7 else 0.0)
        },
    )

    /** Juggling many things at once. Eight arms, each with its own idea. They play tag, and the nearest arms reach for it. */
    val octopus = AvatarObject(
        id = "octopus",
        elev = 0.42, size = 0.27,
        act = act@{ a ->
            v(cos(a * 1.15) * (0.82 + 0.15 * sin(a * 2.3)), -0.15 + 0.5 * sin(a * 0.9), sin(a * 1.15) * (0.82 + 0.15 *
                sin(a * 2.3)))
        },
        build = { k ->
            k.add(0.34, lit = 1.1, occ = 0.2, g = 1, col = 0.12) { a, b, _, _ ->
                pt.orb(a, b)
                val t = pt.ny
                pt.x = pt.nx * 0.33 * (1 - 0.15 * t)
                pt.z = pt.nz * 0.33 * (1 - 0.15 * t) - 0.05 * t
                pt.y = 0.48 + t * 0.42
            }
            k.add(0.05, lit = 1.7, col = 1.5, g = 1) { a, b, c, _ ->
                val s = if (a < 0.5) -1.0 else 1.0
                pt.orb(b, c)
                pt.x = s * 0.17 + pt.nx * 0.05
                pt.y = 0.24 + pt.ny * 0.05
                pt.z = 0.27 + pt.nz * 0.05
            }
            k.add(0.61, g = 2, lit = 0.9, occ = 0.12) { a, b, c, d ->
                pt.u = floor(a * 8)
                pt.v = pow(b, 0.85)
                pt.x = c * TAU
                pt.z = d
            }
        },
        move = move@{ t ->
            val pu = 0.5 + 0.5 * sin(t * 1.8)
            val up = 0.06 * sin(t * 1.8 - 1)
            if (pt.g == 1) {
                pt.x *= 1 - 0.05 * pu
                pt.z *= 1 - 0.05 * pu
                pt.y = pt.y + up
            } else {
                val k = pt.u
                val q = pt.v
                val c = pt.x
                val a = k / 8 * TAU + 0.2 + 0.35 * q * sin(t * 1.1 - q * 3 + k * 1.7)
                val r = 0.2 + 1.02 * q * (0.85 + 0.15 * pu) - 0.15 * q * q
                val w = 0.06 * (1 - q * 0.85)
                val su = pt.z > 0.8 && fr(q * 15) > 0.8
                pt.nx = cos(a) * cos(c)
                pt.ny = sin(c)
                pt.nz = sin(a) * cos(c)
                pt.x = cos(a) * r + pt.nx * w
                pt.z = sin(a) * r + pt.nz * w
                pt.y = 0.14 + up - 0.95 * q + 0.62 * q * q + 0.2 * q * sin(t * 1.8 - q * 4 + k * 1.3) + pt.ny * w
                val n = nearby(7.0) * q * q * 0.3
                pt.x += (sc.ax - pt.x) * n
                pt.y += (sc.ay - pt.y) * n
                pt.z += (sc.az - pt.z) * n
                pt.lit *= 1.1 - q * 0.4 + (if (su) 0.9 else 0.0)
                pt.col = if (su) 1.0 else 0.1 + 0.3 * q
            }
        },
        touch = touch@{ a, p ->
            val k = round(atan2(p[2], p[0]) / (PI / 4)) * PI / 4
            Touch(at = v(cos(k) * 0.62, -0.3, sin(k) * 0.62), hands = 1.0, pat = 0.8, one = if (fr(a / 6) > 0.5) 1.0 else
                0.0, sniff = on(fr(a / 4), 0.3, 0.5), curl = 0.8 * sin(a * 2), wag = 0.4)
        },
    )

    /** Simple, for when nothing fits. A lit ball that spins and bounces. It keeps the ball up with its nose. */
    val sphere = AvatarObject(
        id = "sphere",
        elev = 0.15, size = 0.36,
        act = act@{ a ->
            val f = fr(a / ST)
            v(0.2 * sin(a * 1.7), -0.78 + 0.1 * cos(f * TAU), 0.2 * cos(a * 1.7))
        },
        tick = {
            val f = fr(sc.age / ST)
            by = -0.18 + 0.8 * arc(f)
            sq = 1 - 0.2 * exp((-f) * 9) - 0.12 * exp((-(1 - f)) * 14)
        },
        build = { k ->
            k.ball(1.0, v(0.0, 0.0, 0.0), 0.45, lit = 1.25, occ = 0.22)
        },
        move = move@{ t ->
            val c = fr(atan2(pt.z, pt.x) / TAU * 3 + pt.y * 0.8)
            pt.col = if (c < 0.3) 0.95 else 0.03
            pt.rotY(t * 1.1)
            pt.rotZ(0.4)
            pt.x /= sqrt(sq)
            pt.z /= sqrt(sq)
            pt.y = pt.y * sq + by
        },
        touch = touch@{ a, _ ->
            val f = fr(a / 1.25)
            Touch(at = v(0.0, by - 0.3, 0.0), hands = if (f < 0.1 || f > 0.86) 1.0 else 0.0, wag = bump(f, 0.5, 0.2),
                nod = bump(f, 0.04, 0.07) * 0.7, feet = 0.0, curl = 0.5 * sin(a * 1.7))
        },
    )

    /** Learning or studying something. Two strands turn, joined by rungs. It slides down the groove between the strands. */
    val helix = AvatarObject(
        id = "helix",
        elev = 0.15, size = 0.33,
        act = act@{ a ->
            val c = a % HL
            if (c < 3.9) {
                val y = 1 - 2 * c / 3.9
                val q = HX(y, a) + PI / 2
                return@act v(cos(q) * 0.5, y, sin(q) * 0.5)
            }
            val g = (c - 3.9) / (HL - 3.9)
            val e = a - c
            val s = HX(-1.0, e + 3.9) + PI / 2
            val f = HX(1.0, e + HL) + PI / 2
            val d = s + atan2(sin(f - s), cos(f - s)) * ease(g)
            val r = 0.5 + 0.55 * sin(g * PI)
            v(cos(d) * r, lerp(-1.0, 1.0, ease(g)), sin(d) * r)
        },
        build = { k ->
            k.add(0.6, lit = 1.2, occ = 0.14) { a, b, c, _ ->
                val y = a * 2.1 - 1.05
                val q = HX(y, 0.0) + (if (b < 0.5) 0.0 else PI)
                val w = c * TAU
                pt.nx = cos(q) * cos(w)
                pt.ny = sin(w)
                pt.nz = sin(q) * cos(w)
                pt.x = cos(q) * 0.5 + pt.nx * 0.045
                pt.y = y + pt.ny * 0.045
                pt.z = sin(q) * 0.5 + pt.nz * 0.045
                pt.col = if (b < 0.5) 0.05 else 0.95
            }
            k.add(0.4, lit = 1.1, size = 0.7, fuzz = 0.01) { a, b, _, _ ->
                val y = (floor(a * 20) + 0.5) / 20 * 2.1 - 1.05
                val q = HX(y, 0.0)
                val r = (b * 2 - 1) * 0.48
                pt.x = cos(q) * r
                pt.z = sin(q) * r
                pt.y = y
                pt.col = if (b > 0.5) 0.05 else 0.9
            }
        },
        move = move@{ t ->
            pt.rotY((-t) * 0.6)
        },
        touch = touch@{ a, p ->
            val c = a % 5.4
            if (c < 3.9) {
                Touch(at = v(p[0] * 0.6, p[1] - 0.1, p[2] * 0.6), hands = 1.0, feet = 1.0, pat = 0.8, curl = 0.6,
                    sniff = on(c, 1.5, 2.1))
            } else {
                Touch(at = v(0.0, 1.0, 0.0), wag = 1.5)
            }
        },
    )

    /** Untangling a problem. A tube tied in a knot,
        with light running through it. It shoots through the tube like a water slide. */
    val knot = AvatarObject(
        id = "knot",
        elev = 0.2, size = 0.2,
        act = act@{ a ->
            turned(knot(a * 0.8), a * 0.25)
        },
        build = { k ->
            k.add(1.0, lit = 0.8, occ = 0.07) { a, b, _, _ ->
                val q = a * TAU
                val c = knot(q)
                val d = knot(q + 0.01)
                val T = vec { j -> d[j] - c[j] }
                val l = len(T)
                val n = v(T[1] / l, (-T[0]) / l, 0.0)
                val m = len(n)
                val N = n.each { v -> v / m }
                val U = v(T[1] * N[2] - T[2] * N[1], T[2] * N[0] - T[0] * N[2], T[0] * N[1] - T[1] * N[0]).each { v -> v / l }
                val w = b * TAU
                val Z = vec { j -> N[j] * cos(w) + U[j] * sin(w) }
                pt.nx = Z[0]
                pt.ny = Z[1]
                pt.nz = Z[2]
                pt.x = c[0] + pt.nx * 0.078
                pt.y = c[1] + pt.ny * 0.078
                pt.z = c[2] + pt.nz * 0.078
                pt.u = q
            }
        },
        move = move@{ t ->
            val d = gone(t * 0.8, pt.u, TAU)
            val w = exp((-d) * 1.6)
            val f = 0.5 + 0.5 * sin(pt.u * 6 - t * 2.5)
            pt.lit *= 0.6 + 0.5 * f + 1.5 * w
            pt.col = clamp(w + 0.25 * f, 0.0, 1.0)
            pt.rotY(t * 0.25)
        },
        touch = touch@{ a, p ->
            Touch(at = mul(p, 1.12), hands = 0.9, feet = 0.9, pat = 1.0, wag = 0.8, sniff = on(fr(a / 3.9), 0.2, 0.35))
        },
    )

    /** A quiet night mode. Curtains of light fold and shimmer. It weaves between the curtains and sets them swaying. */
    val aurora = AvatarObject(
        id = "aurora",
        elev = 0.15, size = 0.35,
        act = act@{ a ->
            val x = 1.1 * sin(a * 0.6)
            v(x, -0.05 + 0.3 * sin(a * 1.1), 0.5 * sin(a * 1.8))
        },
        build = { k ->
            k.add(0.95, g = 1, size = 1.0) { a, b, c, d ->
                pt.v = floor(a * 3)
                pt.u = (floor(b * 44) + 0.5) / 44 * 2.5 - 1.25 + (d - 0.5) * 0.018
                pt.x = pow(c, 1.3)
            }
            k.add(0.05, lit = 0.8, size = 0.5, col = 1.5) { a, b, c, _ ->
                pt.x = (a * 2 - 1) * 1.3
                pt.y = b * 1.1
                pt.z = -c
            }
        },
        move = move@{ t ->
            if (pt.g != 1) {
                pt.lit *= 0.5 + 0.5 * sin(t * 1.7 + pt.x * 50)
                return@move
            }
            val L = pt.v
            val x = pt.u
            val v = pt.x
            pt.z = (L - 1) * 0.36 + 0.13 * sin(x * 3.2 + t * 0.6 + L * 2) + 0.05 * sin(x * 7 - t * 0.9)
            pt.y = -0.62 + 0.14 * sin(x * 2.1 + t * 0.35 + L * 2) + v * (1.15 + 0.25 * sin(x * 3 + L * 1.7))
            pt.x = x + 0.07 * sin(pt.y * 3.5 + t * 0.7 + L * 2.3)
            val w = exp((-sq(pt.x - sc.ax)) * 9) * exp((-sq(pt.z - sc.az)) * 7)
            pt.z += (if (pt.z > sc.az) 1.0 else -1.0) * 0.16 * w * (1 - v * 0.5)
            pt.lit = (1.5 * pow(1 - v, 1.2) + 1.9 * exp((-v) * 26)) * (0.5 + 0.6 * sq(0.5 + 0.5 * sin(x * 21 - t * 1.2 + L *
                4))) * (1 + w)
            pt.col = clamp(v * 1.2 - 0.1 + 0.3 * w, 0.0, 1.0)
        },
        touch = touch@{ a, p ->
            Touch(at = v(p[0] + 0.28 * sign(cos(a * 0.6)), p[1] - 0.05, p[2] * 1.2), hands = 1.0, pat = 1.0, curl = 0.9 *
                sin(a * 1.8), sniff = on(fr(a / 6), 0.4, 0.55))
        },
    )

    /** Turning over an idea. A pendulum draws, and old strokes fade. It is the pen: it draws with its nose. */
    val harmonograph = AvatarObject(
        id = "harmonograph",
        elev = 0.1, size = 0.3,
        act = act@{ a ->
            pend(a * 0.55, a)
        },
        build = { k ->
            k.add(1.0, lit = 1.2, fuzz = 0.004, size = 0.75) { a, _, _, _ ->
                pt.u = a
                pt.col = if (a < 0.1) 1 - a * 10 else 0.0
            }
        },
        move = move@{ t ->
            val u = pt.u
            val x = pt.x
            val y = pt.y
            val z = pt.z
            val e = pow(u, 1.2) * 24
            val p = pend(t * 0.55 - e, t)
            val d = exp(-0.011 * e)
            pt.x = p[0] * d + x
            pt.y = p[1] * d + y
            pt.z = p[2] * d + z
            pt.lit *= pow(1 - u, 1.3) * 1.4
        },
        touch = touch@{ a, p ->
            Touch(at = v(p[0], p[1] - 0.02, p[2] + 0.1), hands = 1.0, one = 1.0, curl = 0.5 * sin(a * 2), wag = 0.2)
        },
    )

    /** Working in several dimensions. A cube turning through a fourth dimension. It slips from cell to cell as they turn inside out. */
    val tesseract = AvatarObject(
        id = "tesseract",
        elev = 0.2, size = 0.32,
        act = act@{ a ->
            v(1.1 * sin(a * 0.8), 0.28 * sin(a * 1.6), 0.9 * cos(a * 0.8) * sin(a * 0.8) + 0.12)
        },
        tick = {
            for (i0 in 0 until 16) {
                val i = i0.toDouble()
                corners[i] = corner(i0, sc.age)
            }
        },
        build = { k ->
            k.add(0.82, g = 1, lit = 1.0, size = 0.7) { a, b, _, _ ->
                val e = floor(a * 32)
                val m = pow(2.0, floor(e / 8))
                val l = e % 8
                val i = l % m + floor(l / m) * m * 2
                pt.u = i
                pt.v = i + m
                pt.x = b
                pt.col = floor(e / 8) / 3.2
            }
            k.add(0.18, g = 2, lit = 1.6, col = 1.1) { a, b, c, _ ->
                pt.orb(b, c)
                pt.u = floor(a * 16)
            }
        },
        move = move@{ _ ->
            val A = corners[pt.u]
            if (pt.g == 1) {
                val B = corners[pt.v]
                val f = pt.x
                pt.x = lerp(A[0], B[0], f)
                pt.y = lerp(A[1], B[1], f)
                pt.z = lerp(A[2], B[2], f)
            } else {
                pt.x = A[0] + pt.nx * 0.03
                pt.y = A[1] + pt.ny * 0.03
                pt.z = A[2] + pt.nz * 0.03
            }
        },
        touch = touch@{ a, p ->
            var b = v(0.0, 0.0, 0.0)
            var m = 9.0
            for (v in corners) {
                val d = far(v[0] - p[0], v[1] - p[1], v[2] - p[2])
                if (d < m) {
                    m = d
                    b = v
                }
            }
            Touch(at = b, hands = if (m < 0.55) 1.0 else 0.0, feet = if (m < 0.3) 1.0 else 0.0, sniff = on(m, 0.55, 0.8),
                wag = 0.5, curl = 0.5 * sin(a * 2))
        },
    )

    /** Calm focus. Rings of petals turn against each other. It slaloms through the petals, in front and behind. */
    val mandala = AvatarObject(
        id = "mandala",
        elev = 0.12, yaw = -0.3, size = 0.28,
        act = act@{ a ->
            val q = a * 0.85
            v(cos(q) * 0.8, sin(q) * 0.8, 0.26 * sin(q * 8))
        },
        build = { k ->
            k.add(0.2, g = 1, lit = 1.3, col = 1.1, occ = 0.1) { a, b, _, _ ->
                val q = a * TAU
                val r = (0.24 + 0.08 * cos(6 * q)) * (if (b < 0.6) 1.0 else sqrt(fr(b * 9)))
                pt.x = cos(q) * r
                pt.y = sin(q) * r
                pt.z = 0.16
                pt.nz = 1.0
            }
            k.add(0.24, g = 2, lit = 1.2, col = 0.6) { a, b, _, _ ->
                val q = a * TAU
                val r = 0.48 + 0.13 * abs(cos(6 * q))
                pt.x = cos(q) * r
                pt.y = sin(q) * r
                pt.z = 0.07 + (b - 0.5) * 0.05
            }
            k.add(0.38, g = 3, occ = 0.1) { a, b, c, d ->
                val q = (floor(a * 16) + 0.5) / 16 * TAU
                val t = b
                val w = (if (c < 0.6) (if (d < 0.5) -1.0 else 1.0) else d * 2 - 1) * 0.085 * sin(PI * t)
                val r = 0.63 + t * 0.34
                pt.x = cos(q) * r - sin(q) * w
                pt.y = sin(q) * r + cos(q) * w
                pt.z = 0.1 * sin(PI * t)
                pt.nz = 1.0
                pt.lit = if (c < 0.6) 1.3 else 0.6
            }
            k.add(0.18, g = 4, lit = 1.5, col = 1.0) { a, b, c, _ ->
                pt.orb(b, c)
                val q = (floor(a * 24) + 0.5) / 24 * TAU
                pt.x = cos(q) * 1.08 + pt.nx * 0.028
                pt.y = sin(q) * 1.08 + pt.ny * 0.028
                pt.z = pt.nz * 0.028
            }
        },
        move = move@{ t ->
            pt.rotZ(t * v(0.0, 0.35, -0.22, 0.14, -0.09)[pt.g])
            val s = 1 + 0.03 * sin(t * 1.4)
            pt.x *= s
            pt.y *= s
            if (pt.g.toDouble() > 2) {
                val w = exp((-(sq(pt.x - sc.ax) + sq(pt.y - sc.ay))) * 14)
                pt.z -= 0.12 * w * sign(sc.az)
                pt.lit *= 1 + 1.2 * w
            }
        },
        touch = touch@{ a, p ->
            Touch(at = v(p[0] * 0.95 - p[1] * 0.2, p[1] * 0.95 + p[0] * 0.2, 0.0), hands = 1.0, pat = 1.0, curl = 0.7 *
                sin(a * 6.8), sniff = on(fr(a / 7.4), 0.3, 0.4))
        },
    )

    /** A light, playful mood. Wings drawn by one famous curve. It chases the butterfly and never quite catches it. */
    val butterfly = AvatarObject(
        id = "butterfly",
        elev = 0.3, size = 0.31,
        act = act@{ a ->
            val p = fly(a - 0.85)
            val k = 1.75
            v(p[0] * k, p[1] - 0.2, p[2] * k)
        },
        build = { k ->
            k.add(0.84, g = 1, occ = 0.07, size = 0.7) { a, b, c, _ ->
                val t = a * 12 * PI
                val e = exp(cos(t)) - 2 * cos(4 * t) - ipow(sin(t / 12), 5)
                var x = sin(t) * e * 0.145
                var y = cos(t) * e * 0.145
                if (b > 0.6) {
                    val s = sqrt(c)
                    x *= s
                    y *= s
                    pt.lit = 0.7
                } else {
                    pt.lit = 1.5
                }
                pt.x = x
                pt.y = y
                pt.nz = 0.6
                pt.ny = 0.8
                pt.col = clamp(far(x, y) * 1.9 - 0.15, 0.0, 1.0)
            }
            k.line(0.1, arrayOf(v(0.0, 0.15, 0.0), v(0.0, -0.3, 0.0)), lit = 1.6, col = 1.3, fuzz = 0.018, g = 2)
            k.add(0.06, lit = 1.4, col = 1.1, size = 0.6, g = 2) { a, b, _, _ ->
                val s = if (b < 0.5) -1.0 else 1.0
                pt.x = s * (0.015 + a * 0.13)
                pt.y = 0.15 + a * 0.2 + 0.03 * sin(a * 4)
            }
        },
        move = move@{ t ->
            pt.x *= 1.55
            pt.y *= 1.55
            pt.z *= 1.55
            val p = fly(t)
            val v = fly(t + 0.1)
            val flap = 1.15 * pow(abs(sin(t * 5)), 1.3)
            if (pt.g == 1) {
                val s = if (pt.x < 0) -1.0 else 1.0
                val w = abs(pt.x)
                pt.x = w * cos(flap) * s
                pt.z = w * sin(flap)
            }
            val y = pt.y
            val z = pt.z
            pt.y = y * 0.45 + z * 0.85
            pt.z = z * 0.45 - y * 0.85
            pt.rotY(atan2(-(v[0] - p[0]), -(v[2] - p[2])))
            pt.x += p[0]
            pt.y += p[1] + 0.04 * sin(t * 10)
            pt.z += p[2]
        },
        touch = touch@{ a, _ ->
            val c = fr(a / 4)
            Touch(at = fly(a), hands = on(c, 0.3, 0.75), pat = 1.0, sniff = on(c, 0.8, 1.0), wag = on(c, 0.1, 0.6) * 1.4,
                lift = bump(c, 0.5, 0.15) * 0.5)
        },
    )

    val all = listOf(
        aura, iris, eye, flame, galaxy, jellyfish, burst, ribbon, blackhole, bloom, soundwave, lightning, atom,
        ripples, octopus, sphere, helix, knot, aurora, harmonograph, tesseract, mandala, butterfly,
    )
}
