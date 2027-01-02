package com.hermesvox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Speech at the text/tool boundary: the chunker holds a buffer-end dot until the next delta, so
 * a `function_call` in the middle of a response must flush that held pre-tool tail before the
 * tool wait, without ending the stream or duplicating text when post-tool text arrives.
 */
class ToolBoundarySpeechTest {

    private val profile = TtsProfiles.SUPERTONIC
    private val pre = "Fair — those finished in under a second, no room to see a beat. " +
        "Let me run something with real duration to it."

    private fun norm(s: String) = s.replace(Regex("\\s+"), " ").trim()

    @Test
    fun pre_tool_tail_is_flushed_at_the_boundary_before_any_post_tool_text() {
        val post = "It ran for twenty-five seconds — thanks for waiting."
        val chunker = SpeechChunker(profile)
        val acc = StringBuilder()
        val out = ArrayList<String>()

        // The field shape: the pre-tool explanation arrives in streamed deltas.
        val split = pre.length / 2
        acc.append(pre, 0, split)
        chunker.drain(acc) { out += it }
        acc.append(pre, split, pre.length)
        chunker.drain(acc) { out += it }

        // The boundary arrives with the final `.` still held in the live buffer.
        assertTrue("the trailing dot must still be buffered before the boundary", acc.isNotEmpty())
        val boundary = chunker.flushBoundary(acc)
        out += boundary

        assertTrue("the boundary must emit the held tail", boundary.isNotEmpty())
        assertTrue("the buffer is consumed by the boundary flush", acc.isEmpty())
        assertEquals("all pre-tool text was spoken exactly once", norm(pre), norm(out.joinToString(" ")))
        assertTrue("the held tail ends the pre-tool explanation", out.joinToString(" ").endsWith("to it."))

        // A second boundary with nothing buffered is a no-op.
        assertTrue(chunker.flushBoundary(acc).isEmpty())

        // Post-tool text continues the same reply with no duplicate or doubled boundary.
        acc.append(post)
        chunker.drain(acc) { out += it }
        out += chunker.flush(acc)
        val joined = norm(out.joinToString(" "))
        assertEquals(norm("$pre $post"), joined)
        assertEquals("real duration appears once", 1, Regex("real duration").findAll(joined).count())
        assertEquals("the post-tool sentence appears once", 1, Regex("twenty-five seconds").findAll(joined).count())
    }

    @Test
    fun a_turn_with_no_tool_keeps_the_normal_end_of_turn_flush() {
        val text = pre
        val streamed = ArrayList<String>()
        val acc = StringBuilder()
        val chunker = SpeechChunker(profile)
        for (piece in listOf(text.take(15), text.substring(15, 45), text.drop(45))) {
            acc.append(piece)
            chunker.drain(acc) { streamed += it }
        }
        streamed += chunker.flush(acc)
        assertEquals(SpeechChunker(profile).chunkAll(text), streamed)
    }

    @Test
    fun a_tool_before_any_text_is_a_no_op_boundary() {
        val chunker = SpeechChunker(profile)
        val acc = StringBuilder()
        assertTrue("no buffered text -> no boundary chunks", chunker.flushBoundary(acc).isEmpty())
        assertEquals("the buffer stays empty", 0, acc.length)

        // The schedule is untouched: the following reply chunks exactly like a fresh stream.
        val text = "Bonjour tout le monde. La suite arrive après."
        acc.append(text)
        val out = ArrayList<String>()
        chunker.drain(acc) { out += it }
        out += chunker.flush(acc)
        assertEquals(SpeechChunker(profile).chunkAll(text), out)
        assertFalse(out.isEmpty())
    }
}
