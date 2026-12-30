package com.hermesvox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** #388: the pure speech-rate policy — axis, grid, legacy fallback and composition. */
class SpeechRateTest {

    // ---- axis and grid --------------------------------------------------------------------

    @Test fun theAxisIsZeroPointSevenToTwoInTenthsDefaultingToOne() {
        assertEquals(0.7f, SpeechRate.MIN)
        assertEquals(2.0f, SpeechRate.MAX)
        assertEquals(0.1f, SpeechRate.STEP)
        assertEquals(1.0f, SpeechRate.DEFAULT)
        assertEquals("speech_rate", SpeechRate.PREF)
        assertEquals("speech_rate", SpeechRate.KEY)
    }

    @Test fun sanitizeClampsSnapsAndDefaultsBadInput() {
        assertEquals(0.7f, SpeechRate.sanitize(0.1f))
        assertEquals(0.7f, SpeechRate.sanitize(-4f))
        assertEquals(2.0f, SpeechRate.sanitize(9f))
        assertEquals(1.0f, SpeechRate.sanitize(Float.NaN))
        assertEquals(1.0f, SpeechRate.sanitize(Float.POSITIVE_INFINITY))
        assertEquals(1.0f, SpeechRate.sanitize(Float.NEGATIVE_INFINITY))
        assertEquals(1.0f, SpeechRate.sanitize(""))
        assertEquals(1.0f, SpeechRate.sanitize("fast"))
        assertEquals(1.0f, SpeechRate.sanitize(null))
        assertEquals("1.3", SpeechRate.format(1.3f))
        assertEquals("0.7", SpeechRate.format(0.1f))
    }

    @Test fun snapMovesEveryValueToTheNearestTenthInsideTheBounds() {
        assertEquals(0.7f, SpeechRate.snap(0.74f))
        assertEquals(0.8f, SpeechRate.snap(0.75f))
        assertEquals(1.0f, SpeechRate.snap(1.04f))
        assertEquals(1.1f, SpeechRate.snap(1.06f))
        assertEquals(1.2f, SpeechRate.snap(1.15f))
        assertEquals(2.0f, SpeechRate.snap(1.96f))
        assertEquals(0.7f, SpeechRate.snap(0.64f))
    }

    @Test fun everyGridValueRoundTripsThroughTheStoredString() {
        var tenths = 7
        while (tenths <= 20) {
            val rate = tenths / 10f
            val stored = SpeechRate.store(rate)
            assertEquals(stored, SpeechRate.format(rate))
            assertEquals(rate, SpeechRate.parse(stored))
            assertEquals(rate, SpeechRate.sanitize(rate))
            tenths++
        }
    }

    // ---- Delivery presets and legacy fallback ---------------------------------------------

    @Test fun deliveryPresetsSnapToTheGrid() {
        assertEquals(1.0f, SpeechRate.presetFor("system"))
        assertEquals(1.0f, SpeechRate.presetFor("natural"))
        assertEquals(1.0f, SpeechRate.presetFor(null))
        assertEquals(1.1f, SpeechRate.preset("bright"))
        assertEquals(0.9f, SpeechRate.presetFor("DEEP"))
        assertEquals(1.1f, SpeechRate.legacyFallback(" bright "))
    }

    @Test fun legacyFallbackResolvesWithinTwoHundredthsOfTodaysOutput() {
        // Today's WarmTts.voiceRegister rates: Natural 1.0, Bright 1.12, Deep 0.88.
        val today = mapOf("system" to 1.0f, "bright" to 1.12f, "deep" to 0.88f)
        for ((voice, oldSpeed) in today) {
            val resolved = SpeechRate.resolve(null, voice)
            assertTrue("$voice: $resolved vs $oldSpeed", abs(resolved - oldSpeed) <= 0.02f + 1e-4f)
        }
        // A stored value beats the legacy register; a blank one still uses the fallback.
        assertEquals(1.4f, SpeechRate.resolve("1.4", "bright"))
        assertEquals(1.1f, SpeechRate.resolve("  ", "bright"))
        assertEquals(1.0f, SpeechRate.resolve("garbage", "deep"))
    }

    @Test fun displayedStoredAndEffectiveAreTheSameAtWarm() {
        var tenths = 7
        while (tenths <= 20) {
            val rate = tenths / 10f
            assertEquals(SpeechRate.format(rate), SpeechRate.store(rate))
            assertEquals(rate, SpeechRate.parse(SpeechRate.format(rate)))
            assertEquals("Supertonic at WARM/base 1", rate,
                SpeechRate.effectiveSupertonic(rate, VoiceMood.WARM, base = 1f))
            assertEquals("System at base 1", rate, SpeechRate.effectiveSystem(rate, base = 1f))
            tenths++
        }
    }

    // ---- composition ----------------------------------------------------------------------

    @Test fun supertonicComposesUserTimesMoodTimesProviderBase() {
        for (mood in VoiceMood.values()) {
            val expected = 1.2f * mood.speed * 1.1f
            assertEquals("$mood", expected,
                SpeechRate.effectiveSupertonic(1.2f, mood, base = 1.1f), 1e-5f)
            assertEquals("$mood via effective", expected,
                SpeechRate.effective(SpeechRate.Engine.SUPERTONIC, 1.2f, mood, base = 1.1f), 1e-5f)
        }
        assertNotEquals(
            SpeechRate.effectiveSupertonic(1.0f, VoiceMood.TENSE),
            SpeechRate.effectiveSupertonic(1.0f, VoiceMood.LIVELY),
        )
    }

    @Test fun systemComposesUserTimesProviderBaseAndMoodNeverMovesIt() {
        for (mood in VoiceMood.values()) {
            assertEquals("$mood must not move system output", 1.1f * 1.2f,
                SpeechRate.effectiveSystem(1.1f, base = 1.2f), 1e-6f)
            assertEquals("$mood via effective must not move system output", 1.1f * 1.2f,
                SpeechRate.effective(SpeechRate.Engine.SYSTEM, 1.1f, mood, base = 1.2f), 1e-6f)
        }
        val natural = SpeechRate.systemSpeech(1.4f, "system", base = 1f)
        assertEquals(1.4f, natural.speed)
        assertEquals(1.0f, natural.pitch)
        val bright = SpeechRate.systemSpeech(1.4f, "bright", base = 1f)
        assertEquals(1.4f, bright.speed)
        assertEquals(1.15f, bright.pitch)
        val deep = SpeechRate.systemSpeech(1.4f, "deep", base = 1f)
        assertEquals(1.4f, deep.speed)
        assertEquals(0.85f, deep.pitch)
    }

    @Test fun compositionSanitizesTheUserAxisWithoutClampingProviderBase() {
        // The user axis is clamped/snapped; the provider base is a future seam and passes through.
        assertEquals(0.7f * 1.06f * 1.0f,
            SpeechRate.effectiveSupertonic(0.1f, VoiceMood.LIVELY, base = 1.0f), 1e-5f)
        assertEquals(1.2f * 1.0f, SpeechRate.effectiveSystem(1.16f, base = 1.0f), 1e-5f)
        assertEquals(2.0f * 1.06f * 1.25f,
            SpeechRate.effectiveSupertonic(2.0f, VoiceMood.LIVELY, base = 1.25f), 1e-5f)
    }
}
