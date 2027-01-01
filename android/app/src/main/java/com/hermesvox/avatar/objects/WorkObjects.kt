package com.hermesvox.avatar.objects

import com.hermesvox.avatar.*
import kotlin.math.*

/**
 * The objects a job calls for: a globe for the web, a book for reading, gears for a build.
 * The object and the path the avatar takes around it share one clock, [Scene.age], so a page
 * turns while it is pulled and a star flashes when it is landed on.
 */
internal class WorkObjects(private val pt: Particle, private val sc: Scene) {
    private val typing = Typing()
    private val pen = Pen()
    private fun land(x: Double, y: Double, z: Double) = sin(x * 3.1 + 1) + sin(y * 4.3 - x * 2 + 0.5) + sin(z * 3.7 + y *
        2.1 + 2) + 0.5 * sin(x * 9 + z * 7)
    private fun bulb(v: Double): DoubleArray {
        val y = v * 1.84 - 0.92
        return v(0.05 + 0.58 * pow(sin(pow(clamp(abs(y) / 0.92, 0.0, 1.0), 0.72) * PI * 0.86), 0.9), y)
    }
    private fun leaf(x: Double, lift: Double) = 0.05 + 0.17 * sin(min(1.0, x * 1.15) * PI * 0.8) * (1 - x * 0.35) + lift
    private fun lineOnPage(r: Double) = 0.5 - r * 0.2
    private fun ridge(x: Double, k: Double) = if (k != 0.0) -0.12 + 0.2 * abs(sin(x * 3.3 + 1)) + 0.09 * sin(x * 9) else
        0.12 + 0.36 * pow(abs(sin(x * 2.2 + 0.5)), 1.3) + 0.05 * sin(x * 13)
    private val PF = arrayOf(v(0.0, 0.3, 0.0, 0.42), v(-0.5, 0.2, 0.05, 0.32), v(0.5, 0.2, 0.0, 0.34), v(-0.2, 0.42, 0.2,
        0.3), v(0.26, 0.44, -0.12, 0.3), v(-0.82, 0.1, 0.0, 0.2), v(0.84, 0.1, 0.02, 0.2))
    private fun hill(x: Double, z: Double) = 0.36 * exp((-(sq(x + 0.45) + sq(z + 0.35))) * 5) + 0.26 * exp((-(sq(x - 0.5) +
        sq(z + 0.15))) * 7) + 0.05 * sin(x * 5 + 1) * sin(z * 4) - 0.1
    private fun bump(x: Double, c: Double, w: Double) = exp(-sq((x - c) / w))
    private fun on(c: Double, a: Double, b: Double) = if (c > a && c < b) 1.0 else 0.0
    private fun mul(p: DoubleArray, k: Double) = v(p[0] * k, p[1] * k, p[2] * k)
    private fun port(q: Double, r: Double): DoubleArray {
        val y = 0.75 - q * 0.18
        val t = q * 2.4
        val m = sqrt(1 - y * y)
        return v(cos(t) * m * r, y * r, sin(t) * m * r)
    }
    private val BEAT = 0.9
    private var starT = DoubleArray(12)
    private val DIVE = 4.6
    private var drop = v(0.0, 0.0, 0.0, 0.0)
    private var level = 0.0
    private fun tankAt(a: Double): DoubleArray {
        val f = fr(a / DIVE)
        val lv = -0.94 + sc.fill * 1.75
        val g = clamp((f - 0.6) / 0.28, 0.0, 1.0)
        val up = if (g > 0 && g < 1) 0.9 * sin(g * PI) else 0.0
        val r = 0.44
        return v(cos(a * 1.5) * r, max(-0.78, lv - 0.3 - 0.22 * sin(PI * min(1.0, f / 0.6))) + up, sin(a * 1.5) * r)
    }
    private val HG = 15.0
    private val RUN = 11.5
    private fun OUT(y: Double) = bulb((clamp(y, -0.92, 0.92) + 0.92) / 1.84)[0]
    private fun flipAt(c: Double) = PI * ease((c - 13) / 1.5)
    private fun pile(o: Double, v: Double): DoubleArray {
        val g = cbrt(o)
        val y = -0.9 + 0.56 * (0.1 + 0.9 * g) * (1 - v)
        return v(min(0.6 * (0.25 + 0.75 * g) * v, OUT(y) * 0.93), y)
    }
    private fun heap(o: Double, v: Double): DoubleArray {
        val y = 0.07 + 0.68 * pow(1 - o, 0.62)
        return v(OUT(y) * 0.92 * v, y)
    }
    private fun funnel(q: Double, a: Double, dr: Double = 0.0): DoubleArray {
        val r = 0.07 + 1 * pow(1 - q, 2.1) + dr
        return v(cos(a) * r, 0.62 - 1.55 * pow(q, 1.35), sin(a) * r)
    }
    private val WH = 6.4
    private fun readAt(sd: Double, g: Double): DoubleArray {
        val k = min(2.0, floor(g * 3))
        val f = g * 3 - k
        val x0 = if (sd < 0) -0.95 else 0.14
        fun z(k: Double) = -0.42 + k * 0.4
        val b = ease((f - 0.78) / 0.22)
        val x = if (f < 0.78) x0 + f / 0.78 * 0.78 else lerp(x0 + 0.78, if (k == 2.0) 0.14 else x0, b)
        return v(x, leaf(abs(x), 0.0) + 0.17 + 0.12 * sin(b * PI), lerp(z(k), if (k == 2.0) (if (sd < 0) z(0.0) else
            z(2.0)) else z(k + 1), b))
    }
    private fun cell(i: Double) = v(-0.84 + i % 7 * 0.28, 0.4 - floor(i / 7) * 0.235)
    private fun handAt(t: Double): Double {
        val n = t / 1.25
        return (-(floor(n) + ease(fr(n) * 1.5))) * PI / 6
    }
    private fun ends(x: Double) = 1 - ease(min(x, 1 - x) * 7)
    private val GA = 1.15
    private val C0 = 0.355
    private val T1 = TAU / GA
    private val T2 = TAU / (GA * 1.5)
    private fun wayAt(q: Double): DoubleArray {
        val n = clamp(q, 0.0, 0.999) * 23
        val i = floor(n)
        val f = n - i
        return vec { j -> lerp(TRAIL[i][j], TRAIL[i + 1][j], f) }
    }
    private val splashes = ArrayList<DoubleArray>()

    /** Searching the web. Each find lights up where it came from. It hops from place to place and lights each one. */
    val globe = AvatarObject(
        id = "globe",
        elev = 0.25, size = 0.36,
        act = act@{ a ->
            val n = a / 1.5 % 16
            val i = floor(n)
            val g = ease((n - i) / 0.85)
            val q = if (n < 8) i + g else 16 - i - g
            turned(port(q, 1.2 + 0.24 * sin(g * PI)), a * 0.3)
        },
        build = { k ->
            k.add(0.62, occ = 0.2, g = 1) { a, b, _, _ ->
                val y = b * 2 - 1
                val r = sqrt(1 - y * y)
                val t = a * TAU
                val x = cos(t) * r
                val z = sin(t) * r
                val l = land(x, y, z) > 0.1
                pt.nx = x
                pt.ny = y
                pt.nz = z
                pt.x = x * 0.95
                pt.y = y * 0.95
                pt.z = z * 0.95
                pt.lit = if (l) 1.35 else 0.3
                pt.deep = if (l) 0.0 else 0.7
                pt.size = if (l) 0.85 else 0.7
            }
            k.add(0.1, lit = 0.7, g = 1, size = 0.55) { a, b, _, _ ->
                val m = floor(a * 12)
                val t = b * TAU
                if (m < 6) {
                    val q = m / 6 * PI
                    pt.x = cos(t) * cos(q)
                    pt.z = cos(t) * sin(q)
                    pt.y = sin(t)
                } else {
                    val y = (m - 8.5) / 3.6
                    val r = sqrt(max(0.0, 1 - y * y))
                    pt.x = cos(t) * r
                    pt.z = sin(t) * r
                    pt.y = y
                }
                pt.nx = pt.x
                pt.ny = pt.y
                pt.nz = pt.z
                pt.x *= 0.96
                pt.y *= 0.96
                pt.z *= 0.96
            }
            k.add(0.13, col = 1.0, lit = 1.6, g = 2) { a, b, c, d ->
                val i = floor(a * 9)
                val q = PLACES[i]
                val h = 0.96 + b * 0.16
                val s = if (b > 0.7) 0.035 else 0.012
                pt.x = q[0] * h + (c - 0.5) * s
                pt.y = q[1] * h + (d - 0.5) * s
                pt.z = q[2] * h + (fr(c * 9) - 0.5) * s
                pt.nx = q[0]
                pt.ny = q[1]
                pt.nz = q[2]
                pt.u = i
            }
            k.add(0.15, lit = 0.9, col = 0.5, size = 0.62, g = 3) { a, b, _, _ ->
                val i = floor(a * 8)
                val A = PLACES[i]
                val B = PLACES[i + 1]
                val x = lerp(A[0], B[0], b)
                val y = lerp(A[1], B[1], b)
                val z = lerp(A[2], B[2], b)
                val h = (0.97 + 0.3 * sin(b * PI)) / far(x, y, z)
                pt.x = x * h
                pt.y = y * h
                pt.z = z * h
                pt.u = i
                pt.v = b
            }
        },
        move = move@{ t ->
            val n = t / 1.5 % 16
            if (pt.g == 2) {
                pt.lit *= 0.3 + 1.3 * exp((-min(gone(n, pt.u - 0.15, 16.0), gone(n, 15.85 - pt.u, 16.0))) * 0.55)
            } else if (pt.g == 3) {
                pt.lit *= 0.2 + 1.3 * exp((-min(gone(n, pt.u + pt.v, 16.0), gone(n, 16 - pt.u - pt.v, 16.0))) * 1.1)
            }
            pt.rotY(t * 0.3)
            if ((pt.nx != 0.0 || pt.ny != 0.0) && pt.z < 0) {
                pt.lit *= 0.45
            }
        },
        touch = touch@{ a, p ->
            val c = fr(a / 1.5)
            val m = len(p)
            Touch(at = mul(p, 1 / m), hands = on(c, 0.6, 0.98), feet = if (c < 0.2 || c > 0.75) 1.0 else 0.0, sniff = on(c,
                0.84, 1.0), lift = if (c < 0.15) 0.5 else 0.0, wag = bump(c, 0.2, 0.15))
        },
    )

