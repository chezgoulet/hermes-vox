package com.hermesvox.avatar

import android.content.SharedPreferences
import com.hermesvox.ProfileScope.Kind
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * AvatarControls — every avatar setting as one table: its preference, its range and its default.
 *
 * Settings draws from it, [read] loads from it, a profile carries every key in it, and the reset
 * clears it. A slider for a body part is only there if the chosen avatar says it has that part
 * ([AvatarForm.abilities]), so a new avatar brings its own settings along.
 */
object AvatarControls {
    const val KEY_AVATAR = "avatar"

    /** What this install shows until somebody chooses. It belongs to the phone, not to a profile. */
    const val KEY_START = "avatar_start"
    const val KEY_WORK = "avatar_work"
    const val KEY_AFTER = "avatar_after"
    const val KEY_LOOSENESS = "avatar_looseness"
    const val KEY_PACE = "avatar_pace"
    const val KEY_HABITS = "avatar_habits"
    const val KEY_NOTICE = "avatar_notice"
    const val KEY_HELPERS = "avatar_helpers"
    const val KEY_BODY = "avatar_body"
    const val KEY_ACCENT = "avatar_accent"
    const val KEY_GLOW = "avatar_glow"
    const val KEY_SIZE = "avatar_size"
    const val KEY_DETAIL = "avatar_detail"

    /** One slider. [ability] is the body part it scales, or null when every avatar has it. */
    class Slider(val key: String, val min: Float, val max: Float, val step: Float, val default: Float, val ability: Ability? = null) {
        val steps: Int get() = ((max - min) / step).roundToInt()
        fun at(progress: Int): Float = min + progress * step
        fun progressOf(v: Float): Int = ((safe(v) - min) / step).roundToInt()
        fun safe(v: Float): Float = if (v.isNaN()) default else v.coerceIn(min, max)
    }

    val AFTER = Slider(KEY_AFTER, 5f, 90f, 5f, 20f)
    val LOOSENESS = Slider(KEY_LOOSENESS, 0f, 1.5f, 0.05f, 1f)
    val VOICE = Slider(Ability.VOICE.key, 0f, 2f, 0.05f, 1f, Ability.VOICE)
    val HANDS = Slider(Ability.HANDS.key, 0f, 1f, 0.05f, 1f, Ability.HANDS)
    val HEAD = Slider(Ability.HEAD.key, 0f, 2f, 0.05f, 1f, Ability.HEAD)
    val SMELL = Slider(Ability.SMELL.key, 0f, 2f, 0.05f, 1f, Ability.SMELL)
    val TAIL = Slider(Ability.TAIL.key, 0f, 2f, 0.05f, 1f, Ability.TAIL)
    val PACE = Slider(KEY_PACE, 0.4f, 1.6f, 0.05f, 1f)
    val HABITS = Slider(KEY_HABITS, 0f, 1.5f, 0.05f, 1f)
    val GLOW = Slider(KEY_GLOW, 0.4f, 1.6f, 0.05f, 1f)
    val SIZE = Slider(KEY_SIZE, 0.7f, 1.25f, 0.05f, 1f)
    val DETAIL = Slider(KEY_DETAIL, 0.3f, 1f, 0.05f, 1f)

    /** The sliders behind "Movement", in the order they are shown. */
    val MOVEMENT = listOf(LOOSENESS, VOICE, HANDS, HEAD, SMELL, TAIL, PACE, HABITS)
    val LOOK = listOf(GLOW, SIZE, DETAIL)
    val SLIDERS = listOf(AFTER) + MOVEMENT + LOOK

    /** The movement sliders this avatar has a use for. */
    fun movementFor(f: AvatarForm): List<Slider> = MOVEMENT.filter { it.ability == null || it.ability in f.abilities }

    /** Every key, and how a profile stores it. */
    val KEYS: List<Pair<String, Kind>> = listOf(KEY_AVATAR, KEY_WORK, KEY_BODY, KEY_ACCENT).map { it to Kind.TEXT } +
        listOf(KEY_NOTICE, KEY_HELPERS).map { it to Kind.FLAG } + SLIDERS.map { it.key to Kind.NUMBER }

    /** One tap for the whole Movement block. */
    enum class Preset(private vararg val of: Pair<Slider, Float>) {
        STILL(LOOSENESS to 0.3f, VOICE to 0.6f, HANDS to 0.5f, HEAD to 0.35f, SMELL to 0f, TAIL to 0.3f, PACE to 0.7f, HABITS to 0f),
        CALM(LOOSENESS to 0.75f, VOICE to 0.8f, HANDS to 0.9f, HEAD to 0.7f, SMELL to 0.5f, TAIL to 0.6f, PACE to 0.8f, HABITS to 0.6f),
        NATURAL(*MOVEMENT.map { it to it.default }.toTypedArray()),
        WILD(LOOSENESS to 1.4f, VOICE to 1.4f, HANDS to 1f, HEAD to 1.4f, SMELL to 1.5f, TAIL to 1.7f, PACE to 1.25f, HABITS to 1.4f);

        val values: Map<Slider, Float> get() = of.toMap()

        companion object {
            /** The preset these preferences amount to, or null when they are the person's own mix. */
            fun of(p: SharedPreferences): Preset? = values().firstOrNull { q ->
                q.values.all { (s, v) -> abs(s.safe(p.getFloat(s.key, s.default)) - v) < 0.01f }
            }
        }
    }

    /** The chosen avatar's id, or [AvatarForms.SHAPES] or [AvatarForms.NOTHING]. */
    fun avatar(p: SharedPreferences): String = AvatarForms.known(p.getString(KEY_AVATAR, null) ?: p.getString(KEY_START, null))

    /**
     * Decide once what this install starts with. A new install gets an avatar; an app that is being
     * updated keeps its shapes. They are told apart by the preferences being empty, so this has to
     * run before anything else in the process writes one.
     */
    fun settle(p: SharedPreferences) {
        if (p.contains(KEY_START)) return
        p.edit().putString(KEY_START, if (p.all.isEmpty()) AvatarForms.STARTER else AvatarForms.SHAPES).apply()
    }

    fun read(p: SharedPreferences): AvatarSettings {
        fun of(s: Slider) = s.safe(p.getFloat(s.key, s.default))
        return AvatarSettings(
            work = WorkStyle.of(p.getString(KEY_WORK, null)),
            after = of(AFTER), looseness = of(LOOSENESS), hands = of(HANDS), head = of(HEAD), smell = of(SMELL),
            tail = of(TAIL), voice = of(VOICE), pace = of(PACE), habits = of(HABITS),
            notice = p.getBoolean(KEY_NOTICE, true), helpers = p.getBoolean(KEY_HELPERS, true),
            body = BodyColour.of(p.getString(KEY_BODY, null)), accent = AccentColour.of(p.getString(KEY_ACCENT, null)),
            glow = of(GLOW), size = of(SIZE), detail = of(DETAIL),
        )
    }

    /** Back to how the app ships. */
    fun reset(e: SharedPreferences.Editor): SharedPreferences.Editor { for ((k, _) in KEYS) e.remove(k); return e }
}
