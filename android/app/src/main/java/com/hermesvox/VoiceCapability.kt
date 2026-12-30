package com.hermesvox

import java.util.Locale

/**
 * VoiceCapability — C5 of the localisation contract: a voice declares which languages it
 * can speak, and a mismatch with the resolved UI/recognition locale only WARNS.
 *
 * The capability set names every voice family this build ships: Piper (restored in 0.10.1,
 * with per-voice en-US / fr-FR artifacts), Supertonic 3 (31 languages including English,
 * French and Spanish) and the Android system voice (which delegates to the installed
 * engine, so it never makes a static claim about a missing pack). A mismatch is surfaced
 * in Settings and the log; it never blocks a call or rewrites the user's choice.
 *
 * Pure JVM so the declarations and warning rule are testable off-device.
 */
object VoiceCapability {

    const val PIPER = "piper"
    const val SUPERTONIC = "supertonic"
    const val SYSTEM = "system"

    /** The complete capability set for 0.11: Piper, Supertonic and system. */
    val ENGINES: List<String> = listOf(PIPER, SUPERTONIC, SYSTEM)

    /**
     * One engine family's declaration. [languages] is null for [SYSTEM] because the
     * installed Android TTS engine decides; [delegates] makes that explicit.
     */
    data class Capability(
        val engine: String,
        val languages: Set<String>?,
        val delegates: Boolean = false,
    ) {
        fun supports(language: String): Boolean =
            delegates || languages?.contains(language) == true
    }

    /** Map a stored `tts` token to its engine family. Unknown/blank tokens follow
     *  TtsPolicy and resolve to the system voice. */
    fun engineOf(token: String?): String {
        val t = token?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (t.isEmpty() || t == SYSTEM || t == "kokoro") return SYSTEM
        if (t == SUPERTONIC) return SUPERTONIC
        return when (SherpaVoice.fromEngineToken(t)) {
            null -> SYSTEM
            SherpaVoice.SUPERTONIC -> SUPERTONIC
            else -> PIPER
        }
    }

    /** The declaration for the selected token (a specific Piper voice keeps its own
     *  language rather than claiming the whole family's union). */
    fun capabilityOf(token: String?): Capability = when (val engine = engineOf(token)) {
        PIPER -> {
            val voice = SherpaVoice.fromEngineToken(token.orEmpty())
            Capability(PIPER, voice?.languages ?: setOf(AppLocale.FALLBACK))
        }
        SUPERTONIC -> Capability(SUPERTONIC, SherpaVoice.SUPERTONIC.languages)
        else -> Capability(SYSTEM, null, delegates = true)
    }

    /** The whole capability table keyed by engine family. */
    fun capabilities(): Map<String, Capability> = linkedMapOf(
        PIPER to Capability(PIPER, setOf("en", "fr")),
        SUPERTONIC to Capability(SUPERTONIC, SherpaVoice.SUPERTONIC.languages),
        SYSTEM to Capability(SYSTEM, null, delegates = true),
    )

    fun supports(token: String?, language: String): Boolean {
        val lang = language.trim().lowercase(Locale.ROOT).replace('_', '-').substringBefore('-')
        return capabilityOf(token).supports(lang)
    }

    /**
     * The one warning line for a selected voice that does not declare [language], or
     * null when it matches (or the system voice delegates). Starts with `event=` so the
     * literal-count rule treats it as a log template, not user-visible prose.
     */
    fun warning(token: String?, language: String): String? {
        val lang = language.trim().lowercase(Locale.ROOT).replace('_', '-').substringBefore('-')
        if (supports(token, lang)) return null
        val cap = capabilityOf(token)
        val declared = cap.languages?.joinToString(",") ?: "device"
        return "event=voice-language-mismatch engine=${cap.engine} language=$lang declared=$declared"
    }
}
