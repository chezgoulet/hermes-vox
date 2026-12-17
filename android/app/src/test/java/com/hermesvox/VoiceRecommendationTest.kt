package com.hermesvox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** After Piper's removal, Supertonic is the only on-device voice and still
 *  experimental; the default order resolves supertonic then the system voice. */
class VoiceRecommendationTest {
    private fun spec(id: String) = ModelCatalog.blessed.first { it.id == id }

    @Test
    fun supertonic_is_experimental_and_not_required() {
        assertFalse(spec("supertonic").recommended)
        assertTrue(spec("supertonic").desc.contains("experimental"))
    }

    @Test
    fun the_required_set_has_no_tts_voice() {
        val voices = ModelCatalog.required.filter { it.kind == "tts" }.map { it.id }
        assertEquals(emptyList<String>(), voices)
    }

    @Test
    fun piper_rows_and_default_order_entries_are_gone() {
        assertTrue(ModelCatalog.blessed.none { it.id.startsWith("piper-") })
        assertTrue(ModelCatalog.TTS_DEFAULT_ORDER.none { it.first.contains("piper") || it.second.contains("piper") })
    }

    @Test
    fun an_unset_pref_uses_supertonic_when_installed() {
        assertEquals("supertonic", ModelCatalog.defaultTtsOf { it == "supertonic" })
    }

    @Test
    fun nothing_installed_is_the_system_voice() {
        assertEquals("system", ModelCatalog.defaultTtsOf { false })
    }

    @Test
    fun a_stored_supertonic_choice_still_resolves_to_supertonic() {
        // The default is consulted only when the pref is unset; a stored token is read as-is.
        assertEquals(SherpaVoice.SUPERTONIC, SherpaVoice.fromEngineToken("supertonic"))
    }
}
