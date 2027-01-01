package com.hermesvox

import kotlin.math.ceil

/** The speech provider a compiled [TtsProfile] describes. */
enum class TtsProvider { SUPERTONIC, SYSTEM, PIPER }

/**
 * #651: the compiled per-provider speech profile.
 *
 * There is deliberately no JSON loader and no dynamic provider registry: every value is a
 * compile-time constant, and a new provider is a new branch in [TtsProfiles.forVoice] (the
 * separate piper-restore lane owns Piper's measured numbers). The profile carries both the
 * chunk schedule consumed by [SpeechChunker] and the playback/seam settings consumed by
 * [SherpaTts]/[AudioSeam].
 *
 * `measuredCharsPerSecond` is the conservative *measured* rate, not the host bench point:
 * the host sweep gives 13.79 chars/s and 14.5 in the older prose, while the phone measured
 * 12–16 chars/s (mean 14.2) across 11 real chunks. The lower bound, 12.0, is used so the
 * playback track never assumes the faster host or the mean. French/Spanish have no checked-in
 * render measurement; [multilingualCharsPerSecond] is the baseline's declared conservative
 * bound (0.80 × 12.0 = 9.6), labelled as a bound, not a measurement.
 */
data class TtsProfile(
    val id: String,
    val provider: TtsProvider,
    /** True when the engine is fed sentence/clause chunks; false for whole-utterance engines. */
    val chunked: Boolean,
    /** True when the engine receives the full reply in one call (System TTS). */
    val wholeUtterance: Boolean,
    /** Conservative measured chars/sec for English (lower bound of the device range). */
    val measuredCharsPerSecond: Float,
    /** Conservative worst-case chars/sec for the broader supported language set (fr/es). */
    val multilingualCharsPerSecond: Float,
    /** First chunk target: short so first audio arrives quickly. */
    val firstChunkTarget: Int,
    val minChunkChars: Int,
    val maxChunkChars: Int,
    /** Growth applied to the previous actual chunk length, bounded by [maxChunkChars]. */
    val growth: Float,
    /** Base pause scale (Supertonic `silenceScale`; VoiceMood scales it around WARM). */
    val silenceScale: Float,
    /**
     * #388/#651 provider seam: the base speed factor passed into [SpeechRate]. It is 1.0 for
     * every shipped provider today; a future measured provider profile can change its own
     * base here without changing the one user axis or the engine call sites.
     */
    val speechRateBase: Float,
    /** Maximum leading silence kept per synthesized chunk (ms). */
    val leadTrimMs: Int,
    /** Maximum trailing silence kept per synthesized chunk (ms). */
    val tailTrimMs: Int,
    /** Gap inserted between streamed chunks (ms). */
    val seamGapMs: Int,
    /** Persistent AudioTrack capacity for this profile (seconds). */
    val audioTrackSeconds: Float,
    /** Headroom target the track capacity is sized against. */
    val minHeadroomRatio: Float,
) {
    /**
     * Worst-case single-chunk audio for this profile: the slowest measured/declared rate,
     * the hardest Delivery × mood × user speech_rate combination, with the measured 1.1 s
     * fragment floor. Whole-utterance/unchunked profiles report 0 (no streaming track).
     *
     * This bounds normal chunks up to [maxChunkChars]. A single whitespace-delimited token
     * longer than [maxChunkChars] (a URL or email, for example) is deliberately emitted whole
     * by [SpeechChunker] rather than split mid-token, so that exception can exceed this bound;
     * the 17.0 s Supertonic track is sized for the max-chunk envelope, not unbounded tokens.
     */
    val worstChunkAudioSeconds: Float
        get() = if (!chunked || multilingualCharsPerSecond <= 0f) 0f
        else TtsSizing.worstAudioSeconds(maxChunkChars, multilingualCharsPerSecond)

    /** Actual headroom of [audioTrackSeconds] over [worstChunkAudioSeconds]. */
    val audioTrackHeadroomRatio: Float
        get() = if (worstChunkAudioSeconds <= 0f) 0f
        else audioTrackSeconds / worstChunkAudioSeconds
}