    /** Searching files and past chats. The sweep passes, and matches rise. It pounces on every blip the sweep finds. */
    val radar = AvatarObject(
        id = "radar",
        elev = 0.72, size = 0.32,
        act = act@{ a ->
            val n = a / 1.5
            val i = floor(n)
            val f = n - i
            val A = BLIPS[i % 5]
            val B = BLIPS[(i + 1) % 5]
            val g = ease(f * 1.1)
            v(lerp(A[0], B[0], g), lerp(A[1], B[1], g) + 0.1 + 0.42 * sin(PI * min(1.0, f * 1.1)), lerp(A[2], B[2], g))
        },
        build = { k ->
            for (i0 in 1 until 5) {
                val i = i0.toDouble()
                k.ring(0.055 * i, v(0.0, 0.0, 0.0), i * 0.27, 'y', lit = 0.9)
            }
            k.line(0.05, arrayOf(v(-1.08, 0.0, 0.0), v(1.08, 0.0, 0.0)), lit = 0.5)
            k.line(0.05, arrayOf(v(0.0, 0.0, -1.08), v(0.0, 0.0, 1.08)), lit = 0.5)
            k.disc(0.1, v(0.0, -0.005, 0.0), 1.08, 'y', lit = 0.22, deep = 0.4)
            k.turn(0.1, lit = 0.28, deep = 0.6, occ = 0.06) { v -> v(sin(v * PI / 2) * 1.08, -0.4 * cos(v * PI / 2) - 0.02) }
            k.add(0.26, g = 1) { a, b, _, _ ->
                val d = sqrt(b) * 1.07
                val q = a * a * 1.3
                pt.x = cos(q) * d
                pt.z = sin(q) * d
                pt.y = 0.0
                pt.u = a
                pt.lit = 1.5 * pow(1 - a, 1.5)
            }
            k.add(0.1, g = 1, col = 0.2) { a, b, _, _ ->
                pt.x = a * 1.07
                pt.y = b * b * 0.34
                pt.z = 0.0
                pt.lit = 1.1 * (1 - b)
            }
            k.add(0.17, col = 1.0, g = 2, occ = 0.1) { a, b, c, d ->
                val i = floor(a * 5)
                val q = BLIPS[i]
                pt.u = i
                if (b < 0.22) {
                    pt.x = q[0]
                    pt.z = q[2]
                    pt.y = c * q[1]
                    pt.lit = 0.6
                } else {
                    val y = c * 2 - 1
                    val r = sqrt(1 - y * y)
                    val t = d * TAU
                    pt.nx = cos(t) * r
                    pt.ny = y
                    pt.nz = sin(t) * r
                    pt.x = q[0] + pt.nx * 0.065
                    pt.y = q[1] + y * 0.065
                    pt.z = q[2] + pt.nz * 0.065
                    pt.lit = 1.7
                }
            }
        },
        move = move@{ t ->
            if (pt.g == 1) {
                pt.rotY(t * 1.3)
            } else if (pt.g == 2) {
                val q = BLIPS[pt.u]
                val s = gone(t / 1.5, pt.u - 0.08, 5.0) * 1.5
                val k = 1 + 1.3 * exp((-s) * 5) - 0.7 * exp((-sq(s - 0.5)) * 9)
                val dip = 0.2 * exp((-s) * 4) * cos(s * 12)
                if (pt.nx != 0.0 || pt.ny != 0.0) {
                    pt.x = q[0] + pt.nx * 0.065 * k
                    pt.y = q[1] - dip + pt.ny * 0.065 * k
                    pt.z = q[2] + pt.nz * 0.065 * k
                } else {
                    pt.y *= 1 - dip
                }
                pt.lit *= 0.55 + 1.6 * exp((-s) * 1.6)
            }
        },
        touch = touch@{ a, _ ->
            val n = a / 1.5
            val c = fr(n)
            Touch(at = BLIPS[(floor(n) + 1) % 5], hands = on(c, 0.45, 1.0), feet = if (c < 0.15 || c > 0.8) 1.0 else 0.0,
                wag = bump(c, 0.02, 0.16) * 1.6, sniff = on(c, 0.9, 1.0), lift = bump(c, 0.05, 0.12) * 0.7)
        },
    )

    /** Running a command. Lines type themselves as the command runs. It pushes the cursor along,
        then dashes back for the next line. */
    val terminal = AvatarObject(
        id = "terminal",
        elev = 0.12, yaw = -0.32, size = 0.33,
        act = act@{ a ->
            val q = typing.read(a)
            fun y(r: Double) = 0.46 - r * 0.148
            if (q.p < 8) {
                val x = -0.8 + q.c * 1.8
                return@act if (q.f < 0.7) v(x, y(q.r), 0.2) else v(lerp(x, -0.8, q.back), lerp(y(q.r), y(min(7.0, q.r + 1)),
                    q.back), 0.2 + 0.45 * sin(q.back * PI))
            }
            val g = (q.p - 8) / 3
            v(-0.8 + 2 * sq(sin(g * PI)), lerp(-0.58, 0.46, ease(g)), 0.2 - 0.85 * sin(g * TAU))
        },
        build = { k ->
            k.plate(0.1, v(0.0, 0.0, -0.02), v(1.12, 0.0, 0.0), v(0.0, 0.78, 0.0), lit = 0.2, deep = 0.6, occ = 0.25)
            k.box(0.2, v(0.0, 0.0, -0.1), v(1.14, 0.8, 0.08), lit = 0.95)
            k.line(0.06, arrayOf(v(-1.12, 0.58, 0.0), v(1.12, 0.58, 0.0)), lit = 0.8)
            k.add(0.05, lit = 1.2) { a, b, c, _ ->
                val i = floor(a * 3)
                val t = b * TAU
                val d = sqrt(c) * 0.035
                pt.x = -1.0 + i * 0.12 + cos(t) * d
                pt.y = 0.69 + sin(t) * d
                pt.z = 0.01
                pt.col = if (i == 0.0) 1.0 else if (i == 1.0) 1.5 else 0.1
            }
            k.add(0.56, g = 1) { a, b, c, d ->
                val row = floor(a * 8)
                val len = 8 + floor(hash(row + 3) * 24)
                val ch = floor(b * len)
                val px = floor(c * 3)
                val py = floor(d * 5)
                val on = hash(row * 91 + ch * 7 + px * 3.1 + py * 1.7) > 0.42 && hash(row * 13 + ch) > 0.14
                pt.x = -0.86 + ch * 0.056 + px * 0.013
                pt.y = 0.44 - row * 0.148 - py * 0.016
                pt.z = 0.02
                pt.u = row
                pt.v = ch / 32
                pt.lit = if (on) 1.25 else 0.0
                pt.col = if (hash(row + 9) > 0.7 && ch < 9) 1.0 else 0.03
                pt.size = 0.6
            }
            k.add(0.06, col = 1.0, lit = 1.1, size = 0.6, g = 1) { a, b, _, _ ->
                val row = floor(a * 8)
                pt.x = -1.0 + (if (b < 0.5) b * 0.09 else (1 - b) * 0.09)
                pt.y = 0.44 - row * 0.148 - 0.03 + (b - 0.5) * 0.075
                pt.z = 0.02
                pt.u = row
            }
            k.add(0.05, lit = 1.6, col = 1.3, g = 2) { a, b, _, _ ->
                pt.x = a * 0.035
                pt.y = (-b) * 0.08
                pt.z = 0.025
            }
        },
        move = move@{ t ->
            val q = typing.read(t)
            if (pt.g == 1) {
                if (pt.u > q.p || q.p < 8 && pt.u == q.r && pt.v > q.c) {
                    pt.lit = 0.0
                } else if (pt.u == q.r && q.p < 8) {
                    pt.lit *= 1.5
                }
            } else if (pt.g == 2) {
                pt.x += -0.84 + (if (q.p < 8) q.c * 1.8 else 0.0)
                pt.y += 0.45 - q.r * 0.148
                pt.lit *= if (sin(t * 7) > (-0.2)) 1.0 else 0.1
            }
        },
        touch = touch@{ a, p ->
            val q = typing.read(a)
            if (q.p < 8) {
                Touch(at = v(p[0] + 0.16, p[1], 0.02), hands = if (q.f < 0.7) 1.0 else 0.0, pat = 1.0,
                    wag = if (q.f > 0.7) 1.2 else 0.1, lift = if (q.f > 0.7) 0.5 else 0.0)
            } else {
                Touch(at = v(0.0, 0.0, 0.0), sniff = 1.0, wag = 0.4)
            }
        },
    )

    /** Remembering. Thoughts run along the links between memories. It bounces from star to star, and each one rings. */
    val constellation = AvatarObject(
        id = "constellation",
        elev = 0.2, size = 0.3,
        act = act@{ a ->
            val n = a / BEAT
            val i = floor(n)
            val f = n - i
            val A = STARS[STAR_ORDER[i % 10]]
            val B = STARS[STAR_ORDER[(i + 1) % 10]]
            val p = vec { j -> lerp(A[j], B[j], f) }
            val m = len(p) + 0.2
            val h = arc(f) * 0.34
            turned(v(p[0] * (1 + h / m * 0.6), p[1] + 0.12 + h, p[2] * (1 + h / m * 0.6)), a * 0.16)
        },
        tick = {
            for (u0 in 0 until 12) {
                val u = u0.toDouble()
                val k = indexIn(STAR_ORDER, u)
                starT[u] = if (k < 0) 9.0 else gone(sc.age / BEAT, k, 10.0) * BEAT
            }
        },
        build = { k ->
            k.add(0.46, lit = 0.9, size = 0.62, g = 1, fuzz = 0.004) { a, b, _, _ ->
                val i = floor(a * LINKS.size.toDouble())
                val (p, q) = LINKS[i]
                val A = STARS[p]
                val B = STARS[q]
                pt.x = lerp(A[0], B[0], b)
                pt.y = lerp(A[1], B[1], b)
                pt.z = lerp(A[2], B[2], b)
                pt.u = i
                pt.v = b
            }
            k.add(0.44, lit = 1.5, g = 2, occ = 0.14) { a, b, c, d ->
                val i = floor(a * 12)
                val A = STARS[i]
                val R = (if (i % 3 != 0.0) 0.055 else 0.085) * (if (d < 0.5) 1.0 else 1 + 2.4 * ipow(d, 5))
                val y = b * 2 - 1
                val r = sqrt(1 - y * y)
                val t = c * TAU
                pt.nx = cos(t) * r
                pt.ny = y
                pt.nz = sin(t) * r
                pt.x = A[0] + pt.nx * R
                pt.y = A[1] + y * R
                pt.z = A[2] + pt.nz * R
                pt.u = i
                pt.col = if (i % 3 != 0.0) 0.2 else 1.0
            }
            k.add(0.1, lit = 0.5, size = 0.5) { a, b, c, _ ->
                pt.x = (a * 2 - 1) * 1.25
                pt.y = (b * 2 - 1) * 1.1
                pt.z = (c * 2 - 1) * 1.1
            }
        },
        move = move@{ t ->
            if (pt.g == 1) {
                val (a, b) = LINKS[pt.u]
                val sa = starT[a]
                val sb = starT[b]
                val w = max(exp((-sq(pt.v - sa * 1.4)) * 30), exp((-sq(1 - pt.v - sb * 1.4)) * 30))
                pt.lit *= 0.42 + 2.2 * w
                pt.col = w
            } else if (pt.g == 2) {
                val s = starT[pt.u]
                val d = 0.13 * exp((-s) * 3.2) * cos(s * 15)
                val g = 1 + 0.7 * exp((-s) * 5)
                val A = STARS[pt.u]
                pt.x = A[0] + (pt.x - A[0]) * g
                pt.y = A[1] + (pt.y - A[1]) * g - d
                pt.z = A[2] + (pt.z - A[2]) * g
                pt.lit *= 0.6 + 1.8 * exp((-s) * 2)
            }
            pt.rotY(t * 0.16)
        },
        touch = touch@{ a, _ ->
            val n = a / BEAT
            val c = fr(n)
            val i = floor(n) + (if (c > 0.4) 1.0 else 0.0)
            Touch(at = turned(STARS[STAR_ORDER[i % 10]], a * 0.16), hands = on(c, 0.55, 0.97), feet = if (c < 0.22 || c > 0.8) 1.0 else
                0.0, lift = bump(c, 0.5, 0.2) * 0.8, wag = bump(c, 0.12, 0.12) * 1.2)
        },
    )

