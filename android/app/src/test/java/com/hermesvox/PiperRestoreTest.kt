package com.hermesvox

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 0.10.1 (#653): Piper restored beside Supertonic 3 on sherpa-onnx 2.0.4.
 * These pin the model-install markers, the phoneme bridge's codepoint shape
 * and the release note that tells an upgrading user what changed.
 */
class PiperRestoreTest {

    @Test fun piper_install_requires_the_model_tokens_and_survives_a_pre_stamp_install() {
        val dir = Files.createTempDirectory("vox-piper-install").toFile()
        try {
            File(dir, "model.onnx").writeText("m")
            assertFalse("tokens.txt is required", ModelCatalog.isInstalledIn(dir, "piper-lessac"))
            File(dir, "tokens.txt").writeText("_ 0\n")
            assertTrue("pre-0.10 Piper dir (no stamp) stays installed",
                ModelCatalog.isInstalledIn(dir, "piper-lessac"))
            File(dir, "espeak-ng-data").mkdirs()
            assertTrue(ModelCatalog.isInstalledIn(dir, "piper-siwis"))

            // A stamped dir must match its pinned artifact; a stale stamp invalidates it.
            val stamp = File(dir, ModelCatalog.INSTALL_STAMP)
            val spec = ModelCatalog.blessed.first { it.id == "piper-lessac" }
            stamp.writeText(spec.sha256)
            assertTrue(ModelCatalog.isInstalledIn(dir, "piper-lessac"))
            stamp.writeText("0".repeat(64))
            assertFalse("a stamp for another artifact is not installed",
                ModelCatalog.isInstalledIn(dir, "piper-lessac"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun phonemizer_codepoints_keep_sentences_and_drop_empties() {
        val cps = PiperPhonemizer.toCodepoints(arrayOf("ab", "", "ç"))
        assertNotNull(cps)
        assertEquals(2, cps!!.size)
        assertArrayEquals(intArrayOf('a'.code, 'b'.code), cps[0])
        assertArrayEquals(intArrayOf('ç'.code), cps[1])
        assertNull("no sentences means no codepoints", PiperPhonemizer.toCodepoints(emptyArray()))
    }

    @Test fun the_0_10_1_release_note_explains_the_restore_and_the_default() {
        val note = ReleaseNotes.forVersion(153)
        assertNotNull("versionCode 153 must have a note", note)
        assertEquals("0.10.1", note!!.versionName)
        val all = note.bullets.joinToString(" ")
        assertTrue("names the restored Piper voices", all.contains("Piper voices are back"))
        assertTrue("names Supertonic 3 as the default",
            all.contains("Supertonic 3 remains the default on-device voice"))
        assertTrue("says a stored choice is kept", all.contains("stored voice choice"))
    }

    @Test fun every_piper_voice_is_selectable_through_the_policy() {
        for (voice in listOf(SherpaVoice.PIPER, SherpaVoice.PIPER_SIWIS,
            SherpaVoice.PIPER_TOM, SherpaVoice.PIPER_UPMC)) {
            val token = if (voice == SherpaVoice.PIPER) "piper" else voice.modelId
            assertEquals(token, TtsPolicy.localEngineOf(voice.modelId))
            assertEquals(voice.modelId, TtsPolicy.modelIdOf(voice.modelId))
            assertEquals(voice.modelId, SherpaVoice.fromEngineToken(voice.modelId)?.modelId)
        }
        assertEquals("piper", TtsPolicy.localEngineOf("piper"))
        assertEquals("piper-lessac", TtsPolicy.modelIdOf("piper"))
        assertEquals("Piper", TtsPolicy.displayName("piper"))
        assertEquals("en-us", SherpaVoice.PIPER.espeakVoice)
        assertEquals("fr", SherpaVoice.PIPER_SIWIS.espeakVoice)
        assertEquals("Piper · deep", ProfileScope.voiceLine(mapOf("tts" to "piper", "voice" to "deep")))
    }
}
