package com.hermesvox

import java.util.Locale
import kotlin.math.roundToInt

/**
 * #388: the pure speech-rate policy — one persisted axis, its grid, and how it composes.
 *
 * `speech_rate` is the user's speed control: 0.7–2.0 in 0.1 steps, default 1.0. It is
 * per-profile ([ProfileScope]) and stored as a number in the live `hv` prefs. Delivery
 * presets do not get a second speed multiplier: they move this axis (Natural 1.0,
 * Bright 1.1, Deep 0.9). A profile written before this axis existed falls back to the
 * rate its existing `voice` register implies — within 0.02 of the pre-0.11 output
 * (Bright 1.12 → 1.1, Deep 0.88 → 0.9).
 *
 * At WARM mood the displayed value, the stored axis and the effective user speed are the
 * same number: Base = 1.0 and mood = 1.0 leave `speech_rate` untouched.
 *
 * ## Composition and the #651 seam
 *
 *  * Supertonic: `user × mood × base`.
 *  * Piper: `user × base` (base is the default 1.0 until a Piper profile lands); mood and
 *    the Delivery register have no term.
 *  * System TTS: `user × base`, with the pitch from the `voice` register; mood has no
 *    term and cannot move system output.
 *
 * The shipped engines call [supertonicSpeed], [piperSpeed] and [systemSpeechFor] with the
 * raw persisted pref and the `voice` register, so [resolve] is the one legacy-fallback
 * rule and the axis is never multiplied by the register a second time. The Settings
 * Delivery picker moves this same axis (Natural 1.0, Bright 1.1, Deep 0.9).
 *
 * `base` is the provider's base factor. Provider-specific defaults and min/max limits
 * belong to #651's future provider-profile seam; this object owns only the global user
 * axis and the arithmetic, so that seam can pass its own base without redefining the
 * policy.
 */
object SpeechRate {

    /** The pref key, and the key in a profile's `own` map. */
    const val PREF = "speech_rate"
    /** Alias used by callers that name pref constants `KEY`. */
    const val KEY = PREF

    const val MIN = 0.7f
    const val MAX = 2.0f
    const val STEP = 0.1f
    const val DEFAULT = 1.0f

    /** Delivery presets, already on the 0.1 grid. */
    const val NATURAL = 1.0f
    const val BRIGHT = 1.1f
    const val DEEP = 0.9f

    /**
     * Sanitize a speed value: non-finite input is the default, every finite value is clamped
     * to [MIN]..[MAX] and snapped to the 0.1 grid.
     */
    fun sanitize(value: Float): Float {
        if (!value.isFinite()) return DEFAULT
        return snap(value)
    }

    /** Sanitize a persisted/raw value; blank or unreadable input is the default. */
    fun sanitize(raw: String?): Float = parse(raw)

    /** Snap a finite value to the 0.1 grid, clamped to the axis bounds. */
    fun snap(value: Float): Float {
        if (!value.isFinite()) return DEFAULT
        // The tiny bias makes a decimal half sit on the half-up side after binary float
        // conversion (1.15f is 1.1499999…), so 1.15 snaps to 1.2 as the grid reads.
        val tenths = (value.toDouble() * 10.0 + 1e-6).roundToInt().coerceIn(7, 20)
        return (tenths / 10.0).toFloat()
    }

    /** Parse a persisted value with sanitization; blank or non-numeric input is the default. */
    fun parse(raw: String?): Float {
        val value = raw?.trim()?.toFloatOrNull() ?: return DEFAULT
        return sanitize(value)
    }

    /** The canonical displayed/stored string for a rate (`1.0`, `1.1`, …). */
    fun format(rate: Float): String = String.format(Locale.ROOT, "%.1f", sanitize(rate))

    /** Alias for [format], from the storage point of view. */
    fun store(rate: Float): String = format(rate)

    /**
     * The axis value a Delivery register moves to: Bright 1.1, Deep 0.9, Natural/unknown
     * 1.0. Also the legacy fallback for an install whose `speech_rate` predates this axis.
     */
    fun presetFor(voice: String?): Float = when (voice?.trim()?.lowercase()) {
        "bright" -> BRIGHT
        "deep" -> DEEP
        else -> NATURAL
    }

