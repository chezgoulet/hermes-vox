package com.hermesvox.avatar.objects

import com.hermesvox.avatar.*
import kotlin.math.*

/**
 * Further objects for everyday work: parcels, bells, charts, branches.
 */
internal class MoreObjects(private val pt: Particle, private val sc: Scene) {

    private fun bump(x: Double, c: Double, w: Double) = exp(-sq((x - c) / w))
    private fun on(c: Double, a: Double, b: Double) = if (c > a && c < b) 1.0 else 0.0
    private fun cone(y: Double) = if (y > 0.1) 0.2 else lerp(0.82, 0.2, clamp((y + 0.9) / 1, 0.0, 1.0))
    private val PT = 6.0
    private var lid = 1.0
    private var sw = 0.0
    private var fl = 0.0
    private val CT = 5.5
    private val BH = v(0.35, 0.6, 0.5, 0.9, 1.15, 1.6)
    private fun bx(i: Double) = -0.88 + i * 0.35
    private val CHT = 0.62
    private val stepped = DoubleArray(6)
    private val lastPiece = route(7.0, arrayOf(v(0.0, 1.4, 0.8, 0.47), v(3.0, 1.0, 0.42, 0.12), v(3.5, 1.25, 0.7, 0.5), v(4.3, 0.2,
        1.1, 0.5), v(5.1, -1.1, 0.3, 0.4), v(6.0, -0.1, 0.2, -0.7), v(6.6, 1.15, 0.6, 0.1)))
    private val QT = 7.0
    private fun tab(q: Double, s: Double): Double {
        val d = q - 0.5
        return if (abs(d) < 0.13) s * (0.06 + sqrt(max(0.0, 0.13 * 0.13 - d * d)) * 1.15) else 0.0
    }
    private val LN = v(-0.55, 0.0, 0.55)
    private val commits = arrayOf(v(0.0, -0.95), v(0.0, -0.5), v(1.0, -0.2), v(2.0, 0.05), v(1.0, 0.25), v(0.0, 0.45), v(2.0,
        0.55), v(0.0, 0.9))
    private val branches = arrayOf(v(0.0, 1.0), v(1.0, 2.0), v(2.0, 4.0), v(4.0, 5.0), v(1.0, 5.0), v(2.0, 3.0), v(3.0, 6.0),
        v(5.0, 7.0), v(6.0, 7.0))
    private fun gp(i: Double) = v(LN[commits[i][0]], commits[i][1], 0.25 * (commits[i][0] - 1))
    private val climb = v(0.0, 1.0, 2.0, 3.0, 6.0, 7.0, 5.0, 4.0, 2.0, 1.0)
    private val since = DoubleArray(8)
    private val HB = 1.0
    private var pulse = 0.0

    /** Research and experiments. It bubbles while the experiment runs. It stirs the mixture with its tail. */
    val flask = AvatarObject(
        id = "flask",
        elev = 0.2, size = 0.25,
        act = act@{ a ->
            v(cos(a * 2) * 0.36, -0.62 + 0.12 * sin(a * 1.1), sin(a * 2) * 0.36)
        },
        build = { k ->
            k.turn(0.28, profile = profile(arrayOf(v(0.8, -0.92), v(0.84, -0.86), v(0.52, -0.4), v(0.2, 0.1), v(0.2, 0.5),
                v(0.2, 0.85))), lit = 0.7, occ = 0.05)
            k.ring(0.07, v(0.0, 0.88, 0.0), 0.25, 'y', lit = 1.4)
            k.ring(0.06, v(0.0, -0.92, 0.0), 0.8, 'y', lit = 1.1)
            k.add(0.36, g = 1, lit = 0.8, occ = 0.06) { a, b, c, _ ->
                val y = -0.9 + 0.62 * pow(c, 1.3)
                val r = cone(y) * 0.93 * sqrt(b)
                pt.u = a * TAU
                pt.v = r
                pt.y = y
                pt.nx = cos(pt.u)
                pt.nz = sin(pt.u)
                pt.ny = 0.4
            }
            k.add(0.1, g = 1, lit = 1.5, col = 0.6) { a, b, _, _ ->
                pt.u = a * TAU
                pt.v = sqrt(b) * 0.4
                pt.y = -0.28
            }
            k.add(0.13, g = 2, lit = 1.5, col = 1.2, size = 0.6) { a, b, c, _ ->
                pt.orb(b, c)
                pt.u = floor(a * 18)
            }
        },
        move = move@{ t ->
            if (pt.g == 1) {
                val a = pt.u + t * 1.7 * (1.2 - pt.v)
                val d = if (pt.y < (-0.3)) 0.0 else 0.1 * sq(pt.v / 0.4) - 0.05
                pt.col = max(pt.col, 0.5 + 0.5 * sin(a * 2 + pt.y * 7 - t)) * 0.95
                pt.x = cos(a) * pt.v
                pt.z = sin(a) * pt.v
                pt.y += d
            } else if (pt.g == 2) {
                val k = pt.u
                val q = fr(t * (0.22 + 0.2 * hash(k)) + hash(k + 4))
                val y = -0.85 + 1.9 * q
                val r = cone(y) * 0.7 * hash(k + 9)
                val a = k * 2.4 + t
                val s = 0.02 + 0.03 * hash(k + 1)
                pt.x = cos(a) * r + pt.nx * s
                pt.z = sin(a) * r + pt.nz * s
                pt.y = y + pt.ny * s
                pt.lit *= minOf(1.0, (1 - q) * 5, q * 10)
            }
        },
        touch = touch@{ a, p ->
            Touch(at = v((-p[0]) * 0.5, p[1] + 0.3, (-p[2]) * 0.5), curl = 1.3, wag = 0.9, lift = -0.3, hands = 0.5,
                sniff = on(fr(a / 5.7), 0.1, 0.3))
        },
    )

