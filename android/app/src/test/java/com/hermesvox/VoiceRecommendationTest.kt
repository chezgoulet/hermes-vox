package com.hermesvox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.10.1: Piper voices are restored alongside Supertonic 3 under GPL-3.0.
 * Supertonic 3 stays the default on-device voice while experimental when
 * installed; Piper is selectable and the fallback; a stored choice is never
 * rewritten; the system voice is the fallback when no on-device model exists.
 */
class VoiceRecommendationTest {
    private fun spec(id: String) = ModelCatalog.blessed.first { it.id == id }

    @Test
    fun piper_is_recommended_and_supertonic_is_experimental() {
        assertTrue(spec("piper-lessac").recommended)
        assertFalse(spec("supertonic").recommended)
        assertTrue(spec("supertonic").desc.contains("experimental"))
        assertTrue(spec("piper-lessac").desc.contains("most consistent in the field"))
    }

    @Test
    fun the_required_set_still_holds_exactly_one_voice() {
        val voices = ModelCatalog.required.filter { it.kind == "tts" }.map { it.id }
        assertEquals(listOf("piper-lessac"), voices)
    }

    @Test
    fun piper_rows_and_default_order_entries_are_restored() {
        for (id in listOf("piper-lessac", "piper-siwis", "piper-tom", "piper-upmc")) {
            assertEquals(id, spec(id).id)
            assertTrue(ModelCatalog.TTS_DEFAULT_ORDER.any { it.first == id })
        }
    }

    @Test
    fun an_unset_pref_prefers_supertonic_when_both_are_installed() {
        assertEquals("supertonic", ModelCatalog.defaultTtsOf { it == "piper-lessac" || it == "supertonic" })
    }

    @Test
    fun an_unset_pref_uses_supertonic_when_installed() {
        assertEquals("supertonic", ModelCatalog.defaultTtsOf { it == "supertonic" })
    }

    @Test
    fun piper_is_the_fallback_when_supertonic_is_not_installed() {
        assertEquals("piper", ModelCatalog.defaultTtsOf { it == "piper-lessac" })
        assertEquals("piper-siwis", ModelCatalog.defaultTtsOf { it == "piper-siwis" })
        assertEquals("piper", ModelCatalog.defaultTtsOf { it == "piper-lessac" || it == "piper-upmc" })
        assertEquals("piper-upmc", ModelCatalog.defaultTtsOf { it == "piper-upmc" })
    }

    @Test
    fun nothing_installed_is_the_system_voice() {
        assertEquals("system", ModelCatalog.defaultTtsOf { false })
    }

    @Test
    fun stored_choices_resolve_without_changing() {
        assertEquals(SherpaVoice.SUPERTONIC, SherpaVoice.fromEngineToken("supertonic"))
        assertEquals(SherpaVoice.PIPER, SherpaVoice.fromEngineToken("piper"))
        assertEquals(SherpaVoice.PIPER, SherpaVoice.fromEngineToken("piper-lessac"))
        assertEquals("piper", TtsPolicy.localEngineOf("piper"))
        assertEquals("piper-lessac", TtsPolicy.modelIdOf("piper"))
        assertEquals(SherpaVoice.PIPER_SIWIS, SherpaVoice.fromEngineToken("piper-siwis"))
        assertEquals(SherpaVoice.PIPER_TOM, SherpaVoice.fromEngineToken("piper-tom"))
        assertEquals(SherpaVoice.PIPER_UPMC, SherpaVoice.fromEngineToken("piper-upmc"))
        assertEquals("system", TtsPolicy.localEngineOf("system") ?: "system")
    }
}
