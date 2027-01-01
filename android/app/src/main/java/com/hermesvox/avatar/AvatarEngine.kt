package com.hermesvox.avatar

import com.hermesvox.avatar.objects.ObjectShelf
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** What the avatar is asked to do. Which one applies is decided by [AvatarDirector]. */
enum class Mood(
    internal val speed: Double,
    internal val flare: Double,
    internal val view: View = View.SWIM,
    internal val hears: Boolean = false,
    internal val speaks: Boolean = false,
    internal val helpers: Boolean = false,
) {
    REST(0.7, 0.22),

    /** Thinking, with no tool running yet. */
    THINK(1.15, 0.3, View.THINK),

    /** Facing you, gills open. */
    LISTEN(0.75, 1.0, View.FACE, hears = true),
    SPEAK(0.9, 0.82, View.TALK, speaks = true),

    /** A tool is running, and there is an object for it. */
    WORK(1.0, 0.2, View.WORK),

    /** It needs an answer from you: face on and still. */
    ASK(0.5, 0.85, View.FACE),

    /** Helper agents are out. */
    HELPERS(0.9, 0.4, helpers = true),

    /** A turn just ended. */
    DONE(0.9, 0.6, View.TALK),
}

/** How the body is turned: three-quarter while it swims, face on only to listen or to ask. */
internal enum class View(val yaw: Double, val elev: Double, val roll: Double, val curve: Double, val lift: Double,
    val centre: Double, val wave: Double, val size: Double) {
    SWIM(-0.72, 0.6, 0.1, 0.25, 0.1, 0.4, 0.85, 1.34),
    THINK(-0.9, 0.5, 0.12, 0.45, 0.06, 0.36, 0.7, 1.36),
    WORK(-0.62, 0.7, 0.06, -0.3, 0.0, 0.27, 0.5, 1.24),
    TALK(-1.2, 0.66, 0.05, 0.6, 0.1, 0.2, 0.34, 1.42),
    FACE(-1.4, 0.3, 0.06, 0.95, 0.22, 0.12, 0.22, 1.9),
}

/**
 * AvatarEngine — one avatar in one body of water.
 *
 * Every particle has a fixed place in the avatar's tissue. Each frame the form poses its skeleton,
 * the particles are placed around it, lit, sorted by depth and handed out far to near. Near
 * particles absorb light from those behind, which is what makes the body solid. A particle can also
 * leave the body and take its place in an object, and come back.
 *
 * It knows nothing of Android or of GL: [step] leaves its result in [out], eight numbers a particle.
 * It is not thread-safe; the render thread owns it.
 */
class AvatarEngine(val n: Int = PARTICLES, form: AvatarForm) : Sound {
    private var seed = 4242L
    private val rnd: () -> Double = { seed = seed * 16807 % 2147483647; seed / 2147483647.0 }

    var form: AvatarForm = form
        private set
    private var rig = Rig(form)
    private var made = HashMap<String, Tissue>()
    private var body: Tissue = grown(form)

    private val pt = Particle()
    private val scene = Scene()
    private val shelf = ObjectShelf(pt, scene)

    /** Five random numbers a particle, which decide its place in any object. */
    private val ids = DoubleArray(n * 5) { rnd() }
    private val pick = FloatArray(n) { rnd().toFloat() }
    private val thin = FloatArray(n) { rnd().toFloat() }
    private val grain = FloatArray(n) { (0.7 + ipow(rnd(), 4) * 0.7).toFloat() }

    private val x = FloatArray(n)
    private val y = FloatArray(n)
    private val z = FloatArray(n)
    private val lit = FloatArray(n)
    private val red = FloatArray(n)
    private val green = FloatArray(n)
    private val blue = FloatArray(n)
    private val absorb = FloatArray(n)

    // where each particle of an object was meant to be a frame ago
    private val goalX = FloatArray(n)
    private val goalY = FloatArray(n)
    private val goalZ = FloatArray(n)
    private val hasGoal = BooleanArray(n)

    private val raw = FloatArray(n * STRIDE)
    private val key = ShortArray(n)
    private val count = IntArray(DEPTHS + 1)

    /** The frame: x, y, depth, size (negative for a soft blob), red, green, blue, absorption. */
    val out = FloatArray(n * STRIDE)

    /** How many particles of [out] to draw. */
    var drawn = n
        private set

    private var bones = Array(1 + HELPERS) { FloatArray(rig.points * 12) }
    private val pose = Pose()
    private val small = Pose()

    var settings = AvatarSettings()
    var mood = Mood.REST
        private set