    /** Shipping or deploying. It lifts off when the release goes out. It races the rocket, looping round it on the way up. */
    val rocket = AvatarObject(
        id = "rocket",
        elev = 0.12, size = 0.3,
        act = act@{ a ->
            val q = a * 2
            v(cos(q) * 0.68, -0.1 + 0.62 * sin(a * 0.75), sin(q) * 0.68)
        },
        build = { k ->
            k.turn(0.4, profile = profile(arrayOf(v(0.2, -0.55), v(0.27, -0.3), v(0.3, 0.0), v(0.28, 0.35), v(0.19, 0.7),
                v(0.09, 0.92), v(0.01, 1.05))), lit = 1.05, occ = 0.22, g = 1)
            k.ring(0.05, v(0.0, 0.45, 0.0), 0.255, 'y', lit = 1.4, col = 1.0, g = 1)
            k.ring(0.04, v(0.0, -0.55, 0.0), 0.2, 'y', lit = 1.4, g = 1)
            k.ring(0.05, v(0.0, 0.15, 0.3), 0.1, 'z', lit = 1.7, col = 1.4, g = 1, fuzz = 0.01)
            for (q in v(0.0, TAU / 3, TAU * 2 / 3)) {
                k.add(0.06, lit = 1.1, col = 0.95, occ = 0.15, g = 1) { a, b, _, _ ->
                    val u = a
                    val h = lerp(0.45, 0.2, u) * b
                    pt.x = cos(q + 0.5) * (0.25 + u * 0.3)
                    pt.z = sin(q + 0.5) * (0.25 + u * 0.3)
                    pt.y = -0.75 + h + (1 - u) * 0.15
                    pt.nx = -sin(q + 0.5)
                    pt.nz = cos(q + 0.5)
                }
            }
            k.add(0.2, g = 2, lit = 1.5) { a, b, c, _ ->
                pt.u = a
                pt.v = b * TAU
                pt.x = sqrt(c)
            }
            k.add(0.07, g = 3, lit = 0.8, size = 0.5) { a, b, _, _ ->
                pt.u = floor(a * 26)
                pt.v = b
            }
        },
        move = move@{ t ->
            val j = 0.012 * sin(t * 40)
            if (pt.g == 1) {
                pt.x += j
                pt.y += 0.04 * sin(t * 2)
            } else if (pt.g == 2) {
                val q = fr(pt.u + t * 1.3)
                val r = 0.17 * pt.x * sin(PI * min(1.0, q * 0.8 + 0.25))
                pt.x = cos(pt.v) * r + j
                pt.z = sin(pt.v) * r
                pt.y = -0.56 - q * 0.62 + 0.04 * sin(t * 2)
                pt.lit *= (1 - q) * 1.3
                pt.col = clamp(1.7 - q * 1.5, 0.5, 1.6)
            } else {
                val k = pt.u
                val q = fr(hash(k) + t * 0.55)
                pt.x = (hash(k + 5) * 2 - 1) * 1.15
                pt.z = (hash(k + 9) * 2 - 1) * 0.8
                pt.y = 1.1 - q * 2.2 + pt.v * 0.16
                pt.lit *= sin(q * PI)
            }
        },
        touch = touch@{ a, p ->
            Touch(at = v(0.0, p[1] + 0.35, 0.0), hands = if (fr(a / 3.14) < 0.35) 1.0 else 0.0, wag = 1.3, sniff = on(fr(a /
                6.3), 0.6, 0.7))
        },
    )