    /** A long job. The water rises as the job runs. It dives, builds up speed and leaps clear of the water. */
    val tank = AvatarObject(
        id = "tank",
        elev = 0.24, size = 0.3,
        act = act@{ a ->
            tankAt(a)
        },
        tick = {
            val c = floor(sc.age / DIVE) * DIVE
            val t1 = c + DIVE * (0.6 + 0.28 * 0.11)
            val t2 = c + DIVE * (0.6 + 0.28 * 0.89)
            splashes.clear()
            level = -0.94 + sc.fill * 1.75
            for (e in v(t1, t2, t2 - DIVE)) {
                val p = tankAt(e)
                if (sc.age > e) {
                    splashes += v(e, p[0], p[1], p[2])
                }
            }
            val e = if (sc.age > t2) t2 else t2 - DIVE
            val p = tankAt(e)
            drop = v(e, p[0], p[1], p[2])
        },
        build = { k ->
            for (y in v(-0.95, 0.95)) {
                k.ring(0.07, v(0.0, y, 0.0), 0.85, 'y', lit = 1.1)
                k.ring(0.035, v(0.0, y, 0.0), 0.8, 'y', lit = 0.7)
            }
            k.turn(0.1, lit = 0.3, deep = 0.2, occ = 0.03) { v -> v(0.85, -0.95 + v * 1.9) }
            for (q in v(0.6, 2.4, 4.4)) {
                k.line(0.022, arrayOf(v(cos(q) * 0.85, -0.95, sin(q) * 0.85), v(cos(q) * 0.85, 0.95, sin(q) * 0.85)), lit = 0.7)
            }
            k.add(0.05, lit = 1.0, col = 1.4, size = 0.6) { a, b, _, _ ->
                val i = floor(a * 9)
                val q = 0.9 + b * (if (i % 2 != 0.0) 0.16 else 0.3)
                pt.x = cos(q) * 0.86
                pt.z = sin(q) * 0.86
                pt.y = -0.75 + i * 0.19
            }
            k.add(0.4, lit = 0.55, deep = 0.25, occ = 0.05, g = 1) { a, b, c, _ ->
                val t = a * TAU
                val d = sqrt(b) * 0.8
                pt.x = cos(t) * d
                pt.z = sin(t) * d
                pt.y = c
                pt.nx = cos(t) * d
                pt.nz = sin(t) * d
                pt.ny = 0.5
                pt.v = c
            }
            k.add(0.17, lit = 1.25, col = 0.12, occ = 0.1, g = 2) { a, b, _, _ ->
                val t = a * TAU
                val d = sqrt(b) * 0.82
                pt.x = cos(t) * d
                pt.z = sin(t) * d
                pt.u = d
            }
            k.add(0.06, lit = 1.4, col = 1.5, size = 0.55, g = 3) { a, b, c, _ ->
                val i = floor(a * 16)
                val y = b * 2 - 1
                val r = sqrt(1 - y * y)
                val t = c * TAU
                val R = 0.02 + hash(i) * 0.025
                pt.x = cos(t) * r * R
                pt.y = y * R
                pt.z = sin(t) * r * R
                pt.u = i
            }
        },
        move = move@{ t ->
            val h = sc.fill * 1.75
            var w = 0.018 * sin(pt.x * 7 + t * 2.2) + 0.014 * sin(pt.z * 9 - t * 1.7)
            if (pt.g == 1 || pt.g == 2) {
                for (p in splashes) {
                    val s = t - p[0]
                    val d = far(pt.x - p[1], pt.z - p[3])
                    w += 0.13 * sin(d * 17 - s * 11) * exp((-s) * 1.9) * exp((-d) * 1.6)
                }
            }
            if (pt.g == 1) {
                val y = pt.y
                pt.y = -0.94 + y * h + w * y
                pt.lit *= 0.6 + 0.6 * y + 0.5 * max(0.0, sin(pt.x * 6 + t) + sin(pt.z * 7 - t * 0.8) - 1)
            } else if (pt.g == 2) {
                pt.y = -0.94 + h + w * 1.3
                pt.lit *= 1 + 6 * abs(w)
            } else if (pt.g == 3) {
                if (pt.u < 9) {
                    val e = drop
                    val s = t - e[0]
                    val a = pt.u * 0.7 + pt.x * 60
                    val v = 0.25 + 0.4 * hash(pt.u + 3)
                    pt.x = pt.x * 0.7 + e[1] + cos(a) * s * v
                    pt.z = pt.z * 0.7 + e[3] + sin(a) * s * v
                    pt.y = pt.y * 0.7 + level + (1.1 + 0.9 * hash(pt.u)) * s - 2.3 * s * s
                    if (s > 0.9 || pt.y < level - 0.02) {
                        pt.lit = 0.0
                    }
                } else {
                    val q = fr(t * 0.16 * (1 + hash(pt.u)) + hash(pt.u + 5))
                    val a = pt.u * 2.4
                    val d = 0.55 * hash(pt.u + 2)
                    pt.x += cos(a) * d + 0.03 * sin(t * 3 + pt.u)
                    pt.z += sin(a) * d
                    pt.y += -0.92 + q * h
                    pt.lit *= min(1.0, (1 - q) * 12)
                }
            }
        },
        touch = touch@{ a, p ->
            val f = fr(a / 4.6)
            if (f < 0.3) {
                Touch(at = v(p[0] * 0.7, -0.94, p[2] * 0.7), sniff = on(f, 0.08, 0.28), hands = on(f, 0.08, 0.28) * 0.6,
                    pat = 1.0)
            } else {
                Touch(at = v(p[0] * 0.5, p[1] + 0.6, p[2] * 0.5), wag = on(f, 0.42, 0.66) * 1.7, hands = on(f, 0.72, 0.9),
                    lift = bump(f, 0.75, 0.08) * 0.8)
            }
        },
    )

    /** Waiting for something. Sand runs from one side to the other, then the glass turns over. It winds down with the sand,
        then tips the glass over to start again. */
    val hourglass = AvatarObject(
        id = "hourglass",
        elev = 0.2, size = 0.34,
        act = act@{ a ->
            val c = a % HG
            val w = c * 1.35
            val d = v(cos(w) * 0.98, lerp(0.82, -0.75, clamp((c - 0.8) / 11, 0.0, 1.0)), sin(w) * 0.98)
            val top = v(0.62, 1.12, 0.12)
            if (c > 11.8 && c < 13) {
                val g = ease((c - 11.8) / 1.2)
                val m = 1 + 0.5 * sin(g * PI)
                return@act v(lerp(d[0], top[0], g) * m, lerp(d[1], top[1], g), lerp(d[2], top[2], g) * m)
            }
            if (c >= 13) {
                val f = flipAt(c)
                return@act v(top[0] * cos(f) - top[1] * sin(f), top[0] * sin(f) + top[1] * cos(f), 0.12 + 0.25 * sin(f))
            }
            if (c < 0.9) {
                val g = ease(c / 0.9)
                return@act v(lerp(-0.62 - 0.5 * sin(g * PI), d[0], g), lerp(-1.12, d[1], g), lerp(0.12, d[2], g))
            }
            d
        },
        build = { k ->
            for (y in v(-0.98, 0.98)) {
                k.ring(0.06, v(0.0, y, 0.0), 0.74, 'y', lit = 1.0, g = 2)
                k.disc(0.04, v(0.0, y, 0.0), 0.74, 'y', lit = 0.4, g = 2)
            }
            for (q in v(0.7, PI - 0.7, PI + 0.7, -0.7)) {
                k.line(0.026, arrayOf(v(cos(q) * 0.68, -0.98, sin(q) * 0.68), v(cos(q) * 0.68, 0.98, sin(q) * 0.68)),
                    lit = 0.9, g = 2)
            }
            k.turn(0.24, profile = { q -> bulb(q) }, lit = 0.6, occ = 0.05, g = 2)
            k.add(0.42, col = 0.95, lit = 1.15, g = 1, occ = 0.1) { a, b, c, d ->
                pt.u = a * TAU
                pt.v = sqrt(b)
                pt.y = c
                pt.x = d
            }
        },
        move = move@{ t ->
            val n = floor(t / HG)
            val c = t - n * HG
            val turn = flipAt(c)
            val U = if (n % 2 != 0.0) PI - pt.u else pt.u
            if (pt.g == 2) {
                pt.rotZ(turn + n * PI)
                return@move
            }
            val o = pt.y
            val v = pt.v
            val j = pt.x
            val T = heap(o, v)
            val E = pile(o, v)
            val s = c - 1 - o * RUN
            var r: Double
            var y: Double
            if (s < 0) {
                val at1 = T
                r = at1[0]
                y = at1[1]
                if (n != 0.0 && c < 0.8) {
                    val g = ease(c / 0.8)
                    val R = lerp(E[0], r, g)
                    pt.x = cos(U) * R
                    pt.z = sin(U) * R
                    pt.y = lerp(-E[1], y, g)
                    return@move
                }
            } else if (s < 0.55) {
                val g = ease(s / 0.55)
                y = lerp(T[1], 0.0, g)
                r = min(T[0] * (1 - g) + 0.018, OUT(y) * 0.9)
                pt.lit *= 1.2
            } else {
                val f = s - 0.55
                val land = E[1] + 0.1 * v
                val y1 = 0 - 0.5 * f - 1.9 * f * f
                if (y1 > land) {
                    y = y1
                    r = 0.014 + 0.012 * j
                    pt.lit *= 1.7
                    pt.size = 0.6
                    pt.col = 1.2
                } else {
                    val fall = (-0.5 + sqrt(0.25 - 7.6 * land)) / 3.8
                    val g = ease((f - fall) / 0.3)
                    r = lerp(0.02, E[0], g)
                    y = lerp(land, E[1], g)
                }
            }
            pt.x = cos(U) * r
            pt.z = sin(U) * r
            pt.y = y
            if (s < 0 || s > 1.4) {
                pt.lit *= 0.55 + 0.55 * v
            }
            if (turn != 0.0) {
                pt.rotZ(turn)
            }
        },
        touch = touch@{ a, p ->
            val c = a % 15
            if (c > 12.4 && c < 14.6) {
                return@touch Touch(at = mul(p, 0.72), hands = 1.0, feet = 1.0, wag = 1.0, pat = on(c, 12.4, 13.0))
            }
            if (c > 11.6) {
                return@touch Touch(at = v(0.0, 0.05, 0.0), sniff = 1.0)
            }
            val k = c % 3.8
            Touch(at = v(0.0, lerp(0.1, -0.6, c / 12), 0.0), hands = on(k, 1.1, 2.2), pat = 1.0, sniff = on(k, 2.4, 3.2),
                curl = 0.5 * sin(c * 1.4))
        },
    )