    /** The object it works with, by id. */
    var objectId = "globe"
        private set
    private var thing: AvatarObject = shelf.of(objectId)
    private val baked = object : LinkedHashMap<String, Baked>(8, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Baked>) = size > KEPT
    }

    /** The speech level right now, and the microphone's, 0 to 1. */
    var speaking = 0.0
    var hearing = 0.0
    private val spokenLog = FloatArray(LOG)
    private val heardLog = FloatArray(LOG)
    private val logTime = DoubleArray(LOG) { Double.NEGATIVE_INFINITY }
    private var logAt = 0

    /** Where the sound comes from. Only a test replaces it. */
    internal var sound: Sound = this
    private val bars = FloatArray(128 * SOUND_BARS)

    private var clock = 0.0
    private var water = 3.0
    private var tempo = 0.7
    private var share = 0.0        // how much of the body is an object
    private var beside = 0.0       // how much it is playing beside one
    private var playing = false
    private var speak = 0.0
    private var hear = 0.0
    private var calm = 1.0
    private var brood = 0.0        // how much of the body is lent to small ones
    private var apart = 0.0        // how far out they are

    // the body's heading is a spring, and the spine bends into the turn
    private var yaw = View.SWIM.yaw
    private var yawSpeed = 0.0
    private var elev = View.SWIM.elev
    private var roll = View.SWIM.roll
    private var curve = View.SWIM.curve
    private var lift = View.SWIM.lift
    private var centre = View.SWIM.centre
    private var wave = View.SWIM.wave
    private var size = View.SWIM.size
    private var flare = 0.22

    private var heading = Double.NaN
    private var bend = 0.0
    private var climb = 0.0
    private var pace = 0.0
    private var extra = 0.0

    // what the head, the hands and the tail are doing, eased
    private var headYaw = 0.0
    private var headPitch = 0.0
    private var headYawSpeed = 0.0
    private var headPitchSpeed = 0.0
    private var hands = 0.0
    private var feet = 0.0
    private var sniff = 0.0
    private var curl = 0.0
    private var tailUp = 0.0
    private var wag = 0.0
    private var pat = 0.0
    private var tuck = 0.0
    private var one = 0.0
    private var lean = 0.0
    private val reachFor = v(0.4, -0.1, 0.0)
    private val trailYaw = DoubleArray(8)
    private val trailPitch = DoubleArray(8)
    private val touching = v(9.0, 9.0, 9.0)
    private val tailAt = v(9.0, 9.0, 9.0)
    private val tailSpeed = v(0.0, 0.0, 0.0)
    private var tailSeen = false
    private var fresh = true

    private var gazeX = 0.0
    private var gazeY = 0.0
    private var gazeTime = Double.NEGATIVE_INFINITY

    private fun grown(f: AvatarForm) = made.getOrPut(f.id) { f.grow(n, rnd) }

    /** Put on another body. The particles keep their places, so one flows into the next. */
    fun wear(f: AvatarForm) {
        if (f.id == form.id) return
        form = f
        body = grown(f)
        rig = Rig(f)
        bones = Array(1 + HELPERS) { FloatArray(rig.points * 12) }
        tailSeen = false
    }

    /** Do this now. [obj] is the object for [Mood.WORK]; its clock starts when it is called up. */
    fun set(next: Mood, obj: String? = null) {
        val id = if (next == Mood.WORK && obj != null && shelf.has(obj)) obj else objectId
        if (next == Mood.WORK && (mood != Mood.WORK || id != objectId)) {
            objectId = id
            thing = shelf.of(id)
            scene.age = 0.15
            scene.fill = 0.04
            hasGoal.fill(false)
            playing = settings.work == WorkStyle.PLAY
        }
        mood = next
    }

    /** Somebody touched the water here, in the avatar's own space. It looks, and comes closer. */
    fun notice(px: Double, py: Double) { gazeX = px; gazeY = py; gazeTime = clock }

    /** Interrupted: it starts, and gathers itself. */
    fun flinch() { yawSpeed += 2.6; headPitchSpeed += 5.0; flare = min(1.0, flare + 0.5); wag = 1.0 }

    // ---- the sound the gills carry ------------------------------------------------------------
    override fun spoken(ago: Double) = heardAt(spokenLog, ago)
    override fun heard(ago: Double) = heardAt(heardLog, ago)

    private fun heardAt(log: FloatArray, ago: Double): Double {
        val want = clock - ago
        var i = logAt
        for (k in 0 until LOG) {
            if (logTime[i] <= want) {
                val j = (i + 1) % LOG
                if (k == 0 || logTime[j] <= logTime[i]) return log[i].toDouble()
                return lerp(log[i].toDouble(), log[j].toDouble(), clamp((want - logTime[i]) / (logTime[j] - logTime[i]), 0.0, 1.0))
            }
            i = (i + LOG - 1) % LOG
        }
        return 0.0
    }

    private fun listen() {
        logAt = (logAt + 1) % LOG
        logTime[logAt] = clock
        spokenLog[logAt] = clamp(speaking, 0.0, 1.0).toFloat()
        heardLog[logAt] = clamp(hearing, 0.0, 1.0).toFloat()
    }

    /** How bright step [j] of gill [k] is. A step near the tip shows what was said a moment ago. */
    private fun bar(k: Int, j: Int): Double {
        val c = clock
        val u = j / (SOUND_BARS - 1.0)
        var g = 0.0
        if (speak > 0.01) {
            val a = c - u * SOUND_LAG
            g += speak * sound.spoken(u * SOUND_LAG) *
                (0.16 + 0.84 * pow(abs(sin(a * (21 + k * 2.3) + k) * sin(a * (9.3 - k * 0.6) + k * 2)), 0.7)) * (0.8 + 0.5 * sin(u * Math.PI))
        }
        // listening: the sound comes in from the tips
        if (hear > 0.01) g += hear * 0.5 * sound.heard((1 - u) * SOUND_LAG) * (0.5 + 0.5 * abs(sin(c * 7 + u * 9 + k)))
        return g + calm * 0.34 * ipow(max(0.0, sin(c * 1.15 - u * 2.4 + k * 0.35)), 3)
    }

    // ---- where it looks, what it touches, when it smells ------------------------------------------
    /** The body follows the head along the path, so a turn or a leap runs down it to the tail. */
    private fun follow(a: Double, here: DoubleArray, length: Double, dt: Double, snap: Boolean) {
        val k = if (snap) 1.0 else 1 - exp(-dt * 11)
        val loose = settings.looseness.toDouble()
        var b = here
        var d = 0.0
        var turn = 0.0
        var tip = 0.0
        var j = 1
        var i = 1
        while (i <= 16 && j < 8) {
            val c = thing.act(max(0.0, a - i * 0.09))
            val dx = b[0] - c[0]
            val dy = b[1] - c[1]
            val dz = b[2] - c[2]
            val l = far(dx, dy, dz)
            val flat = far(dx, dz)
            if (l > 0.6) break
            if (l > 0.004) {
                if (flat > l * 0.3) turn += turnOf(atan2(-dz, dx) - heading - turn) * 0.8
                tip += (atan2(dy, flat + 0.012) - climb - tip) * 0.8
            }
            d += l
            b = c
            while (j < 8 && d >= j * 0.12 * length) {
                trailYaw[j] += (clamp(turn, -2.1, 2.1) * min(1.15, loose) - trailYaw[j]) * k
                trailPitch[j] += (clamp(tip, -1.5, 1.5) * min(1.15, loose) - trailPitch[j]) * k
                j++
            }
            i++
        }
        while (j < 8) {
            trailYaw[j] += (trailYaw[j - 1] - trailYaw[j]) * k
            trailPitch[j] += (trailPitch[j - 1] - trailPitch[j]) * k
            j++
        }
    }

    /** A point of the water, seen from the animal itself. */
    private fun fromBody(q: DoubleArray): DoubleArray {
        val p = pose
        val dx = q[0] - p.x
        val dy = q[1] - p.y
        val dz = q[2] - p.z
        val ce = cos(p.elev)
        val se = sin(p.elev)
        val y0 = dy * ce + dz * se
        val z0 = -dy * se + dz * ce
        val cy = cos(p.yaw)
        val sy = sin(p.yaw)
        val x1 = dx * cy - z0 * sy
        val cp = cos(p.pitch)
        val sp = sin(p.pitch)
        return v((x1 * cp + y0 * sp) / p.size, (-x1 * sp + y0 * cp) / p.size, (dx * sy + z0 * cy) / p.size)
    }

    // how the object stands in the water: turned, tipped, scaled
    private var turnC = 1.0
    private var turnS = 0.0
    private var tipC = 1.0
    private var tipS = 0.0
    private var scale = 1.0

    private fun seen(q: DoubleArray): DoubleArray {
        val dx = q[0] * turnC + q[2] * turnS
        val dz = -q[0] * turnS + q[2] * turnC
        return v(dx * scale, (q[1] * tipC - dz * tipS) * scale + RAISE, (q[1] * tipS + dz * tipC) * scale)
    }

    private fun hashOf(k: Double) = fr(sin(k * 91.7 + 3.1) * 43758.5)

    /** The object says what the body does with it. Otherwise it has habits. */
    private fun gesture(dt: Double, snap: Boolean) {
        val w = settings
        val p = pose
        val c = clock
        val habit = w.habits.toDouble()
        var at: DoubleArray? = null
        var want: Touch? = null
        var h = 0.0; var f = 0.0; var s = 0.0; var tc = 0.0; var tu = 0.0; var wg = 0.0; var pt = 0.0
        var on = 0.0; var nod = 0.0; var ro = 0.0; var tk = 0.0; var hy = 0.0; var hp = 0.0
        val gazing = w.notice && gazeTime > c - 2.5 && mood != Mood.ASK
        if (beside > 0.4) {
            val d = thing.touch.touch(scene.age, v(scene.ax, scene.ay, scene.az))
            want = d
            at = fromBody(seen(d.at))
            h = d.hands; f = d.feet; s = d.sniff; tc = d.curl; tu = d.lift; wg = d.wag + 0.12; pt = d.pat; on = d.one; nod = d.nod
            tk = clamp(pace - 0.55, 0.0, 1.0) * (1 - f)
        } else if (gazing) {
            at = fromBody(v(gazeX, gazeY, 1.5))
            s = if (gazeTime > c - 0.9) 0.8 else 0.0
            h = s * 0.7
            on = 1.0
        } else {
            val k = floor(c / 2.3)
            val rest = mood == Mood.REST || mood == Mood.THINK
            val room = if (rest) 1.0 else 0.35
            hy = (hashOf(k) - 0.5) * 1.5 * room * habit
            hp = (hashOf(k + 9) - 0.45) * 0.7 * room * habit
            if (rest || mood.helpers) {
                val a = c % 9.4
                val b = c % 14.3
                val e = c % 6.3
                if (a > 5 && a < 6.3) s = habit
                if (b > 8 && b < 10.4) {   // it cleans a gill
                    at = v(0.5, -0.02, 0.12)
                    h = habit; on = 1.0; pt = 1.0
                    hy = -0.25
                    hp = -0.3
                }
                if (e < 0.7) tc = sin(e / 0.7 * TAU) * 0.9 * habit
            }
            if (mood.speaks) {   // it talks with its hands
                nod = (0.1 - 0.4 * scene.amp) * habit
                at = null
                h = 0.75 * scene.amp * habit
                pt = 0.6
                ro = 0.12 * sin(c * 0.9)
                wg = 0.25 * habit
            }
            if (mood.hears) { ro = 0.2 * sin(c * 0.55) * habit; hp += 0.08 }
        }
        val slow = if (snap) 1.0 else 1 - exp(-dt * 12)
        if (at != null && !(on > 0 && h > 0 && mood == Mood.REST && !gazing)) {
            val near = min(1.0, far(at[0] + 0.1, at[1], at[2]) / 0.35)
            hy = atan2(-at[2], at[0] + 0.1)
            if (abs(hy) > 2.3) hy *= 0.55
            hy *= near
            hp = atan2(at[1], far(at[0] + 0.1, at[2])) * near
        }
        val b = at ?: v(0.62, 0.02 + 0.25 * scene.amp, 0.0)
        hy = clamp(hy * w.head, -1.15, 1.15)
        hp = clamp((hp + nod) * w.head, -0.85, 0.8)
        val e = if (beside > 0.4) 0.45 + 0.55 * clamp(1.3 - pace * 0.5, 0.5, 1.0) else 1.0
        if (snap) {
            headYaw = hy * e
            headPitch = hp * e
        } else {
            val k = 95 / (0.6 + 0.4 * w.looseness)
            val d = min(dt, 0.04)
            headYawSpeed += ((hy * e - headYaw) * k - headYawSpeed * 12.5) * d
            headYaw += headYawSpeed * d
            headPitchSpeed += ((hp * e - headPitch) * k - headPitchSpeed * 12.5) * d
            headPitch += headPitchSpeed * d
        }
        hands += (clamp(h * w.hands, 0.0, 1.0) - hands) * slow
        feet += (clamp(f * w.hands, 0.0, 1.0) - feet) * slow
        sniff += (clamp(s * w.smell, 0.0, 1.6) - sniff) * slow
        curl += (tc * w.tail - curl) * slow
        tailUp += (tu * w.tail - tailUp) * slow
        wag += (wg * w.tail - wag) * slow
        pat += (pt - pat) * slow
        tuck += (tk - tuck) * slow
        one += (on - one) * slow
        lean += (ro - lean) * slow
        val quick = if (snap) 1.0 else 1 - exp(-dt * 16)
        for (j in 0 until 3) reachFor[j] += (b[j] - reachFor[j]) * quick
        // a sniff is quick small nods, the head searching from side to side, and the gills fluttering
        p.headYaw = headYaw + sniff * 0.17 * sin(c * 7.3)
        p.headPitch = headPitch + sniff * (0.1 * sin(c * 25) + 0.05)
        p.flare += sniff * 0.5 * (0.5 + 0.5 * sin(c * 25))
        p.tailCurl = curl
        p.tailLift = tailUp
        p.wag = wag
        p.tuck = tuck
        p.paddle = clamp(1 - pace, 0.0, 1.0) * beside * w.hands
        p.roll += lean
        p.voiceAmount = w.voice.toDouble()
        if (beside < 0.5) p.wave *= 0.55 + 0.45 * w.looseness
        val carry = if (beside > 0.02) beside else 0.0
        for (j in 0 until 8) { p.trailYaw[j] = trailYaw[j] * carry; p.trailPitch[j] = trailPitch[j] * carry }
        val apartBy = if (beside > 0.4) 0.1 else 0.16
        for (l in 0 until 4) {
            val hind = l % 2 == 1
            val side = if (l < 2) 1.0 else -1.0
            val tap = pat * (0.5 + 0.5 * sin(c * 10 + if (side > 0) 0.0 else Math.PI))
            val o = l * 4
            p.hand[o] = reachFor[0] - if (hind) 0.25 else 0.0
            p.hand[o + 1] = reachFor[1] + (if (hind) 0.0 else tap * 0.16) - if (hind) 0.05 else 0.0
            p.hand[o + 2] = reachFor[2] + side * apartBy
            p.hand[o + 3] = (if (hind) feet else hands * if (side < 0 && !mood.speaks) 1 - one * 0.9 else 1.0) * (1 - 0.25 * tap)
        }
        if (beside > 0.3 && want != null) seen(want.at).copyInto(touching) else touching.fill(9.0)
    }

    private fun swish(dt: Double) {
        val o = form.tail * 12
        val k = 1 - exp(-dt * 14)
        for (j in 0 until 3) {
            val q = bones[0][o + j].toDouble()
            if (!tailSeen) tailAt[j] = q
            tailSpeed[j] += (clamp((q - tailAt[j]) / max(dt, 0.008), -4.0, 4.0) - tailSpeed[j]) * k
            tailAt[j] = q
        }
        tailSeen = true
    }

    /** One small one for each of [HELPERS], circling behind the body and then in front of it. */
    private fun helpers(t: Double, aspect: Double, fit: Double, fx: Double, tip: Double) {
        val r = apart * (if (aspect > 1) 1.55 else 1.02) * min(1.0, aspect / 1.35 + 0.28)
        val el = 0.42 + tip
        for (j in 0 until HELPERS) {
            val a = -(t * 0.42 + j * TAU / HELPERS + 0.5)
            val hx = cos(a) * r
            val hz = sin(a) * r
            small.apply {
                yaw = atan2(cos(a), sin(a)); elev = 0.5 + tip; roll = 0.2; size = 0.36 * fit + 0.02
                x = hx + fx; y = -hz * sin(el) + 0.1 * sin(t + j); z = hz * cos(el)
                this.t = t * 1.7 + j * 2; clock = this@AvatarEngine.clock; wave = 0.8; curve = -0.25; flare = 0.25; centre = 0.4
            }
            form.pose(small, rig)
            rig.place(small, bones[j + 1])
        }
    }

    // ---- a frame ----------------------------------------------------------------------------------
    /** Move on by [dt] seconds. [aspect] is width over height. [snap] goes straight to the end state. */
    fun step(dt: Double, aspect: Double, snap: Boolean = false) {
        val w = settings
        val m = mood
        val s = scene
        val still = snap || fresh
        fresh = false
        val k = if (still) 1.0 else 1 - exp(-dt * 3)
        clock += dt
        listen()
        tempo = lerp(tempo, m.speed, k)
        water += dt * tempo
        val t = water
        val c = clock
        val broad = aspect > 1

        s.amp = lerp(s.amp, if (m.speaks) sound.spoken(0.0) else 0.0, if (still) 1.0 else 1 - exp(-dt * 18))
        speak = lerp(speak, if (m.speaks) 1.0 else 0.0, k)
        hear = lerp(hear, if (m.hears) 1.0 else 0.0, k)
        calm = lerp(calm, if (m.speaks) 0.0 else 1.0, k)
        for (q in 1 until min(form.curves.size, 7)) for (j in 0 until SOUND_BARS) bars[q * SOUND_BARS + j] = bar(q, j).toFloat()

        val working = m == Mood.WORK
        s.age = if (still) 5.0 else s.age + dt * if (working) w.pace.toDouble() else 1.0
        if (working) {
            playing = when (w.work) {
                WorkStyle.AUTO -> s.age > w.after
                WorkStyle.PLAY -> true
                WorkStyle.BECOME -> false
            }
            s.fill = if (still) 0.6 else clamp(s.fill + dt * 0.07, 0.0, 1.0)
        }
        s.busy = playing
        val obj = thing
        obj.act(s.age).let { s.ax = it[0]; s.ay = it[1]; s.az = it[2] }
        obj.tick?.invoke()
        // becoming the object takes everything. Playing with it keeps about half
        val goal = if (!working) 0.0 else if (playing) 0.56 else 1.0
        val rate = dt * if (goal > share) 0.62 else 0.8
        share = if (still) goal else if (share < goal) min(goal, share + rate) else max(goal, share - rate)
        val brooding = m.helpers && w.helpers
        brood = lerp(brood, if (brooding) 0.3 else 0.0, if (m.helpers) k else k * 0.5)
        apart = lerp(apart, if (m.helpers) 1.0 else 0.0, k * 0.45)
        beside = lerp(beside, if (working && playing) 1.0 else 0.0, if (still) 1.0 else 1 - exp(-dt * 1.8))
        val bz = beside
        val fit = min(1.0, aspect / 1.38)

        // turning: a heavy body, so the heading is a spring and the spine bends into the turn
        val view = m.view
        val ks = if (still) 1.0 else 1 - exp(-dt * 2.1)
        val wander = if (view == View.SWIM) 0.2 * sin(c * 0.21) else 0.0
        if (still) { yaw = view.yaw; yawSpeed = 0.0 } else {
            yawSpeed += ((view.yaw + wander - yaw) * 5.5 - yawSpeed * 4.2) * dt
            yaw += yawSpeed * dt
        }
        elev = lerp(elev, view.elev, ks)
        roll = lerp(roll, view.roll, ks)
        curve = lerp(curve, view.curve, ks)
        lift = lerp(lift, view.lift, ks)
        centre = lerp(centre, view.centre, ks)
        wave = lerp(wave, view.wave, ks)
        size = lerp(size, view.size, ks)
        flare = lerp(flare, m.flare, k)

        val fx = if (broad) 0.0 else 0.2 * max(0.0, centre - 0.2) / 0.2
        val sway = 0.07 * sin(c * 0.33)
        val tip = 0.03 * sin(c * 0.27)
        val whole = size * fit * w.size
        val p = pose
        p.yaw = yaw + sway; p.elev = elev + tip; p.pitch = 0.0; p.roll = roll - yawSpeed * 0.28; p.size = whole
        p.x = fx; p.y = sin(t * 0.8) * 0.05 - 0.16 * speak; p.z = sin(t * 0.5) * 0.08
        p.wave = wave; p.curve = curve - yawSpeed * 0.5; p.lift = lift; p.flare = flare; p.voice = speak
        p.clock = c; p.centre = centre; p.turning = abs(yawSpeed); p.sound = sound

        // the object, and the path the avatar takes around it
        val objYaw = obj.yaw + 0.16 * sin(c * 0.37) + sway
        val objTip = obj.elev + tip
        scale = min(1.03, aspect * 1.14) * (1 - 0.12 * bz)
        turnC = cos(objYaw); turnS = sin(objYaw); tipC = cos(objTip); tipS = sin(objTip)
        var near = whole
        var beX = 9.0; var beY = 9.0; var beZ = 9.0
        if (bz > 0.002) {
            val a = s.age
            val here = obj.act(a)
            val next = obj.act(a + 0.06)
            val last = obj.act(a - 0.12)
            val h1 = atan2(-(next[2] - here[2]), next[0] - here[0])
            val h0 = atan2(-(here[2] - last[2]), here[0] - last[0])
            val along = far(here[0] - last[0], here[1] - last[1], here[2] - last[2]) + 1e-4
            val flat = far(next[0] - here[0], next[2] - here[2])
            val tilt = atan2(next[1] - here[1], flat + 0.012)
            val long = obj.size * 1.58 * scale * w.size
            val go = min(1.0, flat / 0.045)
            val kap = turnOf(h1 - h0) / along * go
            val (sx, sy, sz) = seen(here)
            heading = if (heading.isNaN() || still) h1 else heading + turnOf(h1 - heading) * (1 - exp(-dt * 8 * go))
            bend = if (still) kap else lerp(bend, kap, 1 - exp(-dt * 4))
            climb = if (still) tilt else lerp(climb, tilt, 1 - exp(-dt * 5))
            near = lerp(whole, long, bz)
            p.x = lerp(p.x, sx, bz); p.y = lerp(p.y, sy, bz); p.z = lerp(p.z, sz, bz); p.size = near
            p.yaw += turnOf(heading + objYaw - p.yaw) * bz
            p.elev = lerp(p.elev, objTip, bz)
            p.pitch = clamp(climb, -1.25, 1.25) * bz
            p.curve = lerp(p.curve, 0.0, bz * min(1f, w.looseness))
            follow(a, here, obj.size * 1.58 * BODY, dt, still)
            pace = lerp(pace, min(1.6, along / 0.12), 1 - exp(-dt * 6))
            p.roll += clamp(bend * 0.1, -0.55, 0.55) * bz * w.looseness
            p.lift = lerp(p.lift, 0.0, bz)
            p.centre = lerp(p.centre, 0.16, bz)
            p.wave = lerp(p.wave, 0.4 + 0.45 * min(1.4, pace) * w.tail, bz)
            extra += dt * bz * (0.5 + 2.4 * pace)   // it swims harder when it has somewhere to be
            if (bz > 0.5) { beX = p.x; beY = p.y; beZ = p.z }
        }
        p.t = t + extra
        gesture(dt, still)
        form.pose(p, rig)
        rig.place(p, bones[0])
        swish(dt)
        if (brood > 0.004) helpers(t, aspect, fit, fx, tip)
        particles(dt, aspect, snap || still, fit, near, beX, beY, beZ, sway)
        sort()
    }

    private fun particles(dt: Double, aspect: Double, snap: Boolean, fit: Double, near: Double, beX: Double, beY: Double, beZ: Double, sway: Double) {
        val w = settings
        val s = scene
        val t = water
        val c = clock
        val o = pt
        val obj = thing
        val a = body
        val bz = beside
        val cores = form.core
        val baby = brood > 0.004
        val babySize = 0.36 * fit + 0.02
        val detail = clamp(w.detail.toDouble(), 0.1, 1.0)
        val grow = clamp(sqrt(9000 / (n * detail)), 0.8, 2.2)   // fewer particles are drawn larger
        val bright = lerp(1.0, grow, 0.6) * w.glow
        val bake = if (share > 0) baked.getOrPut(obj.id) { Kit(o).also { obj.build.build(it) }.bake(n, ids) } else null
        val (b0, b1, b2) = w.body.rgb
        val (d0, d1, d2) = w.body.deep
        val (g0, g1, g2) = w.accent.rgb
        val sk0 = bones[0]
        val headX = sk0[12 * 6].toDouble()
        val headY = sk0[12 * 6 + 1].toDouble()
        val midX = sk0[12 * (rig.curves[0] shr 1)].toDouble()
        val midY = sk0[12 * (rig.curves[0] shr 1) + 1].toDouble()
        val sc = cos(sway)
        val ss = sin(sway)
        val room = max(1.6, aspect * 1.9)
        val touch = if (bz > 0.3) max(hands, sniff * 0.8) else 0.0
        val sweep = bz > 0.3
        val beWithObject = beX < 8
        // how quickly things follow: the same for every particle, so worked out once
        val fast = 1 - exp(-dt * 34)
        val easy = 1 - exp(-dt * 9)
        val gillEasy = 1 - exp(-dt * (9 + 22 * speak))
        val objFast = 1 - exp(-dt * 20)
        val litGill = 1 - exp(-dt * 26)
        val litRest = 1 - exp(-dt * 14)
        val tint = 1 - exp(-dt * 7)
        val catchUp = max(0.0, s.age - 1.4) * 9
        val limit = sq(0.21 + dt * 3)
        val shrink = lerp(1.0, clamp(near / 1.3, 0.3, 1.0), 0.9)
        var cn = 0
        for (i in 0 until n) {
            if (thin[i] > detail) continue
            val kind = a.kind[i].toInt()
            val soft = a.soft[i].toDouble()
            val curveOf = a.curve[i].toInt()
            var px: Double
            var py: Double
            var pz: Double
            var li: Double
            var co: Double
            var de = 0.0
            var oc = 0.0
            var big = a.size[i].toDouble()
            var firm = true
            var jump = false
            var plump = false
            if (bake != null && kind != Kind.MOTE &&
                if (playing) kind != Kind.EYE && curveOf < cores && pick[i] < share else a.rank[i] < share) {
                // a particle of the object: move its part, turn it to the viewer, light it
                firm = false
                bake.load(i, o)
                de = o.deep
                obj.move.move(s.age)
                val dx = o.x * turnC + o.z * turnS
                val dz = -o.x * turnS + o.z * turnC
                px = dx * scale
                py = (o.y * tipC - dz * tipS) * scale + RAISE
                pz = (o.y * tipS + dz * tipC) * scale
                li = o.lit
                co = o.col
                oc = o.occ
                big = o.size
                if (o.nx != 0.0 || o.ny != 0.0 || o.nz != 0.0) {
                    val nx = o.nx * turnC + o.nz * turnS
                    val n0 = -o.nx * turnS + o.nz * turnC
                    val ny = o.ny * tipC - n0 * tipS
                    val nz = o.ny * tipS + n0 * tipC
                    val df = max(0.0, 0.35 + 0.65 * (nx * SUN_X + ny * SUN_Y + nz * SUN_Z))
                    li *= (0.3 + 1.0 * df * df) * if (nz > 0) 1.0 else 0.5
                    if (pick[i] * 97.0 % 1 > 0.84) {   // some of it plump, so that walls are walls
                        plump = true
                        big = 3.3; li *= 0.32; oc *= 1.3; de = min(1.0, de + 0.15)
                    } else li *= 1.25
                } else li *= 1.12
                val beat = ipow(max(0.0, sin(c * 2.1 - (o.x + o.y) * 1.6)), 12)   // it is still alive in there
                li *= 1 + 0.35 * beat
                co += beat * 0.16
                if (beWithObject) {
                    // it parts and glows where the avatar passes
                    var ex = px - beX
                    var ey = py - beY
                    var ez = pz - beZ
                    var dd = ex * ex + ey * ey + ez * ez
                    if (dd < 0.245) {
                        val q = exp(-dd * 16)
                        li *= 1 + 1.3 * q
                        if (co < 0.6) co += 0.5 * q
                        val push = 0.07 * q / (sqrt(dd) + 0.08)
                        px += ex * push; py += ey * push; pz += ez * push
                    }
                    if (touch > 0.05) {   // hands and nose light what they touch
                        ex = px - touching[0]; ey = py - touching[1]; ez = pz - touching[2]
                        dd = ex * ex + ey * ey + ez * ez
                        if (dd < 0.05) {
                            val q = exp(-dd * 90) * touch
                            li *= 1 + 2.2 * q
                            co += 0.9 * q
                            pz += 0.03 * q * sin(c * 20 + a.phase[i] * 9)
                        }
                    }
                    if (sweep) {   // and the tail sweeps particles along with it
                        ex = px - tailAt[0]; ey = py - tailAt[1]; ez = pz - tailAt[2]
                        dd = ex * ex + ey * ey + ez * ez
                        if (dd < 0.09) {
                            val q = exp(-dd * 34) * 0.05 * w.tail
                            px += tailSpeed[0] * q; py += tailSpeed[1] * q; pz += tailSpeed[2] * q
                            li *= 1 + 5 * q
                        }
                    }
                }
            } else if (kind == Kind.MOTE) {   // the water itself, pushed aside by the body
                val u0 = a.u[i] * TAU
                val dx = a.a[i] * room + 0.16 * sin(t * 0.23 + u0)
                val dz = a.f[i] * 1.9 + 0.16 * cos(t * 0.19 + u0)
                px = dx * sc + dz * ss
                pz = -dx * ss + dz * sc
                py = ((a.b[i] * 1.7 + t * 0.035 * (1 + a.u[i]) + 1.7) % 3.4 + 3.4) % 3.4 - 1.7
                for (j in 0 until 2) {
                    val ex = px - if (j == 1) midX else headX
                    val ey = py - if (j == 1) midY else headY
                    val q = ex * ex + ey * ey
                    val push = 0.3 * exp(-q * 3) / (sqrt(q) + 0.15)
                    px += ex * push
                    py += ey * push
                }
                li = a.lit[i].toDouble()
                co = a.col[i].toDouble()
                jump = abs(py - y[i]) > 2
            } else {   // the body
                val lent = baby && pick[i] < brood
                val sk = if (lent) bones[1 + min(HELPERS - 1, (pick[i] / brood * HELPERS).toInt())] else sk0
                val sz = if (lent) babySize else near
                val u = a.u[i].toDouble()
                val g = u * (rig.curves[curveOf] - 1)
                val i0 = min(rig.curves[curveOf] - 2, g.toInt())
                val f = g - i0
                val at = (rig.start[curveOf] + i0) * 12
                var oa = a.a[i].toDouble()
                var ob = a.b[i].toDouble()
                var of = a.f[i].toDouble()
                val fringe = soft > 0.44 && !a.glow[i]
                val gill = kind == Kind.GILL
                val loud = if (gill && !lent) bars[curveOf * SOUND_BARS + if (fringe) a.bar[i].toInt() else Math.round(u * 24).toInt()].toDouble() else 0.0
                if (gill && loud != 0.0 && fringe) {
                    val q = 1 + speak * (-0.8 + 3.1 * loud) + hear * (-0.3 + 1.1 * loud)
                    oa *= q * (1 - 0.45 * speak)
                    ob *= q * (1 + 0.3 * speak)
                    of *= q * (1 - 0.55 * speak)
                }
                if (gill && soft > 0.44) {
                    val q = (soft - 0.45) * (1 - 0.7 * speak)
                    val ph = u * 9 + curveOf * 2.1
                    ob += q * 0.05 * sin(t * 2.3 - ph + soft * 3)
                    oa += q * 0.045 * sin(t * 1.7 - ph * 1.3)
                    of -= q * flare * 0.02
                } else if (kind == Kind.FIN) oa += (soft - 0.25) * 0.09 * sin(t * 3.1 - u * 17)
                val s0 = mid(sk, at + 3, f); val s1 = mid(sk, at + 4, f); val s2 = mid(sk, at + 5, f)
                val u0 = mid(sk, at + 6, f); val u1 = mid(sk, at + 7, f); val u2 = mid(sk, at + 8, f)
                val t0 = mid(sk, at + 9, f); val t1 = mid(sk, at + 10, f); val t2 = mid(sk, at + 11, f)
                val cx = mid(sk, at, f); val cy = mid(sk, at + 1, f); val cz = mid(sk, at + 2, f)
                px = cx + (s0 * oa + u0 * ob + t0 * of) * sz
                py = cy + (s1 * oa + u1 * ob + t1 * of) * sz
                pz = cz + (s2 * oa + u2 * ob + t2 * of) * sz
                if (loud != 0.0 && fringe && speak > 0.01) {
                    // while it talks the bars turn to face you, mirrored either side of the stalk
                    val q = speak * 0.9
                    val d = far(t0, t1) + 0.15
                    val l = far(a.a[i].toDouble(), a.b[i].toDouble(), a.f[i].toDouble()) * (0.16 + 2.2 * loud * w.voice) * sz
                    val side = if (a.b[i] > 0) 1.0 else -1.0
                    val swing = 0.18 + 0.42 * sin(c * 8 - u * 7 + curveOf * 1.9)
                    px = lerp(px, cx - t1 / d * l * side + t0 * l * swing, q)
                    py = lerp(py, cy + t0 / d * l * side + t1 * l * swing, q)
                    pz = lerp(pz, cz, q)
                }
                val na = a.na[i]; val nb = a.nb[i]; val nf = a.nf[i]
                val nx = s0 * na + u0 * nb + t0 * nf
                val ny = s1 * na + u1 * nb + t1 * nf
                val nz = s2 * na + u2 * nb + t2 * nf
                li = a.lit[i].toDouble(); co = a.col[i].toDouble(); de = a.deep[i].toDouble(); oc = a.occ[i].toDouble()
                val sun = nx * SUN_X + ny * SUN_Y + nz * SUN_Z
                when (kind) {
                    Kind.SKIN, Kind.LINE -> {
                        // light from above, and ripples of it. Skin that turns away thins out instead of drawing an outline
                        val df = max(0.0, 0.4 + 0.6 * sun)
                        val ca = sin(px * 5.2 + t * 0.9 + pz * 3) + sin(py * 6.1 - t * 0.7 + px * 2.4)
                        li *= (0.16 + 1.25 * df * df + if (ca > 1.1) (ca - 1.1) * 0.55 * df else 0.0) * if (nz > 0) 0.3 + 0.7 * nz else 0.12
                        if (nz <= 0) oc *= 0.5
                        de = clamp(de + (1 - df) * 0.4 - 0.1, 0.0, 1.0)
                        if (kind == Kind.LINE && nz < 0.05) li *= 0.25
                        if (curveOf == 0 && u > 0.08 && u < 0.32 && !lent) {   // the gills light the neck
                            val q = (u - 0.19) / 0.06
                            val k = exp(-q * q) * bars[2 * SOUND_BARS + 2]
                            co += k * 0.5
                            li *= 1 + k * 0.8
                        }
                    }
                    Kind.FLESH -> {
                        val df = 0.3 + 0.7 * sun
                        li *= 0.25 + 1.15 * max(0.0, df) * if (nz > 0) 1.0 else 0.4
                        de = clamp(de + 0.35 * (1 - df), 0.0, 1.0)
                    }
                    Kind.FIN -> li *= 0.5 + 0.5 * abs(nz)
                    Kind.GILL -> {
                        li *= 0.62 + 0.5 * max(0.0, sun)
                        li *= if (a.glow[i]) 0.5 + (3 - 0.5 * speak) * loud else if (soft > 0.44) 0.8 + (2.1 - 0.35 * speak) * loud else 0.7 + 1.3 * loud
                        co += loud * 0.4 * (1 - 0.5 * soft)
                        if (soft > 0.44) big *= 1 + 0.45 * speak * loud
                    }
                    Kind.EYE -> if (nz < -0.12) { li = 0.0; oc = 0.0 }
                }
                if (lent) {
                    big *= if (kind == Kind.FLESH) 0.372 else 0.62
                    li *= 1.25
                } else if (bz > 0.01) {
                    big *= if (kind == Kind.FLESH || a.glow[i]) shrink else lerp(1.0, 0.74, bz)
                    li *= 1 + 0.25 * bz
                }
            }
            // colour: deep to body to accent to white, cooler and dimmer with distance
            val gm = clamp(co, 0.0, 1.0)
            val wh = clamp(co - 1, 0.0, 1.0)
            val r = lerp(lerp(lerp(b0, d0, de), g0, gm), 1.0, wh)
            val gr = lerp(lerp(lerp(b1, d1, de), g1, gm), 1.0, wh)
            val bl = lerp(lerp(lerp(b2, d2, de), g2, gm), 1.0, wh)
            li *= clamp(1 + pz * if (pz < 0) 0.5 else 0.28, 0.2, 1.4)
            // a grain or raindrop that starts again is moved there, not flown back where you can see it
            var held = false
            if (!firm) {
                val x0 = goalX[i].toDouble()
                val y0 = goalY[i].toDouble()
                val z0 = goalZ[i].toDouble()
                if (hasGoal[i] && sq(x[i] - x0) + sq(y[i] - y0) + sq(z[i] - z0) < 0.05) {
                    held = true
                    if (sq(px - x0) + sq(py - y0) + sq(pz - z0) > limit) jump = true
                }
                goalX[i] = px.toFloat(); goalY[i] = py.toFloat(); goalZ[i] = pz.toFloat()
                hasGoal[i] = true
            } else hasGoal[i] = false
            if (snap || jump) {
                x[i] = px.toFloat(); y[i] = py.toFloat(); z[i] = pz.toFloat()
                if (snap) {
                    lit[i] = li.toFloat(); absorb[i] = oc.toFloat()
                    red[i] = r.toFloat(); green[i] = gr.toFloat(); blue[i] = bl.toFloat()
                } else lit[i] = 0f
            } else {   // firm tissue follows at once, the fringe trails through the water
                val ex = px - x[i]
                val ey = py - y[i]
                val ez = pz - z[i]
                val away = !held && ex * ex + ey * ey + ez * ez > 0.05
                val slow = if (away) 1 - exp(-dt * (2.4 + 5.5 * a.phase[i] + if (firm) 0.0 else catchUp)) else 0.0
                val go = if (away) slow else if (firm) lerp(fast, if (kind == Kind.GILL) gillEasy else easy, soft) else objFast
                val swirl = if (away) 0.45 * go else 0.0
                x[i] += (ex * go - ey * swirl).toFloat()
                y[i] += (ey * go + ex * swirl).toFloat()
                z[i] += (ez * go).toFloat()
                lit[i] += ((li - lit[i]) * if (away) slow else if (kind == Kind.GILL) litGill else litRest).toFloat()
                absorb[i] += (((if (away) 0.0 else oc) - absorb[i]) * tint).toFloat()
                red[i] += ((r - red[i]) * tint).toFloat()
                green[i] += ((gr - green[i]) * tint).toFloat()
                blue[i] += ((bl - blue[i]) * tint).toFloat()
            }
            val blob = plump || firm && (kind == Kind.FLESH || a.glow[i])
            val l = (lit[i] * bright).toFloat()
            val j = cn * STRIDE
            raw[j] = x[i]; raw[j + 1] = y[i]; raw[j + 2] = z[i]
            raw[j + 3] = (big * (if (blob) -1f else grain[i]) * if (kind == Kind.EYE) 0.78 else if (plump) min(grow, 1.0) else grow).toFloat()
            raw[j + 4] = red[i] * l; raw[j + 5] = green[i] * l; raw[j + 6] = blue[i] * l; raw[j + 7] = absorb[i]
            key[cn++] = clamp((z[i] + 3.0) / 6 * DEPTHS, 0.0, DEPTHS - 1.0).toInt().toShort()
        }
        drawn = cn
    }

    private fun mid(sk: FloatArray, o: Int, f: Double) = sk[o] + (sk[o + 12] - sk[o]) * f

    /** Far to near, by counting: one pass to count, one to place. */
    private fun sort() {
        count.fill(0)
        for (i in 0 until drawn) count[key[i] + 1]++
        for (i in 0 until DEPTHS) count[i + 1] += count[i]
        for (i in 0 until drawn) System.arraycopy(raw, i * STRIDE, out, count[key[i].toInt()]++ * STRIDE, STRIDE)
    }

    companion object {
        const val PARTICLES = 11_000
        const val STRIDE = 8
        private const val HELPERS = 3
        private const val DEPTHS = 768
        private const val LOG = 64

        /** Objects kept ready once used. Each is about half a megabyte. */
        private const val KEPT = 6

        /** The body's length in its own units, and how far above the middle objects stand. */
        private const val BODY = 3.0
        private const val RAISE = 0.04
        private const val SUN_X = -0.32
        private const val SUN_Y = 0.66
        private const val SUN_Z = 0.68
    }
}

/** How long a sound takes from the root of a gill to its tip, in seconds. */
internal const val SOUND_LAG = 0.42