    /** Installing or receiving something. The flaps open and the contents rise out. It plays peekaboo in the box. */
    val parcel = AvatarObject(
        id = "parcel",
        elev = 0.42, yaw = -0.5, size = 0.3,
        act = route(PT, arrayOf(v(0.0, 0.0, -0.35, 0.0), v(0.7, 0.1, -0.35, 0.1), v(1.2, 0.0, 0.15, 0.0), v(1.6, 0.0, 0.75,
            0.05), v(2.1, 0.35, 0.95, 0.3), v(2.9, 1.1, 0.3, 0.4), v(3.7, 0.4, 0.2, 1.05), v(4.3, -0.5, 0.7, 0.6), v(4.8,
            -0.1, 0.8, 0.05), v(5.3, 0.0, 0.0, 0.0))),
        tick = {
            val c = sc.age % PT
            lid = max(ease((c - 0.95) * 4) * (1 - ease((c - 5.35) * 3)), 0.03)
        },
        build = { k ->
            val H = 0.62
            val Y = -0.3
            val h = 0.5
            k.box(0.22, v(0.0, Y, 0.0), v(H, h, H), lit = 1.2)
            for (s in v(-1.0, 1.0)) {
                k.plate(0.07, v(0.0, Y, s * H), v(H, 0.0, 0.0), v(0.0, h, 0.0), lit = 0.5, occ = 0.25, deep = 0.1)
                k.plate(0.07, v(s * H, Y, 0.0), v(0.0, 0.0, H), v(0.0, h, 0.0), lit = 0.5, occ = 0.25, deep = 0.1)
                k.plate(0.03, v(0.0, Y, s * (H + 0.005)), v(0.07, 0.0, 0.0), v(0.0, h, 0.0), lit = 1.0, col = 1.0)
            }
            k.add(0.34, g = 1, occ = 0.15) { a, b, c, _ ->
                pt.u = floor(a * 4)
                pt.v = b
                pt.x = c * 2 - 1
                val e = b > 0.96 || abs(pt.x) > 0.97
                pt.lit = if (e) 1.4 else 0.5
            }
            k.add(0.16, g = 2, col = 1.0, lit = 1.3, size = 0.6) { a, b, c, _ ->
                pt.u = a * TAU
                pt.v = b
                pt.x = c
            }
        },
        move = move@{ t ->
            val H = 0.62
            if (pt.g == 1) {
                val q = lid * 2.1 + 0.02
                val r = pt.v * 0.6
                val a = pt.u * PI / 2
                val o = H - r * cos(q)
                val y = 0.2 + r * sin(q)
                val w = pt.x * H
                pt.nx = cos(a) * sin(q)
                pt.ny = cos(q)
                pt.nz = sin(a) * sin(q)
                pt.x = cos(a) * o - sin(a) * w
                pt.z = sin(a) * o + cos(a) * w
                pt.y = y + pt.u % 2 * 0.01
            } else if (pt.g == 2) {
                val q = fr(pt.v + t * 0.35)
                val r = (0.1 + 0.4 * q) * pt.x
                pt.x = cos(pt.u + t) * r
                pt.z = sin(pt.u + t) * r
                pt.y = -0.3 + q * 1.2
                pt.lit *= lid * sin(q * PI)
            }
        },
        touch = touch@{ a, _ ->
            val c = a % 6
            if (c < 1.6) {
                Touch(at = v(0.1, 0.22, 0.05), hands = on(c, 0.5, 1.5), pat = on(c, 0.4, 1.0), feet = on(c, 1.0, 1.6),
                    sniff = on(c, 0.0, 0.5), wag = on(c, 1.0, 2.0))
            } else if (c < 3) {
                Touch(at = v(0.5, -0.2, 0.6), curl = 0.8 * sin(a * 5))
            } else {
                Touch(at = v(0.0, 0.1, 0.0), sniff = on(c, 3.3, 4.6), hands = on(c, 4.1, 5.0), wag = on(c, 4.4, 5.4) * 1.3)
            }
        },
    )

    /** Reminders and notifications. It swings,
        and the sound spreads in rings. It runs rings under the bell and nudges it each time. */
    val bell = AvatarObject(
        id = "bell",
        elev = 0.12, size = 0.3,
        act = act@{ a ->
            v(cos(a * 1.9) * 0.86, -0.5 + 0.12 * sin(a * 3.8), sin(a * 1.9) * 0.5)
        },
        tick = {
            sw = 0.34 * sin(sc.age * 1.9 + 0.5)
        },
        build = { k ->
            k.turn(0.62, profile = profile(arrayOf(v(0.05, 0.7), v(0.2, 0.66), v(0.32, 0.5), v(0.37, 0.2), v(0.42, -0.12),
                v(0.55, -0.36), v(0.66, -0.46))), lit = 1.1, occ = 0.2, g = 1)
            k.ring(0.08, v(0.0, -0.46, 0.0), 0.66, 'y', lit = 1.6, g = 1, fuzz = 0.015)
            k.ring(0.04, v(0.0, 0.8, 0.0), 0.1, 'z', lit = 1.5, g = 1, fuzz = 0.012)
            k.ring(0.04, v(0.0, 0.2, 0.0), 0.375, 'y', lit = 1.5, col = 1.0, g = 1)
            k.ball(0.08, v(0.0, -0.55, 0.0), 0.1, lit = 1.5, col = 1.0, g = 2, occ = 0.2)
            k.add(0.14, g = 3, col = 0.9, size = 0.6) { a, b, _, _ ->
                pt.u = floor(a * 3)
                pt.v = b
            }
        },
        move = move@{ t ->
            if (pt.g == 3) {
                val s = if (pt.v < 0.5) -1.0 else 1.0
                val q = fr(t * 0.6 + pt.u / 3)
                val r = 0.7 + q * 0.6
                val a = (fr(pt.v * 2) - 0.5) * 1.1
                pt.x = s * cos(a) * r
                pt.y = -0.05 + sin(a) * r
                pt.lit = 1.3 * (1 - q) * min(1.0, q * 8)
            } else {
                pt.rotZ(if (pt.g == 2) sw * 1.5 else sw, 0.0, 0.8)
            }
        },
        touch = touch@{ a, _ ->
            val c = fr(a * 1.9 / PI)
            Touch(at = v(0.0, -0.52, 0.0), hands = on(c, 0.1, 0.3), curl = 1.5 * bump(c, 0.6, 0.1) - 0.5 * bump(c, 0.4, 0.1),
                wag = 0.4, sniff = on(fr(a / 5), 0.8, 0.9))
        },
    )