    /** Downloading. The data spirals in and settles below. It rides the whirlpool all the way down,
        then shoots up the middle to go again. */
    val vortex = AvatarObject(
        id = "vortex",
        elev = 0.5, size = 0.36,
        act = act@{ a ->
            val c = a % WH
            val q = min(1.0, c / 4.6)
            if (c < 4.6) {
                val u = pow(q, 1.15) * 0.93
                val p = funnel(u, a * 1.5 + u * 8, -0.04 * (1 - u))
                p[1] += 0.07
                return@act p
            }
            val g = (c - 4.6) / (WH - 4.6)
            val e = a - c + WH
            val A = funnel(0.93, (a - c + 4.6) * 1.5 + 0.93 * 8.0)
            val B = funnel(0.0, e * 1.5)
            val o = 1 - ease(g * 3)
            val k = ease((g - 0.35) / 0.65)
            v(B[0] * k + A[0] * o, lerp(A[1] + 0.07, 0.69, ease(g * 1.5)) + 0.6 * sin(PI * clamp((g - 0.2) / 0.8, 0.0, 1.0)),
                B[2] * k + A[2] * o)
        },
        build = { k ->
            k.add(0.72, g = 1, occ = 0.04) { a, b, c, d ->
                val arm = floor(a * 4)
                pt.u = b
                pt.v = arm / 4 * TAU + (c - 0.5) * (if (c > 0.8) 1.5 else 0.5)
                pt.x = (d - 0.5) * 0.05
                pt.lit = 0.75 + 0.6 * (if (c < 0.15) 1.0 else 0.0)
                pt.col = if (c < 0.15) 1.0 else 0.05
            }
            k.add(0.1, lit = 1.7, col = 1.0, g = 2) { a, b, _, _ ->
                pt.u = floor(a * 7)
                pt.x = (b - 0.5) * 0.09
                pt.y = (fr(b * 17) - 0.5) * 0.09
                pt.z = (fr(b * 61) - 0.5) * 0.09
            }
            k.ring(0.07, v(0.0, -0.98, 0.0), 0.46, 'y', lit = 1.1)
            k.disc(0.11, v(0.0, -0.98, 0.0), 0.46, 'y', lit = 1.0, g = 3, col = 0.2)
        },
        move = move@{ t ->
            if (pt.g == 1) {
                val q = fr(pt.u + t * 0.09)
                val p = funnel(q, pt.v + q * 8 + t * 1.5, pt.x)
                pt.x = p[0]
                pt.y = p[1]
                pt.z = p[2]
                pt.lit *= min(1.0, q * 8) * (0.6 + q)
            } else if (pt.g == 2) {
                val q = fr(pt.u / 7 + t * 0.11)
                val p = funnel(q, pt.u * 2 + q * 8 + t * 1.5)
                pt.x += p[0]
                pt.y += p[1]
                pt.z += p[2]
            } else if (pt.g == 3) {
                pt.lit *= 0.25 + sc.fill * 0.9
            }
        },
        touch = touch@{ a, p ->
            val c = a % WH
            if (c < 4.6) {
                Touch(at = v(p[0] * 1.35, p[1] - 0.1, p[2] * 1.35), hands = 0.9, feet = 0.7, curl = 0.5 * sin(a * 5), one = 1.0)
            } else {
                Touch(at = v(0.0, 1.1, 0.0), wag = on(c, 4.6, 5.6) * 1.6, hands = on(c, 5.5, 6.3), lift = bump(c, 5.9, 0.3) *
                    0.8)
            }
        },
    )

    /** Reading a file or a page. Lines light up as they are read. It reads down both pages,
        then grabs the corner and pulls the page over. */
    val book = AvatarObject(
        id = "book",
        elev = 0.78, size = 0.33,
        act = act@{ a ->
            val c = a % 11
            if (c < 3.8) {
                return@act readAt(-1.0, c / 3.8)
            }
            if (c < 7.6) {
                return@act readAt(1.0, (c - 3.8) / 3.8)
            }
            if (c < 8.3) {
                val g = ease((c - 7.6) / 0.7)
                return@act v(lerp(0.14, 1.02, g), 0.2 + 0.2 * sin(g * PI), lerp(0.38, 0.3, g))
            }
            val q = ease((c - 8.3) / 1.7) * PI
            if (c < 10) {
                return@act v(cos(q) * 1.04, 0.2 + sin(q) * 1, 0.3)
            }
            val g = ease(c - 10)
            v(lerp(-1.04, -0.95, g), 0.2 + 0.15 * sin(g * PI), lerp(0.3, -0.42, g))
        },
        build = { k ->
            k.add(0.24, lit = 0.5, occ = 0.2) { a, b, _, _ ->
                val s = if (a < 0.5) -1.0 else 1.0
                val x = fr(a * 2)
                val z = b * 2 - 1
                pt.x = s * (0.03 + x * 0.98)
                pt.z = z * 0.7
                pt.y = leaf(x, 0.0)
                pt.nx = s * (if (x < 0.4) -0.3 else 0.25)
                pt.ny = 0.95
                pt.u = x
                pt.v = b
            }
            k.add(0.3, lit = 1.35, size = 0.62, g = 2) { a, _, c, d ->
                val s = if (a < 0.5) -1.0 else 1.0
                val x = fr(a * 2)
                pt.nx = s * (if (x < 0.4) -0.3 else 0.25)
                pt.ny = 0.95
                val row = floor(c * 11)
                val q = 0.1 + d * (0.75 - hash(row * 3 + s) * 0.3)
                pt.x = if (s < 0) -(1.02 - q) else q + 0.04
                pt.y = leaf(abs(pt.x), 0.012)
                pt.z = -0.56 + row * 0.112
                pt.u = row + (if (s > 0) 11.0 else 0.0)
                pt.v = q
                if (fr(q * 9 + row * 0.37) > 0.82) {
                    pt.lit = 0.0
                }
            }
            k.add(0.12, lit = 0.8, size = 0.6) { a, b, c, _ ->
                val s = if (a < 0.5) -1.0 else 1.0
                pt.x = s * (0.03 + c * 0.98)
                pt.z = if (fr(a * 2) < 0.5) 0.7 else -0.7
                pt.y = leaf(c, 0.0) - b * 0.09
            }
            k.add(0.06, lit = 0.9, size = 0.6) { a, b, _, _ ->
                pt.x = (if (a < 0.5) -1.0 else 1.0) * 1.01
                pt.z = fr(a * 2) * 1.4 - 0.7
                pt.y = leaf(1.0, 0.0) - b * 0.1
            }
            k.box(0.08, v(0.0, -0.06, 0.0), v(1.1, 0.015, 0.77), lit = 0.8, col = 0.8)
            k.add(0.16, lit = 0.85, g = 1, occ = 0.12) { a, b, _, _ ->
                pt.u = a
                pt.v = b
            }
        },
        move = move@{ t ->
            val c = t % 11
            if (pt.g == 1) {
                val q = ease((c - 8.3) / 1.7) * PI
                val x = pt.u
                val l = 0.45 * sin(q) * (1 - x)
                val a = q - l * (if (q < PI / 2) 1.0 else 0.6)
                val f = 1 - sin(q)
                pt.x = cos(a) * x * 0.98
                pt.z = (pt.v * 2 - 1) * 0.7
                pt.y = lerp(0.07 + sin(a) * x * 0.98, leaf(x, 0.015), f * f * f)
                pt.nx = -sin(a)
                pt.ny = abs(cos(a)) + 0.1
                pt.lit *= if (fr(pt.v * 11) > 0.6 && x > 0.1) 1.5 else 0.55
            } else if (pt.g == 2) {
                val sd = pt.x < 0
                val here = c < 7.6 && sd == sc.ax < 0
                val dz = sc.az - pt.z
                val w = if (here) exp(-sq(dz / 0.07)) * (if (pt.x < sc.ax + 0.05) 1.0 else 0.15) else 0.0
                pt.lit *= 0.6 + 1.5 * w
                pt.col = max(pt.col, w)
            }
        },
        touch = touch@{ a, p ->
            val c = a % 11
            if (c < 7.6) {
                val k = c % 3.8
                return@touch Touch(at = v(p[0] + 0.2, 0.1, p[2] - 0.03), hands = 1.0, one = 1.0, sniff = on(k, 0.1, 0.6),
                    curl = 0.4 * sin(c * 1.7), nod = -0.08 * sin(c * 9))
            }
            val q = ease((c - 8.3) / 1.7) * PI
            Touch(at = if (c < 10) v(cos(q) * 0.95, 0.08 + sin(q) * 0.93, 0.25) else v(-0.7, 0.1, 0.1), hands = on(c, 7.7,
                10.05), feet = on(c, 8.2, 9.0), wag = on(c, 8.3, 9.6) * 1.2, pat = on(c, 10.0, 11.0))
        },
    )

    /** Writing or editing a file. The words appear as they are written. It tucks the pen under its chin and writes each line. */
    val write = AvatarObject(
        id = "write",
        elev = 0.3, yaw = -0.3, size = 0.36,
        act = act@{ a ->
            val n = pen.read(a)
            v(n.x + 0.2, n.y + 0.34 + 0.03 * sin(n.x * 76), 0.34 + n.up)
        },
        build = { k ->
            k.plate(0.18, v(0.0, 0.0, 0.0), v(0.82, 0.0, 0.0), v(0.0, 0.98, 0.0), lit = 0.32, occ = 0.25, deep = 0.2)
            k.line(0.16, arrayOf(v(-0.82, -0.98, 0.0), v(-0.82, 0.98, 0.0), v(0.56, 0.98, 0.0), v(0.82, 0.72, 0.0), v(0.82,
                -0.98, 0.0), v(-0.82, -0.98, 0.0)), lit = 1.0)
            k.line(0.04, arrayOf(v(0.56, 0.98, 0.0), v(0.56, 0.72, 0.03), v(0.82, 0.72, 0.0)), lit = 0.9)
            k.line(0.05, arrayOf(v(-0.62, 0.78, 0.01), v(0.2, 0.78, 0.01)), lit = 1.5, col = 1.0, fuzz = 0.02)
            k.add(0.38, lit = 1.3, size = 0.6, g = 1) { a, b, _, _ ->
                val r = floor(a * 6)
                val q = b
                pt.u = r
                pt.v = q
                pt.x = -0.62 + q * 1.24 * (0.72 + 0.28 * hash(r + 2))
                pt.y = lineOnPage(r) + 0.034 * sin(q * 95 + r) * (0.5 + 0.5 * sin(q * 23 + r * 2))
                pt.z = 0.012
                if (fr(q * 6.5 + r * 0.3) > 0.88) {
                    pt.lit = 0.0
                }
            }
            k.add(0.19, lit = 1.2, occ = 0.2, g = 2) { a, b, _, _ ->
                val t = a * TAU
                val R = if (b < 0.14) 0.055 * b / 0.14 else if (b > 0.93) 0.035 else 0.055
                pt.nx = cos(t)
                pt.nz = sin(t)
                pt.x = cos(t) * R
                pt.y = b * 1.05
                pt.z = sin(t) * R
                pt.v = b
                pt.col = if (b < 0.14) 1.8 else if (b > 0.8) 1.0 else 0.1
            }
        },
        move = move@{ t ->
            val n = pen.read(t)
            if (pt.g == 1) {
                if (pt.u > n.p || pt.u == n.r && n.p < 6 && pt.x > n.ink) {
                    pt.lit = 0.0
                } else if (pt.u == n.r && n.p < 6) {
                    pt.lit *= 1.3
                    pt.col = clamp(1 - (n.ink - pt.x) * 3, 0.0, 1.0)
                }
            } else if (pt.g == 2) {
                val x = pt.x
                val y = pt.y
                pt.x = n.x + x * 0.8 + y * 0.42
                pt.y = n.y + y * 0.78 - x * 0.3 + 0.034 * sin(n.x * 76)
                pt.z += 0.02 + y * 0.42 + n.up
            }
        },
        touch = touch@{ a, p ->
            val n = pen.read(a)
            Touch(at = v(n.x + 0.13, n.y + 0.2, 0.14 + n.up), hands = 1.0, curl = 0.45 * sin(a * 2.1), sniff = on(n.p, 6.2,
                7.0), wag = n.up * 3)
        },
    )

