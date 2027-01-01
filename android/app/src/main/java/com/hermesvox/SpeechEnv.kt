package com.hermesvox

/**
 * #202 / #635: the speech environment attached to every speech log line and every copied
 * speech report.
 *
 * The cut-off and loudness reports (#202, #635) could not be triaged from the log because a
 * speech line did not say which utterance/chunk it was, which profile/engine/voice produced it,
 * what effective rate was applied, where the audio was routed, at what volume, or whether the
 * Presence gate was on. This is the stable, copyable shape for those facts.
 *
 * Pure JVM (no Android types) so formatting and precedence are unit-proven; the Android edge
 * that reads the device facts is [SpeechEnvCollect].
 */
data class SpeechHeader(
    val version: String,
    val build: String,
    val device: String,
)

data class SpeechEnv(
    val header: SpeechHeader,
    val profile: String,
    val engine: String,
    val voice: String,
    val effectiveRate: Float,
    val route: String,
    val volume: String,
    val presenceGate: String,
    val utteranceId: String = "",
    val chunkId: String = "",
    val chunkIdx: Int = 0,
) {
    /** Fields appended to existing speech lines. Values are closed/sanitised tokens. */
    fun fields(): String = buildString {
        append(" utt=").append(tok(utteranceId))
        append(" chunk=").append(tok(chunkId))
        append(" chunkIdx=").append(chunkIdx)
        append(" profile=").append(tok(profile))
        append(" engine=").append(tok(engine))
        append(" voice=").append(tok(voice))
        append(" rate=").append(num(effectiveRate, 4))
        append(" route=").append(tok(route))
        append(" volume=").append(tok(volume))
        append(" presenceGate=").append(tok(presenceGate))
    }

    /** The one environment line, carrying the report header in addition to the env fields. */
    fun envLine(): String = buildString {
        append("event=speech-env version=").append(tok(header.version))
        append(" build=").append(tok(header.build))
        append(" device=").append(tok(header.device))
        append(fields())
    }

    fun withIds(utterance: String, chunkIndex: Int, chunk: String = ""): SpeechEnv = copy(
        utteranceId = utterance,
        chunkIdx = chunkIndex,
        chunkId = chunk.ifBlank { if (chunkIndex > 0) "$utterance-c$chunkIndex" else "" },
    )

    companion object {
        fun fallback(engine: String, voice: String): SpeechEnv = SpeechEnv(
            header = SpeechHeader("unknown", "unknown", "unknown"),
            profile = profileId(null, voice, engine),
            engine = engine.ifBlank { "none" },
            voice = voice.ifBlank { engine.ifBlank { "none" } },
            effectiveRate = 1f,
            route = "unknown",
            volume = "unknown",
            presenceGate = "unknown",
        )

        /** The profile token. Piper is captured honestly even before its measured profile lands. */
        fun profileId(profile: TtsProfile?, voice: String, engine: String): String {
            if (profile != null) return profile.id
            val e = engine.trim().lowercase()
            val v = voice.trim().lowercase()
            return when {
                v.startsWith("piper") || e.startsWith("piper") -> "piper"
                e == "system" || v == "system" -> "system"
                e == "supertonic" || v == "supertonic" -> "supertonic"
                e.isNotBlank() -> e
                else -> "unknown"
            }
        }

        fun tok(value: String): String = value.trim().lowercase()
            .replace(Regex("[^a-z0-9._/()+\\-]+"), "_")
            .ifBlank { "-" }

        fun num(value: Float, decimals: Int): String =
            String.format(java.util.Locale.ROOT, "%.${decimals}f", value)
    }
}

/** The effective-speed formula shared with #651 and #388: user speech_rate × mood speed. */
object SpeechSpeed {
    const val WORST_EFFECTIVE_SPEED = 0.88f * 0.92f * 0.7f   // conservative #651 sizing floor

    fun effective(registerFactor: Float, moodSpeed: Float, speechRate: Float): Float =
        registerFactor * moodSpeed * speechRate

    /**
     * The rate actually applied by [SherpaTts]: Supertonic applies mood speed; Piper does not
     * (`SherpaTts.synth`), and System TTS applies speech_rate with no mood. The delivery
     * register is only [SpeechRate]'s legacy fallback, never a second multiplier.
     */
    @Suppress("UNUSED_PARAMETER")
    fun effectiveFor(
        engine: String,
        registerToken: String,
        mood: VoiceMood,
        speechRate: Float,
        moodApplies: Boolean,
    ): Float {
        val moodFactor = if (moodApplies && engine != "system") mood.speed else 1f
        return effective(1f, moodFactor, SpeechRate.sanitize(speechRate))
    }
}