    /** Taking or sharing a photo. The shutter closes, and it flashes. It poses for a portrait, and the flash goes off. */
    val camera = AvatarObject(
        id = "camera",
        elev = 0.16, yaw = -0.5, size = 0.3,
        act = route(CT, arrayOf(v(0.0, 1.1, 0.7, 0.3), v(0.9, 0.6, 0.35, 1.1), v(1.7, 0.1, 0.05, 0.95), v(2.4, 0.0, 0.02,
            0.9), v(2.9, -0.1, 0.1, 0.95), v(3.5, -0.8, 0.55, 0.9), v(4.3, -1.1, 0.85, -0.1), v(5.0, 0.0, 1.05, -0.4))),
        tick = {
            val c = sc.age % CT - 2.35
            fl = if (c > 0) exp((-c) * 3.2) else 0.0
        },
        build = { k ->
            k.box(0.17, v(0.0, -0.08, 0.0), v(0.95, 0.55, 0.22), lit = 1.1)
            k.plate(0.13, v(0.0, -0.08, 0.22), v(0.95, 0.0, 0.0), v(0.0, 0.55, 0.0), lit = 0.4, occ = 0.26, deep = 0.2)
            k.plate(0.06, v(0.0, -0.08, -0.22), v(0.95, 0.0, 0.0), v(0.0, 0.55, 0.0), lit = 0.3, occ = 0.2, deep = 0.3)
            k.box(0.06, v(-0.05, 0.58, 0.0), v(0.32, 0.12, 0.15), lit = 1.1)
            k.plate(0.05, v(-0.05, 0.58, 0.15), v(0.24, 0.0, 0.0), v(0.0, 0.08, 0.0), lit = 1.0, col = 1.2, g = 2)
            k.disc(0.04, v(0.68, 0.5, 0.0), 0.1, 'y', lit = 1.5, col = 1.0)
            for (o in arrayOf(v(0.46, 0.24), v(0.46, 0.4), v(0.4, 0.5))) {
                k.ring(0.05, v(0.0, -0.08, o[1]), o[0], 'z', lit = 1.4)
            }
            k.add(0.1, lit = 0.9, occ = 0.15) { a, b, _, _ ->
                val t = a * TAU
                val r = 0.46
                pt.nx = cos(t)
                pt.ny = sin(t)
                pt.x = pt.nx * r
                pt.y = -0.08 + pt.ny * r
                pt.z = 0.24 + b * 0.16
            }
            k.add(0.18, g = 1, lit = 1.0, col = 0.2) { a, b, _, _ ->
                pt.u = a * TAU
                pt.v = b
            }
        },
        move = move@{ t ->
            if (pt.g == 1) {
                val o = 0.1 + 0.2 * (1 - min(1.0, fl * 1.5)) + 0.02 * sin(t)
                val n = 7.0
                val s = TAU / n
                val a = pt.u
                val q = ((a + t * 0.1) % s + s) % s - s / 2
                val r = lerp(o / cos(q) * cos(s / 2), 0.38, pt.v)
                pt.x = cos(a) * r
                pt.y = -0.08 + sin(a) * r
                pt.z = 0.42 + 0.05 * (1 - pt.v)
                pt.lit *= 0.5 + (if (pt.v < 0.08) 1.4 else 0.5 * abs(q) / s * 2)
                pt.col = if (pt.v < 0.08) 1.2 else 0.15
            }
            pt.lit *= 1 + (if (pt.g == 2) 5.0 else 0.9) * fl
            pt.col += fl * (if (pt.g == 2) 1.0 else 0.3)
        },
        touch = touch@{ a, _ ->
            val c = a % 5.5
            if (c > 1.3 && c < 3.1) {
                Touch(at = v(0.0, -0.0, 1.7), hands = on(c, 1.5, 2.9), one = 1.0, pat = 1.0, curl = 0.9, lift = 0.5,
                    wag = on(c, 2.3, 3.0))
            } else {
                Touch(at = v(0.0, -0.08, 0.45), sniff = on(c, 0.2, 1.2), nod = bump(c, 3.2, 0.2) * 0.5, wag = on(c, 3.2, 4.0))
            }
        },
    )