    /** Sending a message or email. The letter folds in and the flap closes. It stuffs the letter in,
        presses the flap shut and bumps the seal. */
    val envelope = AvatarObject(
        id = "envelope",
        elev = 0.18, yaw = -0.35, size = 0.35,
        act = route(7.0, arrayOf(v(0.0, -0.5, 1.3, -0.3), v(0.5, 0.0, 1.52, 0.05), v(1.3, 0.0, 1.15, 0.05), v(2.0, 0.0, 0.62,
            0.05), v(2.25, 0.1, 1.1, -0.05), v(2.6, 0.1, 1.1, 0.35), v(3.05, 0.0, 0.1, 0.42), v(3.25, 0.0, 0.02, 0.28),
            v(3.7, 0.35, 0.1, 0.7), v(4.6, 1.3, 0.25, 0.1), v(5.5, 0.2, 0.35, -0.8), v(6.3, -1.2, 0.5, -0.2))),
        build = { k ->
            k.plate(0.16, v(0.0, -0.1, 0.1), v(1.0, 0.0, 0.0), v(0.0, 0.62, 0.0), lit = 0.36, occ = 0.26)
            k.plate(0.08, v(0.0, -0.1, -0.1), v(1.0, 0.0, 0.0), v(0.0, 0.62, 0.0), lit = 0.3, occ = 0.2, deep = 0.3)
            k.box(0.2, v(0.0, -0.1, 0.0), v(1.0, 0.62, 0.1), lit = 1.0)
            k.line(0.1, arrayOf(v(-1.0, -0.72, 0.11), v(0.0, 0.0, 0.13), v(1.0, -0.72, 0.11)), lit = 0.9)
            k.add(0.2, g = 1, occ = 0.12) { a, b, _, _ ->
                pt.x = (a * 2 - 1) * 0.86
                pt.y = b * 1.1 - 0.55
                pt.z = 0.01
                val e = abs(a - 0.5) > 0.488 || b > 0.985
                pt.lit = if (e) 1.3 else if (fr(b * 9) < 0.28 && a > 0.12 && a < 0.5 + 0.4 * hash(floor(b * 9))) 1.3 else 0.25
                pt.col = if (e) 0.0 else 1.2
                pt.u = a
            }
            k.add(0.18, g = 2, occ = 0.14) { a, b, c, _ ->
                val y = b
                pt.x = (a * 2 - 1) * (1 - y)
                pt.y = y
                pt.v = y
                pt.lit = if (abs(a - 0.5) > 0.47 || c < 0.15) 1.0 else 0.35
            }
            k.ball(0.05, v(0.0, 0.02, 0.14), 0.085, col = 1.0, lit = 1.7, g = 3)
        },
        move = move@{ t ->
            val q = sc.age % 7
            val inn = ease((q - 0.6) / 1.5)
            val shut = ease((q - 2) / 1.1)
            val go = ease((q - 6.3) / 0.7)
            if (pt.g == 1) {
                pt.y += lerp(0.85, -0.1, inn)
                if (pt.y > 1.35) {
                    pt.lit = 0.0
                }
            } else if (pt.g == 2) {
                val a = (1 - shut) * PI
                val h = pt.y * 0.72
                pt.y = 0.52 - h * cos(a)
                pt.z = 0.1 * cos(a) + h * 0.28 * sin(a) + 0.03
            } else if (pt.g == 3) {
                pt.lit *= ease((q - 3) * 2) * (1 + 0.5 * sin(t * 5))
            }
            pt.lit *= 1 - go * 0.8
            pt.y += 0.04 * sin(t * 1.4)
        },
        touch = touch@{ a, p ->
            val c = a % 7
            if (c < 2.15) {
                Touch(at = v(0.0, max(0.35, p[1] - 0.28), 0.02), hands = on(c, 0.7, 2.1), feet = on(c, 1.5, 2.1), pat = on(c,
                    0.6, 2.0), wag = on(c, 1.0, 2.0), sniff = on(c, 0.1, 0.6))
            } else if (c < 3.9) {
                Touch(at = v(0.0, 0.0, 0.12), hands = on(c, 2.6, 3.7), pat = on(c, 3.1, 3.7), feet = on(c, 2.9, 3.4), wag = 0.8)
            } else {
                Touch(at = v(0.0, 0.0, 0.0), sniff = on(c, 4.0, 4.8), curl = 0.8 * sin(c * 4))
            }
        },
    )

    /** Checking or changing your calendar. It runs along the days and stops on the right one. It hops from day to day until it finds the right one. */
    val calendar = AvatarObject(
        id = "calendar",
        elev = 0.14, yaw = -0.3, size = 0.31,
        act = act@{ a ->
            val c = a % 9
            val n = c / 0.58
            val i = floor(n)
            if (i < 9) {
                val A = cell(DAYS[i])
                val B = cell(DAYS[i + 1])
                val f = n - i
                return@act v(lerp(A[0], B[0], f), lerp(A[1], B[1], f) + 0.1 * arc(f), 0.13 + 0.42 * arc(f))
            }
            val g = (c - 5.22) / 3.78
            val A = cell(18.0)
            val B = cell(0.0)
            val e = ease(g)
            v(lerp(A[0], B[0], e) + 0.9 * sin(g * PI), lerp(A[1], B[1], e), 0.13 - 0.75 * sin(g * TAU))
        },
        build = { k ->
            k.plate(0.1, v(0.0, -0.05, 0.0), v(1.0, 0.0, 0.0), v(0.0, 0.86, 0.0), lit = 0.22, occ = 0.24, deep = 0.5)
            k.box(0.17, v(0.0, -0.05, -0.07), v(1.0, 0.86, 0.07), lit = 1.0)
            k.plate(0.1, v(0.0, 0.68, 0.012), v(0.98, 0.0, 0.0), v(0.0, 0.12, 0.0), lit = 1.0, col = 0.95, occ = 0.1)
            for (x in v(-0.6, -0.2, 0.2, 0.6)) {
                k.add(0.02, lit = 1.4, col = 1.5) { a, _, _, _ ->
                    val t = a * TAU
                    pt.x = x
                    pt.y = 0.84 + cos(t) * 0.1
                    pt.z = sin(t) * 0.1 - 0.05
                }
            }
            k.add(0.4, lit = 0.7, size = 0.58, g = 1) { a, b, c, _ ->
                val i = floor(a * 35)
                val e = floor(b * 4)
                val q = c * 2 - 1
                val s = 0.098
                pt.x = -0.84 + i % 7 * 0.28 + (if (e < 2) q * s else if (e == 2.0) -s else s)
                pt.y = 0.4 - floor(i / 7) * 0.235 + (if (e < 2) (if (e != 0.0) s else -s) else q * s) * 0.9
                pt.z = 0.015
                pt.u = i
            }
            k.add(0.13, lit = 1.0, col = 0.5) { a, b, c, _ ->
                val i = v(3.0, 8.0, 9.0, 16.0, 20.0, 25.0, 31.0)[floor(a * 7)]
                pt.x = -0.84 + i % 7 * 0.28 + (b - 0.5) * 0.13
                pt.y = 0.36 - floor(i / 7) * 0.235 + (c - 0.5) * 0.03
                pt.z = 0.02
            }
            k.add(0.1, lit = 1.4, col = 1.0, g = 2) { a, b, _, _ ->
                val t = a * TAU
                val d = sqrt(b) * 0.1
                pt.x = -0.84 + 4.0 * 0.28 + cos(t) * d
                pt.y = 0.4 - 2.0 * 0.235 + sin(t) * d
                pt.z = 0.03
            }
        },
        move = move@{ t ->
            val c = t % 9
            if (pt.g == 1) {
                var w = 0.0
                for (k0 in 0 until 10) {
                    val k = k0.toDouble()
                    if (DAYS[k] == pt.u) {
                        val s = c - k * 0.58
                        if (s > 0) {
                            w = max(w, exp((-s) * 1.8))
                        }
                    }
                }
                pt.lit *= 1 + 2.2 * w
                pt.col = w
                pt.z -= 0.13 * w * w
            } else if (pt.g == 2) {
                val s = c - 7.0 * 0.58
                pt.lit *= if (s > 0) 1 + 0.35 * sin(t * 4) else 0.0
                pt.z += if (s > 0) 0.05 - 0.08 * exp((-fr(s / 0.58)) * 4) * (if (s < 1.8) 1.0 else 0.0) else 0.0
            }
        },
        touch = touch@{ a, _ ->
            val c = a % 9
            val n = c / 0.58
            val i = floor(n)
            val f = n - i
            if (i < 9) {
                val q = cell(DAYS[i + (if (f > 0.35) 1.0 else 0.0)])
                return@touch Touch(at = v(q[0], q[1], 0.0), hands = on(f, 0.5, 0.97), feet = if (f < 0.2 || f > 0.8) 1.0 else
                    0.0, sniff = if (i > 6) 1.0 else 0.0, lift = bump(f, 0.45, 0.2) * 0.7, wag = 0.3)
            }
            Touch(at = v(0.28, -0.07, 0.0), hands = on(c, 5.2, 5.9), pat = 1.0, wag = 1.0)
        },
    )

    /** Timers and scheduled jobs. The hands turn to the time it has set. It puts its nose to the hand and shoves it round,
        hour by hour. */
    val clock = AvatarObject(
        id = "clock",
        elev = 0.16, yaw = -0.35, size = 0.29,
        act = act@{ a ->
            val q = handAt(a) + 0.3 + 0.1 * sin(fr(a / 1.25) * PI)
            v((-sin(q)) * 0.62, cos(q) * 0.62, 0.2)
        },
        build = { k ->
            k.add(0.34, lit = 1.1, occ = 0.18) { a, b, _, _ ->
                val t = a * TAU
                val q = b * TAU
                pt.nx = cos(t) * cos(q)
                pt.ny = sin(t) * cos(q)
                pt.nz = sin(q)
                pt.x = cos(t) * (1 + cos(q) * 0.055)
                pt.y = sin(t) * (1 + cos(q) * 0.055)
                pt.z = sin(q) * 0.09
            }
            k.disc(0.12, v(0.0, 0.0, -0.03), 0.96, 'z', lit = 0.2, deep = 0.6, occ = 0.2)
            k.add(0.2, size = 0.62, g = 4) { a, b, c, _ ->
                val i = floor(a * 60)
                val t = i / 60 * TAU
                val big = i % 5 == 0.0
                val r = 0.9 - b * (if (big) 0.15 else 0.04)
                pt.x = cos(t) * r + (c - 0.5) * (if (big) 0.025 else 0.008)
                pt.y = sin(t) * r + (fr(c * 7) - 0.5) * (if (big) 0.025 else 0.008)
                pt.z = 0.01
                pt.lit = if (big) 1.5 else 0.8
                pt.u = i
            }
            k.add(0.1, lit = 1.4, g = 1, occ = 0.1) { a, b, _, _ ->
                pt.x = (b - 0.5) * 0.055 * (1 - a * 0.5)
                pt.y = a * 0.48
                pt.z = 0.05
            }
            k.add(0.12, lit = 1.5, g = 2, occ = 0.1) { a, b, _, _ ->
                pt.x = (b - 0.5) * 0.04 * (1 - a * 0.6)
                pt.y = a * 0.75
                pt.z = 0.08
            }
            k.add(0.07, lit = 1.7, col = 1.0, g = 3) { a, b, _, _ ->
                pt.x = (b - 0.5) * 0.012
                pt.y = a * 1.02 - 0.18
                pt.z = 0.11
            }
            k.ball(0.05, v(0.0, 0.0, 0.08), 0.05, col = 1.0, lit = 1.5)
        },
        move = move@{ t ->
            val q = handAt(t)
            if (pt.g == 1) {
                pt.rotZ(q / 12 - 1)
            } else if (pt.g == 2) {
                pt.rotZ(q)
            } else if (pt.g == 3) {
                pt.rotZ((-t) * 0.8)
            } else if (pt.g == 4) {
                val d = fr((PI / 2 + q) / TAU - pt.u / 60 + 2)
                pt.lit *= if (d > 0.96 || d < 0.1) 1.9 else 0.85
            }
        },
        touch = touch@{ a, _ ->
            val q = handAt(a)
            val c = fr(a / 1.25)
            Touch(at = v((-sin(q + 0.07)) * 0.6, cos(q + 0.07) * 0.6, 0.06), hands = 1.0, feet = if (c < 0.6) 1.0 else 0.0,
                wag = if (c < 0.65) 1.0 else 0.0, sniff = on(c, 0.75, 0.95))
        },
    )

