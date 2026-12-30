package com.hermesvox

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * D38 — **the phone does not decide what an utterance means; the mind does.**
 *
 * A local grammar used to match the caller's words before the mind was asked, so a regex on the
 * phone was a second actor and "set a timer" never reached the mind, with Presence on or off. The
 * turn path has no local branch: every voice turn is submitted.
 */
class MindOwnsThePhoneTest {

    private val src = File("src/main/java/com/hermesvox")
    private val vc = File(src, "VoiceController.kt").readText()

    @Test
    fun every_voice_turn_goes_to_the_mind_and_no_utterance_is_taken_locally() {
        val turn = vc.substringAfter("private fun runStreamedTurn(")
            .substringBefore("private fun emitEvents(")
        // No parser, no local dispatch, no early return that keeps a turn off the wire.
        assertFalse("the turn path must not parse the caller's words", turn.contains("LocalActionGrammar"))
        assertFalse("the turn path must not take a local action", turn.contains("takeLocalAction"))
        // Both submit branches are the mind: a voice turn through voiceTurn, a typed turn through
        // startStream. There is no third branch for a phrase such as "set a timer".
        assertTrue(turn.contains("session.voiceTurn(turnText, instructions, reasoning)"))
        assertTrue(turn.contains("session.startStream(text)"))
    }

    @Test
    fun no_alpha_set_can_keep_a_voice_turn_off_the_wire() {
        val turn = vc.substringAfter("private fun runStreamedTurn(")
            .substringBefore("private fun emitEvents(")
        // Presence may qualify how the phone prepares a turn (for example the resume offer), but
        // neither submit branch may be put behind the gate: that would recreate the second actor.
        val lines = turn.lines()
        val submits = lines.withIndex().filter { (_, line) ->
            line.contains("session.voiceTurn(") || line.contains("session.startStream(")
        }
        assertTrue("both submit branches are present",
            submits.any { it.value.contains("session.voiceTurn(") } &&
                submits.any { it.value.contains("session.startStream(") })
        for ((index, line) in submits) {
            val window = lines.subList(maxOf(0, index - 4), index + 1).joinToString("\n")
            assertFalse("the mind is asked without an alpha gate: $window", window.contains("AlphaGate"))
        }
    }

    @Test
    fun no_source_file_parses_an_utterance_into_a_phone_action() {
        val files = src.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }
        for (f in files) {
            val body = f.readText()
            assertFalse("${f.name} still references the deleted grammar", body.contains("LocalActionGrammar"))
            assertFalse("${f.name} still dispatches a local action", body.contains("takeLocalAction"))
        }
        assertFalse(
            "the receipt no longer has a local-action reason",
            File(src, "ErHandoff.kt").readText().contains("REASON_LOCAL_ACTION"),
        )
    }
}