    /** Travel and bookings. It banks gently as the clouds go by. It does barrel rolls round the wings. */
    val plane = AvatarObject(
        id = "plane",
        elev = 0.34, yaw = -0.45, size = 0.3,
        act = act@{ a ->
            v(0.85 * sin(a * 0.8), 0.48 * cos(a * 2.2), 0.48 * sin(a * 2.2))
        },
        build = { k ->
            k.add(0.36, lit = 1.1, occ = 0.22, g = 1) { a, b, _, _ ->
                val x = b * 2 - 1
                val r = 0.15 * pow(max(0.0, 1 - pow(abs(x), if (x > 0) 5.0 else 2.2)), 0.5)
                val t = a * TAU
                pt.ny = sin(t)
                pt.nz = cos(t)
                pt.x = x * 1.05
                pt.y = pt.ny * r + (if (x < 0) x * x * 0.08 else 0.0)
                pt.z = pt.nz * r
            }
            for (s in v(-1.0, 1.0)) {
                k.add(0.17, occ = 0.2, g = 1) { a, b, c, _ ->
                    val u = a
                    val w = lerp(0.34, 0.12, u)
                    val e = c < 0.35
                    pt.x = 0.22 - u * 0.42 + ((if (e) (if (b < 0.5) 0.0 else 1.0) else b) - 0.5) * w
                    pt.z = s * (0.1 + u * 0.95)
                    pt.y = -0.03 + u * 0.1
                    pt.ny = 1.0
                    pt.lit = if (e) 1.4 else 0.75
                    pt.col = if (u > 0.88) 1.0 else 0.05
                }
                k.add(0.05, lit = 1.1, occ = 0.15, g = 1) { a, b, _, _ ->
                    pt.x = -0.86 - a * 0.14 + (b - 0.5) * 0.18
                    pt.z = s * (0.04 + a * 0.34)
                    pt.y = 0.09
                    pt.ny = 1.0
                }
            }
            k.add(0.06, lit = 1.2, col = 0.95, occ = 0.15, g = 1) { a, b, _, _ ->
                pt.x = -0.8 - a * 0.22 + (b - 0.5) * 0.2
                pt.y = 0.12 + a * 0.36
                pt.nz = 1.0
            }
            k.add(0.04, lit = 1.6, col = 1.4, size = 0.6, g = 1) { a, b, _, _ ->
                pt.x = 0.55 - floor(a * 11) * 0.11
                pt.y = 0.05 + (b - 0.5) * 0.02
                pt.z = 0.15
            }
            k.add(0.1, g = 2, lit = 0.55, size = 1.0) { a, b, c, _ ->
                pt.u = floor(a * 9)
                pt.orb(b, c)
            }
        },
        move = move@{ t ->
            if (pt.g == 1) {
                val r = 0.16 * sin(t * 0.9)
                val c = cos(r)
                val s = sin(r)
                val y = pt.y
                pt.y = y * c - pt.z * s + 0.05 * sin(t * 1.3)
                pt.z = y * s + pt.z * c
            } else {
                val k = pt.u
                val q = fr(hash(k) + t * 0.2)
                val x = 1.35 - q * 2.7
                val r = 0.06 + 0.08 * hash(k + 2)
                pt.x = x + pt.nx * r * 2
                pt.y = (hash(k + 4) * 2 - 1) * 0.8 + pt.ny * r * 0.6
                pt.z = (hash(k + 6) * 2 - 1) * 1 + pt.nz * r
                pt.lit *= sin(q * PI)
            }
        },
        touch = touch@{ a, p ->
            val q = a * 2.2
            Touch(at = v(p[0], 0.0, sin(q) * 0.25), hands = if (abs(p[0]) < 0.55) 1.0 else 0.0,
                feet = if (abs(p[0]) < 0.5) 0.8 else 0.0, curl = 0.6 * sin(a * 3), wag = 0.5, sniff = on(fr(a / 7.8), 0.7, 0.8))
        },
    )

    /** Numbers, money and trends. The bars grow to their values. It uses the bars as stairs and tests every step. */
    val chart = AvatarObject(
        id = "chart",
        elev = 0.26, yaw = -0.4, size = 0.28,
        act = act@{ a ->
            val n = a / CHT % 9
            val i = floor(n)
            val f = n - i
            fun top(i: Double) = -0.72 + BH[i] * 0.98
            if (i < 5) {
                return@act v(lerp(bx(i), bx(i + 1), f), lerp(top(i), top(i + 1), f) + 0.1 + 0.28 * arc(f), 0.0)
            }
            val g = (n - 5) / 4
            val e = ease(g)
            v(lerp(bx(5.0), bx(0.0), e), lerp(top(5.0), top(0.0), e) + 0.1 + 0.35 * sin(g * PI), 0.95 * sin(g * PI))
        },
        tick = {
            for (i0 in 0 until 6) {
                val i = i0.toDouble()
                stepped[i] = ((sc.age / CHT - i) % 9 + 9) % 9 * CHT
            }
        },
        build = { k ->
            for (i0 in 0 until 6) {
                val i = i0.toDouble()
                val w = 0.1 + BH[i] * 0.05
                k.add(w, g = 1, occ = 0.22) { a, b, c, _ ->
                    val f = floor(c * 5)
                    val s = 0.13
                    if (f == 4.0) {
                        pt.x = (a * 2 - 1) * s
                        pt.z = (b * 2 - 1) * s
                        pt.y = 1.0
                        pt.ny = 1.0
                        pt.lit = 1.6
                    } else {
                        val q = f * PI / 2
                        pt.nx = cos(q)
                        pt.nz = sin(q)
                        val o = a * 2 - 1
                        pt.x = (if (abs(pt.nx) > 0.5) pt.nx else o) * s
                        pt.z = (if (abs(pt.nz) > 0.5) pt.nz else o) * s
                        pt.y = b
                        pt.lit = if (abs(o) > 0.9) 1.5 else 0.7
                    }
                    pt.u = i
                    pt.col = if (i == 5.0) 0.95 else 0.04
                }
            }
            k.line(0.08, arrayOf(v(-1.1, -0.72, 0.3), v(1.1, -0.72, 0.3)), lit = 1.0)
            k.line(0.06, arrayOf(v(-1.1, -0.72, 0.3), v(-1.1, 0.9, 0.3)), lit = 0.9)
            k.line(0.1, arrayOf(v(bx(0.0), -0.6 + BH[0] * 0.98, 0.28), v(bx(1.0), -0.6 + BH[1] * 0.98, 0.28), v(bx(2.0),
                -0.6 + BH[2] * 0.98, 0.28), v(bx(3.0), -0.6 + BH[3] * 0.98, 0.28), v(bx(4.0), -0.6 + BH[4] * 0.98, 0.28),
                v(bx(5.0), -0.6 + BH[5] * 0.98, 0.28)), lit = 1.5, col = 1.0, g = 2)
        },
        move = move@{ t ->
            val r = ease(sc.age * 0.9)
            if (pt.g == 1) {
                val s = stepped[pt.u]
                val k = BH[pt.u] * 0.98 * r * (1 - 0.13 * exp((-s) * 5) * cos(s * 16))
                pt.y = -0.72 + pt.y * k
                pt.x += bx(pt.u)
                pt.lit *= 1 + 0.9 * exp((-s) * 3)
            } else if (pt.g == 2) {
                if (pt.u > fr(t * 0.12) * 1.6) {
                    pt.lit = 0.0
                }
            }
        },
        touch = touch@{ a, p ->
            val n = a / 0.62 % 9
            val f = fr(n)
            if (n < 5) {
                Touch(at = v(p[0] + (if (f < 0.5) -0.02 else 0.05), p[1] - 0.3, 0.0), hands = on(f, 0.5, 0.97),
                    feet = if (f < 0.25 || f > 0.7) 1.0 else 0.0, lift = bump(f, 0.5, 0.2) * 0.7, wag = bump(f, 0.1, 0.12))
            } else {
                Touch(at = v(0.87, 0.8, 0.0), sniff = on(n, 5.0, 6.0), hands = on(n, 5.0, 5.8), pat = 1.0, wag = 1.0)
            }
        },
    )

