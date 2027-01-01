package com.hermesvox.avatar

/**
 * AvatarForm — the plug an avatar fits into.
 *
 * A form is a body the agent can wear. It is not a character: who is speaking is always Hermes. A
 * form says what it is made of and how it holds itself, and the engine does the rest: where it
 * looks, what it reaches for, when it sniffs, how it turns into an object and back.
 *
 * To add one, write an object that implements this and list it in [AvatarForms.ALL]. Nothing else
 * in the app needs to change. Settings builds its sliders from [abilities], and a form is checked by
 * `AvatarFormsTest` the moment it is listed.
 */
interface AvatarForm {
    /**
     * Stored in preferences, so never change it once shipped. What people read about the form is in
     * the string resources `hv_avatar_<id>_name` and `hv_avatar_<id>_about`.
     */
    val id: String

    /**
     * The skeleton: how many points each curve has. Curve 0 is the spine, from the nose to the end
     * of the tail. What the others are is up to the form; [pose] places them all.
     */
    val curves: IntArray

    /** The spine point whose movement stirs the particles of an object, usually on the tail fin. */
    val tail: Int

    /** Curves below this number can be lent to an object while the avatar plays with it. */
    val core: Int get() = curves.size

    /** What this body can do. Only these get a slider. */
    val abilities: Set<Ability>

    /** Make the body: give each of [n] particles its place along a curve. [rnd] gives 0 to 1. */
    fun grow(n: Int, rnd: () -> Double): Tissue

    /** Place every point of every curve for this moment, with [Rig.put]. */
    fun pose(p: Pose, rig: Rig)
}

/** Something a body may be able to do, and the setting that scales it. */
enum class Ability(val key: String) {
    VOICE("avatar_voice"),
    HANDS("avatar_hands"),
    HEAD("avatar_head"),
    SMELL("avatar_smell"),
    TAIL("avatar_tail"),
}

/** What a particle is part of, which decides how it is lit and how firmly it is held. */
object Kind {
    const val SKIN = 0
    const val FLESH = 1
    const val FIN = 2

    /** Carries the voice: brightens and widens with the sound. */
    const val GILL = 3
    const val EYE = 4
    const val LINE = 5

    /** A speck in the water, not part of the body. The engine adds these itself. */
    const val MOTE = 6
}

/** How many steps of sound run along one [Kind.GILL] curve. */
const val SOUND_BARS = 25

/** One particle's place in the body, filled in by [AvatarForm.grow]. */
class Cell {
    @JvmField var kind = Kind.SKIN

    /** The curve it sits on, how far along (0 to 1), and the offset: side, up, forward. */
    @JvmField var curve = 0
    @JvmField var u = 0.0
    @JvmField var a = 0.0
    @JvmField var b = 0.0
    @JvmField var f = 0.0

    /** The way its surface faces, in the same three directions. */
    @JvmField var na = 0.0
    @JvmField var nb = 0.0
    @JvmField var nf = 0.0
    @JvmField var lit = 1.0
    @JvmField var col = 0.0
    @JvmField var deep = 0.0
    @JvmField var size = 1.0
    @JvmField var occ = 0.2

    /** 0 is held firmly, 1 trails through the water. */
    @JvmField var soft = 0.0

    /** When it lets go to become an object. 0 goes first. */
    @JvmField var order = 0.5

    /** For [Kind.GILL]: a wide soft glow, and which step of the sound it shows (0 to 24). */
    @JvmField var glow = false
    @JvmField var bar = 0

    internal fun clear() {
        kind = Kind.SKIN; curve = 0; u = 0.0; a = 0.0; b = 0.0; f = 0.0; na = 0.0; nb = 0.0; nf = 0.0
        lit = 1.0; col = 0.0; deep = 0.0; size = 1.0; occ = 0.2; soft = 0.0; order = 0.5; glow = false; bar = 0
    }
}

/** A whole body of cells. Written once, when the avatar is first worn. */
class Tissue(val n: Int) {
    internal val kind = ByteArray(n)
    internal val curve = ByteArray(n)
    internal val u = FloatArray(n)
    internal val a = FloatArray(n)
    internal val b = FloatArray(n)
    internal val f = FloatArray(n)
    internal val na = FloatArray(n)
    internal val nb = FloatArray(n)
    internal val nf = FloatArray(n)
    internal val lit = FloatArray(n)
    internal val col = FloatArray(n)
    internal val deep = FloatArray(n)
    internal val size = FloatArray(n)
    internal val occ = FloatArray(n)
    internal val soft = FloatArray(n)
    internal val order = FloatArray(n)
    internal val phase = FloatArray(n)
    internal val glow = BooleanArray(n)
    internal val bar = ByteArray(n)