/** Pure arithmetic shared by the compiled profiles, tests and the Python `--check` hook. */
object TtsSizing {
    /**
     * The current 0.10/0.11 Deep register is 0.88 (stricter than the baseline's modeled 0.9),
     * TENSE is 0.92 and the slowest user speech_rate is 0.7. Using the product of the slowest
     * shipped factors is deliberately conservative.
     */
    const val DELIVERY_DEEP_FACTOR = 0.88f
    const val MOOD_TENSE_FACTOR = 0.92f
    const val MIN_USER_SPEECH_RATE = 0.7f
    const val HEADROOM_TARGET = 1.5f
    const val FRAGMENT_FLOOR_SECS = 1.1f
    const val WORST_EFFECTIVE_SPEED = DELIVERY_DEEP_FACTOR * MOOD_TENSE_FACTOR * MIN_USER_SPEECH_RATE

    fun worstAudioSeconds(chars: Int, conservativeCps: Float): Float {
        if (chars <= 0 || conservativeCps <= 0f) return 0f
        val raw = chars / (conservativeCps * WORST_EFFECTIVE_SPEED)
        return maxOf(FRAGMENT_FLOOR_SECS, raw)
    }

    fun requiredTrackSeconds(chars: Int, conservativeCps: Float): Float =
        worstAudioSeconds(chars, conservativeCps) * HEADROOM_TARGET

    /** Round the required track up to the next half-second so headroom is never shaved. */
    fun roundedTrackSeconds(chars: Int, conservativeCps: Float): Float =
        ceil(requiredTrackSeconds(chars, conservativeCps) * 2f) / 2f
}

/** The compiled provider profiles. */
object TtsProfiles {
    /**
     * Supertonic 3: chunked, sentence-preferred. 24-char first piece, 3× growth capped at
     * 60 chars, 1.1 s fragment floor preserved by min 12. Track = 17.0 s = worst-case
     * 60 chars at 9.6 chars/s × TENSE(0.92) × Deep(0.88) × speech_rate(0.7)
     * (= 11.03 s) × 1.5 headroom, rounded up to 0.5 s.
     */
    val SUPERTONIC = TtsProfile(
        id = "supertonic",
        provider = TtsProvider.SUPERTONIC,
        chunked = true,
        wholeUtterance = false,
        measuredCharsPerSecond = 12.0f,
        multilingualCharsPerSecond = 9.6f,
        firstChunkTarget = 24,
        minChunkChars = 12,
        maxChunkChars = 60,
        growth = 3.0f,
        silenceScale = 0.2f,
        speechRateBase = 1.0f,
        leadTrimMs = 20,
        tailTrimMs = 30,
        seamGapMs = 30,
        audioTrackSeconds = 17.0f,
        minHeadroomRatio = TtsSizing.HEADROOM_TARGET,
    )

    /**
     * System TTS: whole utterance. The platform engine owns its own queueing and speed;
     * it is never chunked by [SpeechChunker] and builds no stream track.
     */
    val SYSTEM = TtsProfile(
        id = "system",
        provider = TtsProvider.SYSTEM,
        chunked = false,
        wholeUtterance = true,
        measuredCharsPerSecond = 0f,
        multilingualCharsPerSecond = 0f,
        firstChunkTarget = 0,
        minChunkChars = 0,
        maxChunkChars = 0,
        growth = 1f,
        silenceScale = 0.2f,
        speechRateBase = 1.0f,
        leadTrimMs = 0,
        tailTrimMs = 0,
        seamGapMs = 0,
        audioTrackSeconds = 0f,
        minHeadroomRatio = 0f,
    )

    /**
     * The compiled profile for an engine. Supertonic has one; System gets [SYSTEM]. Piper is
     * intentionally the extension point for the separate piper-restore lane (its own measured
     * values): returning null keeps Piper on the legacy [StreamTextChunker] path until then.
     */
    fun forVoice(voice: SherpaVoice): TtsProfile? = when {
        voice.isSupertonic -> SUPERTONIC
        else -> null
    }

    /** The chunked profile for a live engine, or null when it is not chunk-profiled. */
    fun chunkProfileFor(tts: VoxTts?): TtsProfile? = tts?.profile?.takeIf { it.chunked }
}

/** Interpret a stored `speech_rate` preference (#388): one policy, [SpeechRate.sanitize]. */
fun normalizeSpeechRate(raw: Float): Float = SpeechRate.sanitize(raw)