    /** An idea or a suggestion. It flickers, then it has it. It races round inside until the bulb lights up. */
    val bulb = AvatarObject(
        id = "bulb",
        elev = 0.15, size = 0.25,
        act = act@{ a ->
            val r = 0.36 + 0.06 * sin(a * 1.3)
            v(cos(a * 2.6) * r, 0.32 + 0.2 * sin(a * 1.5), sin(a * 2.6) * r)
        },
        build = { k ->
            k.turn(0.42, profile = profile(arrayOf(v(0.2, -0.42), v(0.26, -0.25), v(0.45, 0.0), v(0.62, 0.25), v(0.62, 0.5),
                v(0.48, 0.78), v(0.25, 0.93), v(0.02, 0.98))), lit = 0.75, occ = 0.05, g = 1)
            k.add(0.2, occ = 0.2) { a, b, _, _ ->
                val t = a * TAU
                val y = -0.45 - b * 0.38
                val r = 0.2 + 0.02 * sin(b * 40)
                pt.nx = cos(t)
                pt.nz = sin(t)
                pt.x = pt.nx * r
                pt.z = pt.nz * r
                pt.y = y
                pt.lit = 0.7 + 0.7 * (if (sin(b * 40) > 0) 1.0 else 0.0)
            }
            k.ball(0.03, v(0.0, -0.88, 0.0), 0.09, lit = 1.3)
            k.line(0.14, arrayOf(v(-0.12, -0.4, 0.0), v(-0.16, 0.2, 0.0), v(-0.1, 0.36, 0.0), v(-0.05, 0.22, 0.0), v(0.0,
                0.38, 0.0), v(0.05, 0.22, 0.0), v(0.1, 0.36, 0.0), v(0.16, 0.2, 0.0), v(0.12, -0.4, 0.0)), lit = 1.8,
                col = 1.1, g = 2, fuzz = 0.008)
            k.add(0.14, g = 3, col = 1.0, size = 0.65) { a, b, _, _ ->
                val q = floor(a * 11) / 11 * TAU
                val e = 0.75 + b * 0.22
                pt.u = q
                pt.v = e
            }
            k.add(0.07, g = 4, col = 0.9, lit = 0.9) { a, b, c, _ ->
                pt.orb(a, b)
                val r = pow(c, 0.6) * 0.5
                pt.x = pt.nx * r
                pt.y = 0.35 + pt.ny * r
                pt.z = pt.nz * r
            }
        },
        move = move@{ t ->
            val c = t % 6
            val on = if (c < 2) 0.15 + 0.25 * (if (sin(t * 23) > 0.7) 1.0 else 0.0) + c * 0.12 else if (c < 5.4) 1.0 else 1 -
                ease((c - 5.4) * 2) * 0.85
            if (pt.g == 1) {
                pt.lit *= 0.7 + 0.6 * on
                pt.col = 0.28 * on
            } else if (pt.g == 2) {
                pt.lit *= 0.3 + 1.2 * on
            } else if (pt.g == 4) {
                pt.lit *= on * 1.3
            } else if (pt.g == 3) {
                val r = pt.v + 0.06 * sin(t * 3)
                pt.x = cos(pt.u) * r
                pt.y = 0.35 + sin(pt.u) * r
                if (pt.y < (-0.25)) {
                    pt.lit = 0.0
                }
                pt.lit *= if (on > 0.5) on * 1.3 else 0.0
            }
        },
        touch = touch@{ a, _ ->
            Touch(at = v(0.0, 0.25, 0.0), hands = if (a % 6 < 2) 1.0 else 0.0, pat = 1.0, wag = if (a % 6 < 2) 1.5 else 0.5,
                sniff = on(a % 6, 2.4, 3.1))
        },
    )

