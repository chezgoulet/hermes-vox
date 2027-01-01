package com.hermesvox.avatar

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** One particle on its way through an object: where it is, which way it faces and how it is lit. */
class Particle {
    @JvmField var x = 0.0
    @JvmField var y = 0.0
    @JvmField var z = 0.0

    /** The surface direction. All zero means a loose speck, which is lit from every side. */
    @JvmField var nx = 0.0
    @JvmField var ny = 0.0
    @JvmField var nz = 0.0
    @JvmField var lit = 1.0

    /** 0 is the body colour, 1 the accent, 2 white. */
    @JvmField var col = 0.0
    @JvmField var deep = 0.0
    @JvmField var size = 1.0

    /** How much light it takes from whatever is behind it. This is what makes things look solid. */
    @JvmField var occ = 0.0

    /** The moving group it belongs to, and two free numbers for that group's motion. */
    @JvmField var g = 0
    @JvmField var u = 0.0
    @JvmField var v = 0.0

    fun rotY(a: Double) {
        val c = cos(a)
        val s = sin(a)
        val px = x * c + z * s
        z = -x * s + z * c
        x = px
        val n = nx * c + nz * s
        nz = -nx * s + nz * c
        nx = n
    }

    fun rotZ(a: Double, cx: Double = 0.0, cy: Double = 0.0) {
        val c = cos(a)
        val s = sin(a)
        val dx = x - cx
        val dy = y - cy
        x = cx + dx * c - dy * s
        y = cy + dx * s + dy * c
    }

    /** Face outwards at a random spot on a ball. */
    fun orb(a: Double, b: Double) {
        val h = b * 2 - 1
        val r = sqrt(1 - h * h)
        val t = a * 2 * PI
        nx = cos(t) * r
        ny = h
        nz = sin(t) * r
    }
}

/** What an object can know about the moment: its own clock, and where the avatar is beside it. */
class Scene {
    /** Seconds since the object was called up. The avatar's path and the object's motion share it. */
    @JvmField var age = 0.0

    /** How full it is, 0 to 1, for objects that fill up over a long job. */
    @JvmField var fill = 0.0

    /** Where the avatar is, or would be, in the object's own space. */
    @JvmField var ax = 0.0
    @JvmField var ay = 0.0
    @JvmField var az = 0.0

    /** True while the avatar is whole and playing with the object, rather than being it. */
    @JvmField var busy = false

    /** The speech level, and whether the object itself stands for the voice. */
    @JvmField var amp = 0.0
    @JvmField var talk = false
}

/** What the body does with an object at one moment. An avatar uses whatever parts it has. */
class Touch(
    /** The point it attends to. */
    @JvmField val at: DoubleArray,
    /** How far hands and feet reach for it, 0 to 1. */
    @JvmField val hands: Double = 0.0,
    @JvmField val feet: Double = 0.0,
    @JvmField val sniff: Double = 0.0,
    /** The tail: curled sideways, curled up, wagging. */
    @JvmField val curl: Double = 0.0,
    @JvmField val lift: Double = 0.0,
    @JvmField val wag: Double = 0.0,
    /** Hands take turns; one hand only; a jerk of the head. */
    @JvmField val pat: Double = 0.0,
    @JvmField val one: Double = 0.0,
    @JvmField val nod: Double = 0.0,
)

fun interface PathAt { operator fun invoke(a: Double): DoubleArray }
fun interface MoveAt { fun move(t: Double) }
fun interface TouchAt { fun touch(a: Double, p: DoubleArray): Touch }
fun interface BuildWith { fun build(k: Kit) }

/**
 * A thing the avatar can become, or play with. [build] places every particle once, when the object
 * is first used. After that only [move] runs, per particle and per frame.
 */
class AvatarObject(
    val id: String,
    /** How far it is tipped towards the viewer, and turned. */
    val elev: Double,
    val yaw: Double = 0.0,
    /** The avatar's size beside it. */
    val size: Double,
    /** The avatar's path around it, by [Scene.age]. */
    val act: PathAt,
    /** Runs once a frame, before any [move]. */
    val tick: (() -> Unit)? = null,
    val build: BuildWith,
    val move: MoveAt,
    val touch: TouchAt,
)
