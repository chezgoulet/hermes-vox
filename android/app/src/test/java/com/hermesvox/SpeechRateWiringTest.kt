package com.hermesvox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

/**
 * #388 wiring: the shipped engines compose through the one SpeechRate policy, the
 * Delivery picker moves that axis, and migration's backfilled number is the speed the
 * engines actually use (never a second register multiplier).
 */
class SpeechRateWiringTest {

    @Test fun legacyBrightAndDeepSurviveTheShippedEngineEntryPointsWithinPointZeroTwo() {
        val legacy = mapOf("system" to 1.0f, "bright" to 1.12f, "deep" to 0.88f)
        for ((voice, old) in legacy) {
            val supertonic = SpeechRate.supertonicSpeed(null, voice, VoiceMood.WARM)
            val piper = SpeechRate.piperSpeed(null, voice)
            val system = SpeechRate.systemSpeechFor(null, voice)
            assertTrue("Supertonic $voice: $supertonic vs $old", abs(supertonic - old) <= 0.02f + 1e-4f)
            assertTrue("Piper $voice: $piper vs $old", abs(piper - old) <= 0.02f + 1e-4f)
            assertTrue("System $voice: ${system.speed} vs $old", abs(system.speed - old) <= 0.02f + 1e-4f)
            assertEquals("System pitch follows the register", SpeechRate.pitch(voice), system.pitch)
        }
    }

    @Test fun migratedProfileRateFlowsThroughTheEngineWithoutDoubleCounting() {
        val live = mapOf("voice" to "bright")
        val reader: (ProfileScope.Scoped) -> String? = { k -> live[k.key] }
        val home = Profiles.Profile("home", "https://gw.example", "enc:home", model = "hermes-agent", agentName = "home")
        val migrated = ProfileScope.migrate(listOf(home), reader).single()
        assertEquals("legacy Bright backfills to the 0.1 grid", "1.1", migrated.own[SpeechRate.PREF])

        val activeRate = ProfileScope.backfillActiveSpeechRate(listOf(migrated), "home", reader)
        assertEquals("the active live pref gets the backfilled rate", "1.1", activeRate)
        // Bright must be 1.1 — not the old double-counted 1.1 × 1.12 = 1.232.
        assertEquals(1.1f, SpeechRate.supertonicSpeed(activeRate, "bright"), 1e-5f)
        assertEquals(1.1f, SpeechRate.piperSpeed(activeRate, "bright"), 1e-5f)
        val system = SpeechRate.systemSpeechFor(activeRate, "bright")
        assertEquals(1.1f, system.speed, 1e-5f)
        assertEquals(1.15f, system.pitch, 1e-5f)
    }

    @Test fun shippedEnginesAndTheDeliveryPickerDelegateToTheOnePolicy() {
        val src = File("src/main/java/com/hermesvox")
        val sherpa = File(src, "SherpaTts.kt").readText()
        assertTrue("SherpaTts Supertonic must compose through SpeechRate",
            sherpa.contains("SpeechRate.supertonicSpeed("))
        assertTrue("SherpaTts Piper must compose through SpeechRate",
            sherpa.contains("SpeechRate.piperSpeed("))
        assertFalse("SherpaTts must not keep a second register speed multiplier",
            Regex("""voiceSpeed\s*\*""").containsMatchIn(sherpa))

        val warm = File(src, "WarmTts.kt").readText()
        assertTrue("System TTS must compose through SpeechRate",
            warm.contains("SpeechRate.systemSpeechFor("))
        assertFalse("System TTS must not multiply a register speed by currentSpeechRate",
            Regex("""baseSpeechRate\s*\*|rate\s*\*\s*currentSpeechRate""").containsMatchIn(warm))

        val settings = File(src, "SettingsActivity.kt").readText()
        assertTrue("the Delivery picker must move the speech_rate axis",
            settings.contains("SpeechRate.presetFor(token)"))
        assertTrue("the Delivery picker writes SpeechRate.PREF",
            settings.contains("putFloat(SpeechRate.PREF"))

        val main = File(src, "MainActivity.kt").readText()
        assertTrue("migration/backfill still materialises the active live rate",
            main.contains("ProfileScope.backfillActiveSpeechRate("))
        assertTrue(main.contains("ScopedPrefs.write(this, SpeechRate.PREF, liveRate)"))
    }
}