    /** Using or learning a skill. The last piece slides into place. It pushes the last piece in with its nose. */
    val puzzle = AvatarObject(
        id = "puzzle",
        elev = 0.2, yaw = -0.35, size = 0.32,
        act = act@{ a ->
            val c = a % QT
            if (c < 3) {
                val g = ease((c - 0.5) / 2.3)
                return@act v(lerp(1.4, 1.0, g), lerp(0.8, 0.42, g), lerp(0.47, 0.12, g))
            }
            lastPiece(a)
        },
        build = { k ->
            k.add(0.74, lit = 1.4, g = 1, fuzz = 0.006) { a, b, c, _ ->
                val i = floor(a * 4)
                val e = floor(b * 4)
                val q = fr(b * 4)
                val s = arrayOf(v(1.0, -1.0, 0.0, 0.0), v(0.0, 0.0, -1.0, 1.0), v(0.0, 0.0, 0.0, 0.0))
                val z = if (c < 0.5) 0.06 else -0.06
                val X = i % 2
                val Y = floor(i / 2)
                var x = if (e == 0.0) q else if (e == 1.0) 1.0 else if (e == 2.0) 1 - q else 0.0
                var y = if (e == 0.0) 0.0 else if (e == 1.0) q else if (e == 2.0) 1.0 else 1 - q
                val inner = e == 1.0 && X == 0.0 || e == 3.0 && X == 1.0
                val innerY = e == 2.0 && Y == 0.0 || e == 0.0 && Y == 1.0
                if (inner) {
                    x += tab(y, if (Y != 0.0) -1.0 else 1.0)
                }
                if (innerY) {
                    y += tab(x, if (X != 0.0) -1.0 else 1.0)
                }
                pt.x = (X + x - 1) * 0.76
                pt.y = (Y + y - 1) * 0.76
                pt.z = z
                pt.u = i
                pt.col = if (i == 3.0) 1.0 else if (i == 1.0) 0.3 else 0.03
            }
            k.add(0.26, lit = 0.6, g = 1, occ = 0.2) { a, b, c, _ ->
                val i = floor(a * 4)
                pt.x = (i % 2 + b - 1) * 0.76
                pt.y = (floor(i / 2) + c - 1) * 0.76
                pt.z = 0.055
                pt.nz = 1.0
                pt.u = i
                pt.col = if (i == 3.0) 1.0 else 0.03
            }
        },
        move = move@{ t ->
            val c = t % QT
            val g = ease((c - 0.5) / 2.3) * (1 - ease((c - 6.2) / 0.8))
            val s = c - 2.75
            val w = if (s > 0) exp((-s) * 3) else 0.0
            if (pt.u == 3.0) {
                pt.x += (1 - g) * 0.4
                pt.y += (1 - g) * 0.38
                pt.z += (1 - g) * 0.35
            }
            pt.lit *= 1 + 1.5 * w * exp((-sq(far(pt.x - 0.2, pt.y - 0.2) - s * 1.4)) * 12)
        },
        touch = touch@{ a, p ->
            val c = a % 7
            Touch(at = v(p[0] - 0.3, p[1] - 0.06, p[2] - 0.04), hands = if (c < 3.3) 1.0 else 0.0, feet = on(c, 0.5, 3.0) *
                0.8, wag = on(c, 0.5, 2.9), pat = on(c, 2.8, 3.3), sniff = on(c, 4.0, 4.8), nod = bump(c, 2.85, 0.12) *
                (-0.4), curl = on(c, 5.0, 6.0) * sin(c * 7) * 0.7)
        },
    )