    /** Making or looking at an image. Loose paint settles into a picture. It sweeps across the canvas,
        and the paint settles behind it. */
    val picture = AvatarObject(
        id = "picture",
        elev = 0.1, yaw = -0.34, size = 0.34,
        act = act@{ a ->
            val c = a % 11
            if (c < 7) {
                val k = floor(c / 1.4)
                val f = c / 1.4 - k
                val g = ease((f - 0.86) / 0.14)
                val s = if (k % 2 != 0.0) 1.0 else -1.0
                return@act v(s * (1 - 2 * min(1.0, f / 0.9)) * 0.98, 0.58 - k * 0.292 - g * 0.29 * (if (k < 4) 1.0 else 0.0),
                    0.24 + 0.1 * sin(f * PI))
            }
            val g = (c - 7) / 4
            v(cos(g * PI) * (1 + 0.35 * sin(g * PI)), lerp(-0.59, 0.58, ease(g)), 0.24 - 0.85 * sin(g * PI))
        },
        build = { k ->
            k.box(0.18, v(0.0, 0.0, 0.0), v(1.16, 0.84, 0.07), lit = 1.1)
            k.box(0.1, v(0.0, 0.0, 0.05), v(1.05, 0.73, 0.02), lit = 0.8, col = 0.9)
            k.add(0.62, g = 1, occ = 0.08) { a, b, c, d ->
                val x = (a * 2 - 1) * 1.02
                pt.x = x
                pt.z = 0.02
                val s = c
                if (s < 0.14) {
                    val t = a * TAU
                    val q = sqrt(b) * 0.15
                    pt.x = 0.48 + cos(t) * q
                    pt.y = 0.36 + sin(t) * q
                    pt.col = 1.0
                    pt.lit = 1.7
                } else if (s < 0.5) {
                    val h = ridge(x, 0.0)
                    pt.y = h - b * b * (h + 0.1)
                    pt.lit = 0.25 + 0.95 * sq(1 - b)
                    pt.deep = 0.35
                } else if (s < 0.78) {
                    val h = ridge(x, 1.0)
                    pt.y = h - b * (h + 0.32)
                    pt.lit = 0.3 + 1 * sq(1 - b)
                } else if (s < 0.92) {
                    pt.y = -0.34 - b * 0.36
                    pt.lit = 0.35 + 0.9 * max(0.0, sin(pt.y * 70 + sin(x * 5))) + (if (abs(x - 0.48) < 0.13) 0.6 else 0.0)
                    pt.col = if (abs(x - 0.48) < 0.13) 0.9 else 0.05
                } else {
                    pt.y = 0.25 + b * 0.45
                    pt.lit = 0.8
                    pt.size = 0.5
                    pt.col = 1.4
                }
                pt.u = d
                pt.v = a
            }
            k.plate(0.06, v(0.0, 0.0, -0.02), v(1.05, 0.0, 0.0), v(0.0, 0.73, 0.0), lit = 0.12, deep = 0.8, occ = 0.25)
        },
        move = move@{ t ->
            if (pt.g != 1) {
                return@move
            }
            val c = t % 11
            val b = clamp(floor((0.73 - pt.y) / 0.292), 0.0, 4.0)
            val fx = (pt.x / 1.02 + 1) / 2
            val tr = (b + (if (b % 2 != 0.0) 1 - fx else fx) * 0.9) * 1.4
            val o = max(1 - ease((c - tr) / 0.6), ease((c - 10) / 0.9))
            val a = pt.u * 40
            pt.x += o * 0.35 * cos(a + t)
            pt.y += o * 0.35 * sin(a * 1.3 + t * 0.8)
            pt.z += o * (0.15 + pt.u * 0.4)
            pt.lit *= 1 - 0.72 * o
            if (c - tr > 0 && c - tr < 0.7) {
                pt.col = max(pt.col, 0.8)
            }
        },
        touch = touch@{ a, p ->
            val c = a % 11
            if (c < 7) {
                Touch(at = v(p[0] * 0.8, p[1], 0.0), curl = 1.25 * sin(a * 7), lift = 0.25, wag = 0.6, hands = 0.5, one = 1.0)
            } else {
                Touch(at = v(0.3, 0.25, 0.0), sniff = on(c, 7.3, 8.2), curl = 0.5 * sin(a * 2))
            }
        },
    )

    /** Checking the weather. Rain, sun or wind, drawn from the real forecast. It splashes in the rain,
        then bursts out through the top of the cloud. */
    val cloud = AvatarObject(
        id = "cloud",
        elev = 0.1, size = 0.36,
        act = route(8.0, arrayOf(v(0.0, -0.9, -0.8, 0.45), v(1.1, 0.0, -0.9, 0.5), v(2.1, 0.9, -0.5, 0.15), v(2.9, 0.5, 0.05,
            0.0), v(3.5, 0.05, 0.85, 0.05), v(4.1, -0.4, 1.12, 0.2), v(5.0, -1.15, 0.55, 0.3), v(6.0, -1.1, -0.1, 0.35),
            v(7.0, -1.1, -0.6, 0.4))),
        build = { k ->
            k.add(0.52, lit = 1.15, occ = 0.24, size = 0.9) { a, b, c, _ ->
                val q = PF[floor(a * 7)]
                val y = b * 2 - 1
                val r = sqrt(1 - y * y)
                val t = c * TAU
                pt.nx = cos(t) * r
                pt.ny = y
                pt.nz = sin(t) * r
                pt.x = q[0] + pt.nx * q[3]
                pt.y = max(q[1] + y * q[3], 0 + 0.03 * sin(t * 3))
                pt.z = q[2] + pt.nz * q[3]
                pt.deep = if (y < 0) 0.5 else 0.05
                pt.col = if (y > 0.3) 0.03 else 0.0
            }
            k.add(0.27, lit = 1.2, g = 1, size = 0.55) { a, b, _, _ ->
                val i = floor(a * 60)
                pt.x = (hash(i) * 2 - 1) * 0.85
                pt.z = (hash(i + 70) * 2 - 1) * 0.38
                pt.y = b * 0.11
                pt.u = hash(i + 31)
                pt.v = b
            }
            k.add(0.06, lit = 1.0, g = 3, size = 0.5) { a, b, _, _ ->
                val i = floor(a * 14)
                pt.u = i
                pt.v = b * TAU
            }
            k.ball(0.1, v(0.62, 0.72, -0.5), 0.24, col = 1.0, lit = 1.7, g = 4)
            k.add(0.06, col = 1.0, lit = 1.3, g = 2) { a, b, _, _ ->
                val t = floor(a * 12) / 12 * TAU
                val r = 0.3 + b * 0.13
                pt.x = cos(t) * r
                pt.y = sin(t) * r
                pt.z = -0.5
            }
        },
        move = move@{ t ->
            if (pt.g == 1) {
                val q = fr(pt.u + t * 0.9)
                pt.y += 0.03 - q * 1.05
                pt.lit *= min(1.0, q * 14)
            } else if (pt.g == 2) {
                pt.rotZ(t * 0.25)
                pt.x += 0.62
                pt.y += 0.72
            } else if (pt.g == 3) {
                val q = fr(t * 0.9 + hash(pt.u))
                val i = pt.u + floor(t * 0.9 + hash(pt.u)) * 14
                val r = q * 0.11
                pt.x = (hash(i) * 2 - 1) * 0.8 + cos(pt.v) * r
                pt.z = (hash(i + 9) * 2 - 1) * 0.4 + sin(pt.v) * r
                pt.y = -1.0
                pt.lit *= 1 - q
            }
        },
        touch = touch@{ a, p ->
            val c = a % 8
            if (c < 2.4) {
                Touch(at = v(p[0], p[1] + 0.45, p[2] - 0.1), hands = 1.0, pat = 1.0, curl = 0.7 * sin(a * 3), sniff = on(c,
                    1.5, 2.2))
            } else if (c < 4) {
                Touch(at = v(0.05, 0.55, 0.0), hands = 1.0, feet = 1.0, pat = 1.0, wag = 1.4)
            } else {
                Touch(at = v(0.5, 0.55, 0.0), sniff = on(c, 4.4, 5.1), lift = 0.3)
            }
        },
    )

