package com.hermesvox.avatar

import android.content.res.Resources
import android.opengl.GLES30
import com.hermesvox.BeingShaders
import com.hermesvox.R
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/** What one frame asks of the avatar. Written on the main thread, copied under the frame's lock. */
class AvatarFrame {
    /** The avatar to draw, or null for the shapes. */
    @JvmField var form: AvatarForm? = null

    /** Draw nothing at all: words and buttons only. */
    @JvmField var blank = false
    @JvmField var settings = AvatarSettings()
    @JvmField var scene = AvatarDirector.Scene(Mood.REST)
    @JvmField var dt = 0.016f
    @JvmField var speaking = 0f

    /** Reduced motion: hold a still picture, and change it only when there is something to say. */
    @JvmField var still = false

    /** These count up. A new value is a new flinch, or a new touch. */
    @JvmField var flinches = 0
    @JvmField var touches = 0
    @JvmField var touchX = 0f
    @JvmField var touchY = 0f

    fun copyFrom(o: AvatarFrame) {
        form = o.form; blank = o.blank; settings = o.settings; scene = o.scene; dt = o.dt; speaking = o.speaking
        still = o.still; flinches = o.flinches; touches = o.touches; touchX = o.touchX; touchY = o.touchY
    }
}

/**
 * AvatarStage — the avatar between two frames. It belongs to the view, not to the render thread, so
 * an animal is still itself after the screen was off. [draw] is the render thread's.
 */
class AvatarStage(val res: Resources) {
    private var engine: AvatarEngine? = null
    private var flinches = 0
    private var touches = 0
    private var held: Any? = null
    private var fresh = 0
    private var worn: Any? = null

    /**
     * True while the frames just drawn say nothing about how fast this phone is: growing an animal,
     * or laying out an object for the first time, takes one long frame and is then done.
     */
    @Synchronized fun settling(): Boolean = fresh > 0

    /** Take one frame into account. Returns null when a still picture needs no redrawing. */
    @Synchronized fun step(f: AvatarFrame, w: Int, h: Int, quality: Int): AvatarEngine? {
        val form = f.form ?: return null
        val e = engine ?: AvatarEngine(form = form).also { engine = it; flinches = f.flinches; touches = f.touches }
        val wearing = form to f.scene.thing
        if (wearing != worn) { worn = wearing; fresh = SETTLE_FRAMES } else if (fresh > 0) fresh--
        e.wear(form)
        // a small window cannot show them all, and a slow phone cannot move them all
        val small = if (minOf(w, h) < SMALL_PX) 0.45f else 1f
        val set = f.settings.copy(detail = f.settings.detail * small * QUALITY[quality.coerceIn(0, 2)])
        e.settings = if (f.still) set.copy(work = WorkStyle.BECOME) else set
        e.speaking = f.speaking.toDouble()
        e.set(f.scene.mood, f.scene.thing)
        if (f.still) {
            val now = listOf(form.id, f.scene, e.settings, w, h)
            if (now == held) return null
            held = now
            flinches = f.flinches; touches = f.touches
            e.step(1 / 60.0, w / h.toDouble(), snap = true)
            return e
        }
        held = null
        if (f.flinches != flinches) { flinches = f.flinches; e.flinch() }
        if (f.touches != touches) {
            touches = f.touches
            e.notice((f.touchX * 2 - 1) * HALF * w / h, (1 - f.touchY * 2) * HALF)
        }
        e.step(f.dt.toDouble(), w / h.toDouble())
        return e
    }

    /** The next frame must be drawn, even if nothing changed: the surface is new. */
    @Synchronized fun renew() { held = null; fresh = SETTLE_FRAMES }

    companion object {
        /** Half the height of the water that is in view, in the avatar's units. */
        const val HALF = 1.5
        private const val SETTLE_FRAMES = 20
        private const val SMALL_PX = 420
        private val QUALITY = floatArrayOf(1f, 0.6f, 0.35f)
    }
}

/**
 * AvatarPass — puts an [AvatarEngine]'s particles on the screen. They come sorted far to near, and
 * each one covers some of what is behind it. On the light theme they are drawn into [scene] first
 * and then laid on the page as ink.
 */
class AvatarPass {
    private var point = 0
    private var ink = 0
    private var vao = 0
    private var vbo = 0
    private var quad = 0
    private var uScale = 0
    private var uSize = 0
    private var uPaper = 0
    private var uDeep = 0
    private var uInkScene = 0
    private val buf: FloatBuffer = ByteBuffer.allocateDirect(AvatarEngine.PARTICLES * AvatarEngine.STRIDE * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer()

    fun init(res: Resources, program: (String, String) -> Int) {
        fun source(id: Int) = res.openRawResource(id).bufferedReader().use { it.readText() }
        point = program(source(R.raw.avatar_point_vertex), source(R.raw.avatar_point_fragment))
        ink = program(BeingShaders.VERTEX_QUAD, source(R.raw.avatar_ink_fragment))
        uScale = GLES30.glGetUniformLocation(point, "uScale")
        uSize = GLES30.glGetUniformLocation(point, "uSize")
        uPaper = GLES30.glGetUniformLocation(ink, "uPaper")
        uDeep = GLES30.glGetUniformLocation(ink, "uDeep")
        uInkScene = GLES30.glGetUniformLocation(ink, "uScene")
        val id = IntArray(2)
        GLES30.glGenVertexArrays(2, id, 0)
        vao = id[0]
        quad = id[1]
        GLES30.glGenBuffers(1, id, 0)
        vbo = id[0]
        GLES30.glBindVertexArray(vao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        val stride = AvatarEngine.STRIDE * 4
        GLES30.glEnableVertexAttribArray(0); GLES30.glVertexAttribPointer(0, 4, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(1); GLES30.glVertexAttribPointer(1, 4, GLES30.GL_FLOAT, false, stride, 16)
        GLES30.glBindVertexArray(0)
    }

    /** Draw into the framebuffer that is bound now, [w] by [h]. */
    fun points(e: AvatarEngine, w: Int, h: Int) {
        buf.clear()
        buf.put(e.out, 0, e.drawn * AvatarEngine.STRIDE)
        buf.flip()
        GLES30.glViewport(0, 0, w, h)
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glUseProgram(point)
        GLES30.glUniform2f(uScale, (h / (w * AvatarStage.HALF)).toFloat(), (1 / AvatarStage.HALF).toFloat())
        val narrow = if (w < h) 0.6f + 0.5f * w / h else 1f
        GLES30.glUniform1f(uSize, maxOf(MIN_POINT, h / 640f * 11.5f) * narrow)
        GLES30.glBindVertexArray(vao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, e.drawn * AvatarEngine.STRIDE * 4, buf, GLES30.GL_STREAM_DRAW)
        GLES30.glDrawArrays(GLES30.GL_POINTS, 0, e.drawn)
        GLES30.glBindVertexArray(0)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    /** Lay [scene] on paper of this colour, in the framebuffer that is bound now. Shade is inked in [deep]. */
    fun onPaper(scene: Int, deep: DoubleArray, r: Float, g: Float, b: Float, w: Int, h: Int) {
        GLES30.glViewport(0, 0, w, h)
        GLES30.glUseProgram(ink)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, scene)
        GLES30.glUniform1i(uInkScene, 0)
        GLES30.glUniform3f(uPaper, r, g, b)
        GLES30.glUniform3f(uDeep, deep[0].toFloat(), deep[1].toFloat(), deep[2].toFloat())
        GLES30.glBindVertexArray(quad)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glBindVertexArray(0)
    }

    private companion object {
        const val MIN_POINT = 5f
    }
}