    /** Working in a code repository. Work splits into branches and merges back. It climbs the branches and lights each commit. */
    val branch = AvatarObject(
        id = "branch",
        elev = 0.14, yaw = -0.4, size = 0.3,
        act = act@{ a ->
            val n = a / 0.85 % 10
            val i = floor(n)
            val f = n - i
            val A = gp(climb[i])
            val B = gp(climb[(i + 1) % 10])
            val e = ease(f)
            v(lerp(A[0], B[0], e) + 0.12 * sin(f * PI), lerp(A[1], B[1], f), lerp(A[2], B[2], e) + 0.16 + 0.12 * sin(f * PI))
        },
        tick = {
            for (u0 in 0 until 8) {
                val u = u0.toDouble()
                var m = 9.0
                for (k0 in 0 until 10) {
                    val k = k0.toDouble()
                    if (climb[k] == u) {
                        m = min(m, ((sc.age / 0.85 - k) % 10 + 10) % 10 * 0.85)
                    }
                }
                since[u] = m
            }
        },
        build = { k ->
            k.add(0.52, lit = 1.1, g = 1, occ = 0.1) { a, b, c, _ ->
                val i = floor(a * 9)
                val A = gp(branches[i][0])
                val B = gp(branches[i][1])
                val e = ease(b)
                val w = c * TAU
                pt.nx = cos(w)
                pt.nz = sin(w)
                pt.x = lerp(A[0], B[0], e) + pt.nx * 0.024
                pt.y = lerp(A[1], B[1], b)
                pt.z = lerp(A[2], B[2], e) + pt.nz * 0.024
                pt.u = i
                pt.v = b
                pt.col = if (commits[branches[i][1]][0] == 2.0 || commits[branches[i][0]][0] == 2.0) 0.8 else 0.05
            }
            k.add(0.48, lit = 1.2, g = 2, occ = 0.2) { a, b, c, _ ->
                val i = floor(a * 8)
                val q = gp(i)
                val r = 0.09
                pt.orb(b, c)
                pt.x = q[0] + pt.nx * r
                pt.y = q[1] + pt.ny * r
                pt.z = q[2] + pt.nz * r
                pt.u = i
                pt.col = if (commits[i][0] == 2.0) 1.0 else 0.1
            }
        },
        move = move@{ t ->
            if (pt.g == 2) {
                val s = since[pt.u]
                val q = gp(pt.u)
                val g = 1 + 0.5 * exp((-s) * 4)
                pt.x = q[0] + (pt.x - q[0]) * g
                pt.y = q[1] + (pt.y - q[1]) * g
                pt.z = q[2] + (pt.z - q[2]) * g
                pt.lit *= 0.75 + 1.5 * exp((-s) * 1.8)
            } else {
                pt.lit *= 0.7 + 0.9 * ipow(max(0.0, cos((pt.v - fr(t * 0.5 + pt.u * 0.3)) * 5)), 8)
            }
        },
        touch = touch@{ a, p ->
            Touch(at = v(p[0], p[1] + 0.12, p[2] - 0.2), hands = 1.0, feet = 1.0, pat = 1.0, curl = 0.5 * sin(a * 2.6),
                sniff = bump(fr(a / 0.85), 0.0, 0.15))
        },
    )

    /** Health checks and wellbeing. It beats, and the line runs round it. It bounces in the dip,
        and every landing is a beat. */
    val heart = AvatarObject(
        id = "heart",
        elev = 0.1, yaw = -0.2, size = 0.31,
        act = act@{ a ->
            val f = fr(a / HB)
            v(0.16 * sin(a * 1.3), 0.5 + 0.5 * arc(f), 0.1 + 0.16 * cos(a * 1.3))
        },
        tick = {
            val s = fr(sc.age / HB)
            pulse = exp((-s) * 6) - 0.5 * exp(-sq((s - 0.32) / 0.1))
        },
        build = { k ->
            k.add(0.84, lit = 1.15, col = 0.95, occ = 0.16, g = 1) { a, b, _, _ ->
                val t = a * TAU
                val w = b * 2 - 1
                val m = sqrt(1 - w * w)
                val x = 16 * ipow(sin(t), 3)
                val y = 13 * cos(t) - 5 * cos(2 * t) - 2 * cos(3 * t) - cos(4 * t)
                pt.x = x * 0.052 * m
                pt.y = (y + 2) * 0.052 * m
                pt.z = w * 0.36
                val l = far(pt.x, pt.y, pt.z * 1.6)
                pt.nx = pt.x / l
                pt.ny = pt.y / l
                pt.nz = pt.z * 1.6 / l
            }
            k.add(0.16, g = 2, lit = 1.3, size = 0.7, fuzz = 0.005) { a, b, _, _ ->
                pt.u = a
                pt.v = b
            }
        },
        move = move@{ t ->
            if (pt.g == 1) {
                val s = 1 - 0.13 * pulse
                pt.x *= 2 - s
                pt.y *= s
                pt.z *= 2 - s
                pt.lit *= 1 + 0.7 * max(0.0, pulse)
            } else {
                val x = pt.x
                val y = pt.y
                val a = pt.u * TAU
                val q = fr(pt.u * 3 - t / HB * 0.5)
                val e = if (q > 0.4 && q < 0.6) (if (q < 0.45) (q - 0.4) * (-2.0) else if (q < 0.5) -0.1 + (q - 0.45) *
                    11 else if (q < 0.55) 0.45 - (q - 0.5) * 13 else -0.2 + (q - 0.55) * 4) else 0.0
                pt.x = cos(a) * 1.12 + x
                pt.z = sin(a) * 1.12
                pt.y = -0.12 + e * 0.9 + y
                pt.lit *= if (q > 0.38 && q < 0.62) 1.5 else 0.7
                pt.col = if (q > 0.38 && q < 0.62) 1.3 else 0.1
            }
        },
        touch = touch@{ a, _ ->
            val f = fr(a)
            Touch(at = v(0.0, 0.25, 0.0), hands = if (f < 0.2 || f > 0.7) 1.0 else 0.0, feet = if (f < 0.2 ||
                f > 0.8) 1.0 else 0.0, lift = bump(f, 0.5, 0.2) * 0.7, wag = bump(f, 0.1, 0.12) * 1.2)
        },
    )

    val all = listOf(
        flask, rocket, parcel, bell, camera, plane, chart, bulb, puzzle, branch, heart,
    )
}