    /** Updating the plan. Each step is ticked as it is done. It bumps each box with its nose to tick it. */
    val checklist = AvatarObject(
        id = "checklist",
        elev = 0.14, yaw = -0.32, size = 0.32,
        act = act@{ a ->
            val n = a * 0.8 % 8
            val r = floor(n)
            val f = n - r
            fun y(r: Double) = 0.68 - r * 0.34
            if (n < 4) {
                return@act v(-0.46 + 0.5 * sin(f * PI), lerp(y(r), y(r + 1), ease(f)), 0.16 + 0.4 * sin(f * PI))
            }
            val g = (n - 4) / 4
            v(-0.46 + 1.5 * sin(g * PI), lerp(y(4.0), y(0.0), ease(g)) + 0.3 * sin(g * TAU), 0.16 + 0.75 * sin(g * TAU))
        },
        build = { k ->
            k.plate(0.12, v(0.0, 0.0, 0.0), v(0.82, 0.0, 0.0), v(0.0, 1.0, 0.0), lit = 0.24, occ = 0.25, deep = 0.4)
            k.box(0.18, v(0.0, 0.0, -0.05), v(0.84, 1.02, 0.05), lit = 1.0)
            k.box(0.05, v(0.0, 1.02, 0.03), v(0.24, 0.07, 0.05), lit = 1.3, col = 1.3)
            k.add(0.2, lit = 1.0, size = 0.6) { a, b, c, _ ->
                val r = floor(a * 5)
                val e = floor(b * 4)
                val q = (c * 2 - 1) * 0.085
                pt.x = -0.58 + (if (e < 2) q else if (e == 2.0) -0.085 else 0.085)
                pt.y = 0.68 - r * 0.34 + (if (e < 2) (if (e != 0.0) 0.085 else -0.085) else q)
                pt.z = 0.015
            }
            k.add(0.25, size = 0.62, g = 2, fuzz = 0.008) { a, b, c, _ ->
                val r = floor(a * 5)
                val h = c < 0.6
                pt.x = -0.38 + b * (if (h) 0.95 else 0.6) * (0.7 + 0.3 * hash(r + (if (h) 1.0 else 0.0)))
                pt.y = 0.71 - r * 0.34 - (if (h) 0.0 else 0.075)
                pt.z = 0.015
                pt.u = r
                pt.lit = if (h) 1.1 else 0.55
            }
            k.add(0.2, lit = 1.7, col = 1.0, g = 1, fuzz = 0.012) { a, b, _, _ ->
                val r = floor(a * 5)
                val q = b
                pt.x = -0.58 + (if (q < 0.33) lerp(-0.07, -0.01, q * 3) else lerp(-0.01, 0.12, (q - 0.33) * 1.5))
                pt.y = 0.68 - r * 0.34 + (if (q < 0.33) lerp(0.01, -0.06, q * 3) else lerp(-0.06, 0.12, (q - 0.33) * 1.5))
                pt.z = 0.04
                pt.u = r
                pt.v = q
            }
        },
        move = move@{ t ->
            val n = t * 0.8 % 8
            if (pt.g == 1) {
                val q = (n - pt.u) * 2.6
                if (q < pt.v || n > 7.8) {
                    pt.lit = 0.0
                } else {
                    pt.lit *= 1 + 1.5 * exp((-q) * 1.5)
                }
            } else if (pt.g == 2) {
                pt.lit *= if (n > pt.u + 0.3) 0.55 else if (n > pt.u - 0.7) 1.6 else 0.9
            }
        },
        touch = touch@{ a, _ ->
            val n = a * 0.8 % 8
            val r = min(4.0, floor(n))
            val f = n - r
            fun y(r: Double) = 0.68 - r * 0.34
            if (n < 4.4) {
                Touch(at = v(-0.66, y(if (f > 0.5) min(4.0, r + 1) else r), 0.03), hands = if (f < 0.28 || f > 0.75) 1.0 else
                    0.0, one = 1.0, sniff = on(f, 0.6, 0.8), curl = bump(f, 0.1, 0.12), wag = bump(f, 0.12, 0.15))
            } else {
                Touch(at = v(0.0, 0.0, 0.0), wag = 0.9)
            }
        },
    )

    /** Running code or building. Everything turns while the work runs. It rides one wheel round,
        then hops across to the other. */
    val gears = AvatarObject(
        id = "gears",
        elev = 0.2, yaw = -0.42, size = 0.32,
        act = act@{ a ->
            val c = a % (T1 + T2)
            if (c < T1) {
                val q = C0 + c * GA
                val r = 0.74 - 0.1025 * ends(c / T1)
                return@act v(-0.42 + cos(q) * r, -0.12 + sin(q) * r, 0.06 + 0.12 * sin(c / T1 * PI))
            }
            val q = C0 + PI - (c - T1) * GA * 1.5
            val r = 0.5 - 0.1025 * ends((c - T1) / T2)
            v(0.55 + cos(q) * r, 0.24 + sin(q) * r, 0.06)
        },
        build = { k ->
            cog(k, pt, 0.5, -0.42, -0.12, 0.58, 12.0, 1, 0.05)
            cog(k, pt, 0.32, 0.55, 0.24, 0.36, 8.0, 2, 0.95)
            cog(k, pt, 0.18, 0.35, -0.68, 0.27, 6.0, 3, 0.1)
        },
        move = move@{ t ->
            val a = t * GA
            if (pt.g == 1) {
                pt.rotZ(a, -0.42, -0.12)
            } else if (pt.g == 2) {
                pt.rotZ((-a) * 1.5 + 0.18, 0.55, 0.24)
            } else {
                pt.rotZ((-a) * 2 + 0.1, 0.35, -0.68)
            }
        },
        touch = touch@{ a, p ->
            val T1 = 2 * PI / 1.15
            val c = a % (T1 * 5 / 3)
            val k = if (c < T1) v(-0.42, -0.12) else v(0.55, 0.24)
            Touch(at = v(lerp(p[0], k[0], 0.32), lerp(p[1], k[1], 0.32), 0.0), hands = 1.0, feet = 1.0, pat = 0.7,
                curl = 0.5 * sin(a * 2.3), sniff = bump(fr(a / 3), 0.5, 0.12))
        },
    )

    /** Playing music. The rim dances to the song. It surfs the groove and jumps the needle on every lap. */
    val record = AvatarObject(
        id = "record",
        elev = 0.62, size = 0.34,
        act = act@{ a ->
            val q = a * 1.55
            val r = 0.7 + 0.22 * sin(a * 0.35)
            val d = atan2(sin(q - 0.42), cos(q - 0.42))
            v(cos(q) * r, 0.16 + 0.42 * exp(-sq(d / 0.45)), sin(q) * r)
        },
        build = { k ->
            for (i0 in 0 until 9) {
                val i = i0.toDouble()
                k.ring(0.022 + i * 0.004, v(0.0, 0.0, 0.0), 0.36 + i * 0.07, 'y', lit = 0.55 + 0.35 *
                    (if (i % 3 == 0.0) 1.0 else 0.0), size = 0.6, g = 4)
            }
            k.disc(0.13, v(0.0, -0.02, 0.0), 1.0, 'y', lit = 0.18, deep = 0.5, occ = 0.22)
            k.ring(0.07, v(0.0, 0.0, 0.0), 1.0, 'y', lit = 1.1)
            k.disc(0.1, v(0.0, 0.01, 0.0), 0.27, 'y', lit = 1.1, col = 1.0, g = 1)
            k.add(0.03, lit = 1.6, col = 1.9, g = 1) { a, b, _, _ ->
                pt.x = 0.06 + a * 0.17
                pt.z = (b - 0.5) * 0.035
                pt.y = 0.02
            }
            k.add(0.26, lit = 1.2, g = 2, size = 0.7, fuzz = 0.01) { a, b, _, _ ->
                val i = floor(a * 48)
                val t = i / 48 * TAU
                pt.x = cos(t) * 1.1
                pt.z = sin(t) * 1.1
                pt.y = b
                pt.u = i
                pt.v = b
            }
            k.line(0.06, arrayOf(v(1.05, 0.22, -0.95), v(0.98, 0.2, -0.1), v(0.62, 0.05, 0.3)), lit = 1.5, col = 1.5,
                fuzz = 0.014)
            k.ball(0.03, v(1.05, 0.18, -0.95), 0.08, lit = 1.2)
        },
        move = move@{ t ->
            if (pt.g == 1) {
                pt.rotY((-t) * 2.2)
            } else if (pt.g == 2) {
                val i = pt.u
                val h = 0.06 + 0.42 * abs(sin(t * 3.1 + i * 0.7) * sin(t * 1.7 - i * 0.29)) * (0.55 + 0.45 * sq(sin(t * 7.5)))
                pt.y *= h
                pt.col = pt.v * h * 2.6
            } else if (pt.g == 4) {
                pt.lit *= 0.6 + 0.8 * ipow(max(0.0, cos(atan2(pt.z, pt.x) * 2 + 1)), 8)
            }
        },
        touch = touch@{ a, p ->
            val air = clamp((p[1] - 0.2) * 4, 0.0, 1.0)
            Touch(at = v(p[0] * 0.95, 0.0, p[2] * 0.95), hands = 0.9 * (1 - air), feet = 1 - air, curl = 0.7 * sin(a * 3.1),
                lift = air * 0.9, wag = air, nod = 0.22 * sin(a * 6.2))
        },
    )

    /** Finding a place or a route. The route draws itself to the pin. It follows the route over the hills and bounces on the pin. */
    val map = AvatarObject(
        id = "map",
        elev = 0.66, size = 0.33,
        act = act@{ a ->
            val c = a % 9
            if (c < 3.6) {
                val p = wayAt(c / 3.6)
                return@act v(p[0], p[1] + 0.13, p[2])
            }
            val top = v(PIN[0], PIN[1] + 0.62, PIN[2])
            if (c < 6.1) {
                val n = (c - 3.6) / 0.83
                val i = floor(n)
                val f = n - i
                return@act if (i != 0.0) v(top[0] + 0.03 * sin(c * 3), top[1] + 0.32 * arc(f), top[2] + 0.03 * cos(c *
                    3)) else v(lerp(TRAIL[23][0], top[0], f), lerp(TRAIL[23][1] + 0.13, top[1], ease(f)) + 0.35 * arc(f), top[2])
            }
            val g = (c - 6.1) / 2.9
            val e = ease(g)
            v(lerp(top[0], TRAIL[0][0], e) + 0.5 * sin(g * PI), lerp(top[1], TRAIL[0][1] + 0.13, e) + 0.35 * sin(g * PI),
                lerp(top[2], TRAIL[0][2], e) - 0.75 * sin(g * PI))
        },
        build = { k ->
            k.add(0.58, occ = 0.2) { a, b, _, _ ->
                val t = a * TAU
                val r = sqrt(b) * 1.08
                val x = cos(t) * r
                val z = sin(t) * r
                val h = hill(x, z)
                val e = 0.02
                val nx = (-(hill(x + e, z) - h)) / e
                val nz = (-(hill(x, z + e) - h)) / e
                val m = 1 / sqrt(nx * nx + nz * nz + 1)
                val ct = fr(h * 15 + 10)
                pt.x = x
                pt.y = h
                pt.z = z
                pt.nx = nx * m
                pt.ny = m
                pt.nz = nz * m
                pt.lit = if (ct < 0.2) 1.5 else 0.42
                pt.deep = if (ct < 0.2) 0.0 else 0.35
                pt.size = if (ct < 0.2) 0.7 else 0.8
            }
            k.ring(0.07, v(0.0, -0.12, 0.0), 1.1, 'y', lit = 1.0)
            k.line(0.13, TRAIL, lit = 1.6, col = 1.0, g = 1, fuzz = 0.01)
            k.add(0.16, lit = 1.5, col = 1.0, g = 2, occ = 0.22) { a, b, _, _ ->
                val t = a * TAU
                val y = b
                val R = if (y < 0.55) 0.17 * pow(y / 0.55, 0.8) else 0.17 * sqrt(max(0.0, 1 - sq((y - 0.55) / 0.45)))
                pt.nx = cos(t)
                pt.ny = if (y > 0.55) 0.5 else -0.3
                pt.nz = sin(t)
                pt.x = PIN[0] + cos(t) * R
                pt.y = PIN[1] + y * 0.52
                pt.z = PIN[2] + sin(t) * R
            }
            k.add(0.06, lit = 1.2, g = 3, size = 0.6) { a, _, _, _ ->
                val t = a * TAU
                pt.x = cos(t)
                pt.z = sin(t)
                pt.y = PIN[1]
            }
        },
        move = move@{ t ->
            val c = t % 9
            val q = c / 3.6
            if (pt.g == 1) {
                if (pt.u > q) {
                    pt.lit = 0.0
                } else {
                    pt.lit *= 0.8 + 0.9 * exp((-(q - pt.u)) * 7)
                }
            } else if (pt.g == 2) {
                val n = (c - 3.6) / 0.83
                val s = if (n > 1 && n < 3.9) fr(n) * 0.83 else 9.0
                val k = 1 - 0.22 * exp((-s) * 6) * cos(s * 18)
                pt.y = PIN[1] + (pt.y - PIN[1]) * k
                pt.lit *= 1 + exp((-s) * 5)
            } else if (pt.g == 3) {
                val r = fr(t * 0.6) * 0.34
                pt.x = PIN[0] + pt.x * r
                pt.z = PIN[2] + pt.z * r
                pt.lit *= 1 - r * 2.9
            }
        },
        touch = touch@{ a, _ ->
            val c = a % 9
            if (c < 3.6) {
                val q = wayAt((c + 0.35) / 3.6)
                return@touch Touch(at = q, sniff = 1.0, hands = 0.5, pat = 1.0, curl = 0.5 * sin(a * 3))
            }
            val f = fr((c - 3.6) / 0.83)
            val b = on(c, 4.4, 6.1)
            Touch(at = v(PIN[0], PIN[1] + 0.45, PIN[2]), feet = b * (if (f < 0.2 || f > 0.7) 1.0 else 0.0), hands = b * on(f,
                0.25, 0.7) * 0.5, lift = b * bump(f, 0.5, 0.2), wag = 0.4 + b * 0.6, sniff = on(c, 7.0, 8.0))
        },
    )

