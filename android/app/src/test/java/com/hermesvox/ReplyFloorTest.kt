package com.hermesvox

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * How a tool-gap Presence line and the next reply chunk share the streaming track. Both
 * orderings must keep the next chunk: the glue finishes first (stream must reopen), or the chunk
 * arrives first (worker handoff cuts the glue and claims the new track; the late glue completion
 * must not reset it).
 */
class ReplyFloorTest {

    @Test
    fun a_gap_line_ending_before_the_next_reply_chunk_reopens_the_stream() {
        val floor = ReplyFloor()
        floor.streamBegin()
        floor.replyChunk()                         // pre-tool chunk owns the track
        assertTrue(floor.replyOwnsTrack())

        assertTrue("taking the floor detaches the idle reply track", floor.glueStarted())
        assertFalse(floor.replyOwnsTrack())
        assertTrue(floor.glueOwnsTrack())

        assertTrue("glue ended before any new chunk -> caller must reopen", floor.glueFinished())
        assertFalse(floor.glueOwnsTrack())
        // The reopened stream receives the next chunk normally.
        floor.replyChunk()
        assertTrue(floor.replyOwnsTrack())
    }

    @Test
    fun a_reply_chunk_arriving_during_the_gap_line_keeps_the_new_track() {
        val floor = ReplyFloor()
        floor.streamBegin()
        floor.replyChunk()
        floor.glueStarted()                        // gap line playing
        floor.replyChunk()                         // worker handoff cut it and wrote next chunk
        assertFalse("late glue completion must not reopen/reset the new track", floor.glueFinished())
        assertTrue("the reply still owns the track with its next chunk", floor.replyOwnsTrack())
    }

    @Test
    fun a_glue_before_any_reply_chunk_does_not_detach_but_still_reopens() {
        val floor = ReplyFloor()
        floor.streamBegin()
        assertFalse(floor.glueStarted())
        assertTrue(floor.glueFinished())
    }

    @Test
    fun an_unstarted_or_failed_glue_asks_for_reopen_only_when_it_held_the_floor() {
        val floor = ReplyFloor()
        floor.streamBegin()
        assertFalse("glue that never started has nothing to finish", floor.glueFinished())

        floor.replyChunk()
        assertTrue(floor.glueStarted())
        // The host refused the one-shot: release the claim and reopen the reply stream.
        assertTrue(floor.glueFinished())
        assertFalse(floor.glueOwnsTrack())
        // A second completion (double callback) is harmless.
        assertFalse(floor.glueFinished())
    }

    @Test
    fun stream_abort_clears_both_owners() {
        val floor = ReplyFloor()
        floor.streamBegin()
        floor.replyChunk()
        floor.glueStarted()
        floor.streamAborted()
        assertFalse(floor.replyOwnsTrack())
        assertFalse(floor.glueOwnsTrack())
        assertFalse(floor.glueFinished())
    }
}
