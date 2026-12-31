package com.hermesvox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * #651 → #202/#635: the exported chunk schedule the Python RMS/gain bench consumes is produced
 * by the real [SpeechChunker] and [TtsProfiles.SUPERTONIC], never reimplemented in Python.
 * The checked-in JSON is synthetic fixture text (not device data) and must match the code.
 */
class SpeechScheduleExportTest {

    private val utterances = listOf(
        SpeechScheduleExport.Utterance(
            "en-synthetic", "en",
            "Hello there. This is a synthetic sentence with a comma, and it continues for a little " +
                "while so the chunker has to grow its target and settle a sentence seam before the end.",
        ),
        SpeechScheduleExport.Utterance(
            "fr-synthetic", "fr",
            "Bonjour tout le monde. Voici une phrase de test avec une virgule, puis la suite arrive " +
                "après un petit moment pour vérifier la croissance des morceaux et la fin de la phrase.",
        ),
        SpeechScheduleExport.Utterance(
            "es-synthetic", "es",
            "Hola a todos. Esta es una frase sintética con una coma, y sigue un poco más para que el " +
                "troceador crezca y termine la frase antes del final.",
        ),
    )

    @Test fun the_checked_in_schedule_is_the_real_chunker_output() {
        val file = File("../../testdata/speech/chunk-schedule.json")
        val built = SpeechScheduleExport.build(TtsProfiles.SUPERTONIC, utterances)
        assertTrue("checked-in schedule export is missing", file.isFile)
        assertEquals(built, file.readText(Charsets.UTF_8))
        assertTrue(built.contains("\"schema\":1"))
        assertTrue(built.contains("\"id\":\"supertonic\""))
        assertTrue(built.contains("\"chunks\":["))
        // The export contains the chunker's actual chunks, including maximum-bound growth.
        val chunker = SpeechChunker(TtsProfiles.SUPERTONIC)
        for (u in utterances) {
            val chunks = chunker.chunkAll(u.text)
            assertTrue("no chunks for ${u.id}", chunks.isNotEmpty())
            for (c in chunks) assertTrue("over cap ${c.length}: $c", c.length <= TtsProfiles.SUPERTONIC.maxChunkChars)
        }
    }
}