    /** Your home and its devices. The lights come on, room by room. In at the door, lights on, and out through the chimney. */
    val house = AvatarObject(
        id = "house",
        elev = 0.28, yaw = -0.55, size = 0.31,
        act = route(8.6, arrayOf(v(0.0, 0.31, -0.6, 1.25), v(0.8, 0.31, -0.6, 0.5), v(1.4, -0.1, -0.5, 0.0), v(2.0, 0.3,
            -0.05, -0.18), v(2.5, 0.36, 0.85, -0.2), v(3.1, 0.15, 1.25, 0.1), v(4.1, -0.9, 0.6, 0.6), v(5.1, -1.15, -0.1,
            -0.4), v(6.1, 0.0, -0.15, -1.2), v(7.1, 1.25, -0.2, -0.3), v(7.9, 1.0, -0.55, 0.9))),
        build = { k ->
            val B = 0.62
            val H = 0.42
            val D = 0.5
            k.box(0.17, v(0.0, -0.42, 0.0), v(B, H, D), lit = 1.0)
            for (s in v(-1.0, 1.0)) {
                k.plate(0.06, v(0.0, -0.42, s * D), v(B, 0.0, 0.0), v(0.0, H, 0.0), lit = 0.36, occ = 0.24, deep = 0.3)
                k.plate(0.05, v(s * B, -0.42, 0.0), v(0.0, 0.0, D), v(0.0, H, 0.0), lit = 0.36, occ = 0.24, deep = 0.3)
                k.plate(0.1, v(s * 0.36, 0.27, 0.0), v(0.36, (-s) * 0.3, 0.0), v(0.0, 0.0, 0.6), lit = 0.7, occ = 0.26,
                    deep = 0.1)
            }
            k.line(0.1, arrayOf(v(-0.72, -0.03, 0.6), v(0.0, 0.57, 0.6), v(0.72, -0.03, 0.6), v(0.72, -0.03, -0.6), v(0.0,
                0.57, -0.6), v(-0.72, -0.03, -0.6), v(-0.72, -0.03, 0.6)), lit = 1.1)
            k.line(0.03, arrayOf(v(0.0, 0.57, -0.6), v(0.0, 0.57, 0.6)), lit = 1.2)
            k.box(0.03, v(0.36, 0.5, -0.2), v(0.07, 0.17, 0.07), lit = 1.0)
            k.add(0.2, col = 1.0, lit = 1.7, g = 1) { a, b, c, _ ->
                val i = floor(a * 6)
                val q = arrayOf(v(-0.32, -0.24, 1.0), v(0.32, -0.24, 1.0), v(-0.32, -0.58, 1.0), v(-0.2, -0.35, 2.0), v(0.22,
                    -0.35, 2.0), v(0.0, 0.2, 1.0))[i]
                val u = (b - 0.5) * (if (i == 5.0) 0.16 else 0.22)
                val v = (c - 0.5) * (if (i == 5.0) 0.16 else 0.2)
                if (q[2] == 1.0) {
                    pt.x = q[0] + u
                    pt.z = D + (if (i == 5.0) 0.06 else 0.01)
                } else {
                    pt.z = q[0] + u
                    pt.x = B + 0.01
                }
                pt.y = q[1] + v
                pt.u = i
            }
            k.line(0.04, arrayOf(v(0.2, -0.84, D + 0.01), v(0.2, -0.46, D + 0.01), v(0.42, -0.46, D + 0.01), v(0.42, -0.84,
                D + 0.01)), lit = 1.2)
            k.ring(0.05, v(0.0, -0.85, 0.0), 1.1, 'y', lit = 0.6)
            k.disc(0.06, v(0.0, -0.86, 0.0), 1.1, 'y', lit = 0.2, deep = 0.4)
            k.add(0.06, lit = 0.8, g = 2, size = 1.0) { a, b, c, _ ->
                pt.u = a
                pt.v = b * TAU
                pt.x = c
            }
        },
        move = move@{ t ->
            val c = t % 8.6
            if (pt.g == 1) {
                pt.lit *= 0.12 + 0.95 * ease((c - 1 - pt.u * 0.22) * 3) * (1 - ease((c - 7.9) * 2)) * (0.9 + 0.1 * sin(t *
                    2 + pt.u * 9))
            } else if (pt.g == 2) {
                val q = fr(pt.u + t * 0.13)
                val puff = exp((-sq(c - 2.9)) * 1.5)
                val r = (0.03 + q * 0.13) * pt.x * (1 + puff)
                pt.x = 0.36 + cos(pt.v) * r + 0.12 * q * sin(t * 0.7 + q * 3)
                pt.z = -0.2 + sin(pt.v) * r
                pt.y = 0.68 + q * 0.55
                pt.lit *= (1 - q) * (1 + 1.5 * puff) * min(1.0, q * 10)
            }
        },
        touch = touch@{ a, _ ->
            val c = a % 8.6
            if (c < 1.3) {
                Touch(at = v(0.31, -0.55, 0.5), hands = 1.0, pat = on(c, 0.0, 1.0), sniff = on(c, 0.0, 0.4), wag = 0.5)
            } else if (c < 3) {
                Touch(at = v(0.36, 0.9, -0.2), hands = on(c, 2.1, 3.0), feet = on(c, 2.0, 2.7), pat = 1.0, wag = on(c, 2.0,
                    3.0) * 1.3)
            } else {
                Touch(at = v(-0.3, 0.0, 0.3), sniff = on(c, 5.0, 6.0), hands = on(c, 4.0, 4.8) * 0.7, one = 1.0)
            }
        },
    )

    /** Signing in or using a saved secret. The ring scans, and the lock lets go. It threads the shackle,
        then bumps the keyhole and pops it open. */
    val lock = AvatarObject(
        id = "lock",
        elev = 0.16, yaw = -0.3, size = 0.25,
        act = route(8.0, arrayOf(v(0.0, -0.1, 0.35, 0.8), v(0.6, 0.0, 0.32, 0.0), v(1.1, 0.0, 0.7, -0.55), v(1.6, 0.1, 1.0,
            0.0), v(2.1, 0.2, 0.5, 0.75), v(2.65, 0.0, -0.34, 0.4), v(3.1, 0.3, -0.2, 0.95), v(4.0, 1.0, 0.3, 0.3), v(4.8,
            0.6, 1.15, -0.3), v(5.6, -0.3, 1.25, 0.0), v(6.4, -0.95, 0.5, 0.4), v(7.2, -0.55, 0.25, 0.85))),
        build = { k ->
            val X = 0.6
            val Y = 0.46
            val Z = 0.2
            val C = -0.38
            k.box(0.16, v(0.0, C, 0.0), v(X, Y, Z), lit = 1.1)
            for (s in v(-1.0, 1.0)) {
                k.plate(0.12, v(0.0, C, s * Z), v(X, 0.0, 0.0), v(0.0, Y, 0.0), lit = 0.55, occ = 0.28, deep = 0.15)
                k.plate(0.05, v(s * X, C, 0.0), v(0.0, 0.0, Z), v(0.0, Y, 0.0), lit = 0.5, occ = 0.2)
            }
            k.plate(0.05, v(0.0, C + Y, 0.0), v(0.0, 0.0, Z), v(X, 0.0, 0.0), lit = 0.7, occ = 0.2)
            k.add(0.24, lit = 1.2, occ = 0.2, g = 1) { a, b, _, _ ->
                val q = b * TAU
                val R = 0.38
                val r = 0.075
                var cx: Double
                var cy: Double
                var nx: Double
                var ny: Double
                if (a < 0.18) {
                    cx = -R
                    cy = 0.06 + a / 0.18 * 0.3
                    nx = 1.0
                    ny = 0.0
                } else if (a > 0.82) {
                    cx = R
                    cy = 0.06 + (1 - a) / 0.18 * 0.3
                    nx = 1.0
                    ny = 0.0
                } else {
                    val t = PI - (a - 0.18) / 0.64 * PI
                    cx = cos(t) * R
                    cy = 0.36 + sin(t) * R
                    nx = cos(t)
                    ny = sin(t)
                }
                pt.nx = nx * cos(q)
                pt.ny = ny * cos(q)
                pt.nz = sin(q)
                pt.x = cx + pt.nx * r
                pt.y = cy + pt.ny * r
                pt.z = pt.nz * r
            }
            k.add(0.1, lit = 1.6, col = 1.0, g = 3) { a, b, _, _ ->
                val t = a * TAU
                if (b < 0.6) {
                    pt.x = cos(t) * 0.085
                    pt.y = C + 0.06 + sin(t) * 0.085
                } else {
                    pt.x = (fr(a * 13) - 0.5) * 0.06
                    pt.y = C + 0.02 - fr(b * 9) * 0.2
                }
                pt.z = Z + 0.015
            }
            k.add(0.11, lit = 1.1, col = 0.9, size = 0.65, g = 2, fuzz = 0.008) { a, _, _, _ ->
                val t = a * TAU
                pt.x = cos(t) * 0.86
                pt.z = sin(t) * 0.86
                pt.y = C
            }
        },
        move = move@{ t ->
            val q = sc.age % 8
            val open = ease((q - 2.6) * 2.2) * (1 - ease((q - 7.2) * 2))
            if (pt.g == 1) {
                pt.y += open * 0.22
                val c = cos(open * 0.5)
                val s = sin(open * 0.5)
                val x = pt.x - 0.38
                pt.x = 0.38 + x * c
                pt.z += (-x) * s
            } else if (pt.g == 2) {
                pt.y += 0.55 * sin(t * 2.2) * (1 - open)
                pt.lit *= 1 - open * 0.9
            } else if (pt.g == 3) {
                pt.lit *= 0.7 + open * 0.8
            }
        },
        touch = touch@{ a, _ ->
            val c = a % 8
            if (c < 1.9) {
                Touch(at = v(0.0, 0.35, 0.0), hands = 0.9, feet = on(c, 0.8, 1.5), curl = 0.6)
            } else if (c < 3.4) {
                Touch(at = v(0.0, -0.33, 0.28), hands = on(c, 2.3, 2.95), sniff = on(c, 2.0, 2.5), pat = on(c, 2.6, 2.9),
                    nod = bump(c, 2.66, 0.1) * (-0.5), wag = on(c, 2.8, 3.4) * 1.4)
            } else {
                Touch(at = v(0.0, 0.5, 0.0), curl = 0.5 * sin(c * 2), wag = 0.5)
            }
        },
    )

    val all = listOf(
        globe, radar, terminal, constellation, tank, hourglass, vortex, book, write, envelope, calendar, clock,
        picture, cloud, checklist, gears, record, map, house, lock,
    )
}