    /** Aliases for the Delivery-preset / legacy mapping. */
    fun preset(voice: String?): Float = presetFor(voice)
    fun legacyFallback(voice: String?): Float = presetFor(voice)

    /**
     * Resolve a persisted `speech_rate` with the legacy fallback: a blank/absent value
     * takes the rate implied by [legacyVoice]; a present value is sanitized. A present
     * but unreadable value is [DEFAULT], never the legacy fallback — profile backfill,
     * the live-pref backfill and the engines all share this rule.
     */
    fun resolve(stored: String?, legacyVoice: String?): Float {
        val raw = stored?.trim().orEmpty()
        return if (raw.isEmpty()) presetFor(legacyVoice) else parse(raw)
    }

    /** The System TTS pitch owned by the `voice` register. */
    fun pitch(voice: String?): Float = when (voice?.trim()?.lowercase()) {
        "bright" -> 1.15f
        "deep" -> 0.85f
        else -> 1.0f
    }

    /**
     * Supertonic effective speed: user axis × mood × provider base. The result is not
     * snapped — only the user axis lives on the 0.1 grid.
     */
    fun effectiveSupertonic(
        user: Float,
        mood: VoiceMood = VoiceMood.WARM,
        base: Float = 1f,
    ): Float = sanitize(user) * mood.speed * base

    /**
     * Piper effective speed: user axis × provider base. Deliberately has no mood input:
     * Piper is a VITS phrase engine and the Delivery register lives in the user axis now,
     * so there is no second register rate and no mood term to compose. There is no Piper
     * `TtsProfile` yet, so the shipped callers use the default base 1.0.
     */
    fun effectivePiper(user: Float, base: Float = 1f): Float = sanitize(user) * base

    /**
     * System TTS effective speed: user axis × provider base. Deliberately has no mood
     * input: the mood path belongs to the on-device neural voice, never the system voice.
     */
    fun effectiveSystem(user: Float, base: Float = 1f): Float = sanitize(user) * base

    /** The two outputs the system engine takes from the policy: speed and register pitch. */
    data class SystemSpeech(val speed: Float, val pitch: Float)

    /** System TTS speed with the pitch from the `voice` register; mood cannot move it. */
    fun systemSpeech(user: Float, voice: String?, base: Float = 1f): SystemSpeech =
        SystemSpeech(effectiveSystem(user, base), pitch(voice))

    /**
     * Supertonic from the raw persisted pref: the engine's single entry point, including
     * the legacy voice fallback when the axis has never been materialised.
     */
    fun supertonicSpeed(
        stored: String?,
        voice: String?,
        mood: VoiceMood = VoiceMood.WARM,
        base: Float = 1f,
    ): Float = effectiveSupertonic(resolve(stored, voice), mood, base)

    /** Piper from the raw persisted pref: one axis, no mood and no register multiplier. */
    fun piperSpeed(stored: String?, voice: String?, base: Float = 1f): Float =
        effectivePiper(resolve(stored, voice), base)

    /**
     * System TTS from the raw persisted pref: speed is the resolved axis times the provider
     * base, and the pitch comes from the `voice` register. Mood has no input here.
     */
    fun systemSpeechFor(stored: String?, voice: String?, base: Float = 1f): SystemSpeech =
        systemSpeech(resolve(stored, voice), voice, base)

    /** The three shipped voice families the policy composes for. */
    enum class Engine { SUPERTONIC, PIPER, SYSTEM }

    /**
     * One composition entry point for callers/tests: Supertonic includes the mood term;
     * Piper and System ignore it.
     */
    fun effective(
        engine: Engine,
        user: Float,
        mood: VoiceMood = VoiceMood.WARM,
        base: Float = 1f,
    ): Float = when (engine) {
        Engine.SUPERTONIC -> effectiveSupertonic(user, mood, base)
        Engine.PIPER -> effectivePiper(user, base)
        Engine.SYSTEM -> effectiveSystem(user, base)
    }
}