    /** Each particle's turn to leave, 0 to 1, evenly spread. */
    internal val rank = FloatArray(n)

    internal fun keep(i: Int, c: Cell, ph: Double) {
        kind[i] = c.kind.toByte(); curve[i] = c.curve.toByte(); u[i] = c.u.toFloat()
        a[i] = c.a.toFloat(); b[i] = c.b.toFloat(); f[i] = c.f.toFloat()
        na[i] = c.na.toFloat(); nb[i] = c.nb.toFloat(); nf[i] = c.nf.toFloat()
        lit[i] = c.lit.toFloat(); col[i] = c.col.toFloat(); deep[i] = c.deep.toFloat()
        size[i] = c.size.toFloat(); occ[i] = c.occ.toFloat(); soft[i] = c.soft.toFloat()
        order[i] = c.order.toFloat(); phase[i] = ph.toFloat(); glow[i] = c.glow; bar[i] = c.bar.toByte()
    }

    private fun rankAll(): Tissue {
        val by = (0 until n).sortedBy { order[it] }
        for (j in 0 until n) rank[by[j]] = j.toFloat() / n
        return this
    }

    companion object {
        /** One particle in this many is a speck in the water around the body. */
        private const val WATER = 28

        /**
         * Grow a body. [cell] fills in one particle: `p` runs evenly from 0 to 1 over the whole
         * body, so parts can take fixed shares of it. Specks and the order of leaving are added here.
         */
        fun grow(n: Int, rnd: () -> Double, cell: (p: Double, c: Cell) -> Unit): Tissue {
            val t = Tissue(n)
            val c = Cell()
            for (i in 0 until n) {
                c.clear()
                if (i % WATER == WATER - 1) {
                    c.kind = Kind.MOTE
                    c.u = rnd(); c.a = rnd() * 2 - 1; c.b = rnd() * 2 - 1; c.f = rnd() * 2 - 1
                    c.lit = 0.2 + 0.6 * ipow(rnd(), 4)
                    c.col = if (rnd() < 0.12) 1.0 else 0.0
                    c.size = 0.6 + rnd() * 0.8
                    c.occ = 0.0; c.soft = 1.0; c.order = rnd()
                } else {
                    cell((i + 0.5) / n, c)
                    c.order = clamp(c.order * 0.8 + (rnd() - 0.5) * 0.34, 0.0, 1.3)
                }
                t.keep(i, c, rnd())
            }
            return t.rankAll()
        }
    }
}

/** How the body is held at one moment. Distances are in the animal's own units. */
class Pose {
    @JvmField var yaw = 0.0
    @JvmField var elev = 0.0
    @JvmField var pitch = 0.0
    @JvmField var roll = 0.0
    @JvmField var size = 1.0
    @JvmField var x = 0.0
    @JvmField var y = 0.0
    @JvmField var z = 0.0

    /** The swimming clock, which runs faster when it swims harder, and plain seconds. */
    @JvmField var t = 0.0
    @JvmField var clock = 0.0

    /** The swimming stroke, the bend of the whole body, and how far the tail hangs. */
    @JvmField var wave = 0.0
    @JvmField var curve = 0.0
    @JvmField var lift = 0.0

    /** How wide the gills (or wings, or ears) are spread. */
    @JvmField var flare = 0.0

    /** How much it is speaking, and how strongly the setting lets that show. */
    @JvmField var voice = 0.0
    @JvmField var voiceAmount = 1.0

    /** The point of the spine the body turns around, 0 to 1. */
    @JvmField var centre = 0.4

    /** How fast it is turning. */
    @JvmField var turning = 0.0

    @JvmField var headYaw = 0.0
    @JvmField var headPitch = 0.0
    @JvmField var tailCurl = 0.0
    @JvmField var tailLift = 0.0
    @JvmField var wag = 0.0
    @JvmField var tuck = 0.0
    @JvmField var paddle = 0.0

    /** The bend of the body along the way it came, in eight steps from the neck back. */
    @JvmField val trailYaw = DoubleArray(8)
    @JvmField val trailPitch = DoubleArray(8)

    /** What each of four limbs reaches for: a point, and how far it goes along with it (0 to 1). */
    @JvmField val hand = DoubleArray(16)

    /** The sound the body carries. */
    @JvmField var sound: Sound = Sound.SILENT
}

/** The sound around the avatar, by how long ago it was. 0 is silence, 1 is loud. */
interface Sound {
    fun spoken(ago: Double): Double
    fun heard(ago: Double): Double

    companion object {
        val SILENT = object : Sound {
            override fun spoken(ago: Double) = 0.0
            override fun heard(ago: Double) = 0.0
        }
    }
}
