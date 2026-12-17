package com.hermesvox

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Proves LatencyStats' per-turn outcome summary (emitted on every gate release)
 * and the rolling P50/P95 window (every 8th turn). Pure JVM — exercises
 * summaryLines()/windowCounts() directly, never touches VoxLog. C4: firstText
 * and firstAudio are BOTH recorded per turn — firstText at the first text delta,
 * firstAudio at the first real audible streamChunk write.
 */
class LatencyStatsTest {

    @Test fun per_turn_summary_every_call() {
        LatencyStats.reset()
        LatencyStats.pushStt(40)
        LatencyStats.pushFirstByte(120)
        LatencyStats.pushFirstText(150)
        LatencyStats.pushFirstAudio(180)
        LatencyStats.pushFullReply(900)
        val first = LatencyStats.summaryLines("turn", "stream-done", 1L)
        assertEquals(1, first.size)
        assertTrue(first[0], first[0].contains("event=turn label=turn gen=1 outcome=stream-done"))
        assertTrue(first[0], first[0].contains("stt=40 firstByte=120 firstText=150 firstAudio=180 fullReply=900"))
        // Phase 1: the speech-end anchored fields exist on the SAME line and are "-" when no
        // anchor was handed over (a typed turn), never 0 and never a stale one.
        assertTrue(first[0], first[0].contains("speechEndToFirstText=- speechEndToFirstAudio=- speechEndToRenderDone=- sttDecodeMs=-"))
        // per-turn values clear after every emit
        val second = LatencyStats.summaryLines("turn", "stream-done", 2L)
        assertEquals(1, second.size)
        assertTrue(second[0], second[0].contains("stt=- firstByte=- firstText=- firstAudio=- fullReply=-"))
        assertTrue(second[0], second[0].contains("speechEndToFirstText=- speechEndToFirstAudio=- speechEndToRenderDone=- sttDecodeMs=-"))
    }

    @Test fun rolling_p50_every_8th_then_clear() {
        LatencyStats.reset()
        fun seed() {
            LatencyStats.pushStt(40)
            LatencyStats.pushFirstByte(120)
            LatencyStats.pushFirstText(150)
            LatencyStats.pushFirstAudio(180)
            LatencyStats.pushFullReply(900)
        }
        for (i in 0L until 7L) { seed(); assertEquals(1, LatencyStats.summaryLines("turn", "stream-done", i).size) }
        seed()
        val eighth = LatencyStats.summaryLines("turn", "stream-done", 7L)
        assertEquals(11, eighth.size)                                 // 1 turn + 10 event=lat lines (5 legacy + 4 speech-end + first-sound)
        assertTrue(eighth[0], eighth[0].startsWith("event=turn"))
        assertEquals(10, eighth.drop(1).count { it.startsWith("event=lat") })
        val text = eighth.joinToString("\n")
        assertTrue(text, text.contains("metric=first-text"))
        // the conversational metrics have their own rolling rows, so a memory/cadence run
        // reads p50/p95 from the same 8-turn window as the legacy ones
        for (m in listOf("speech-to-text", "speech-to-audio", "speech-to-render", "stt-decode", "speech-to-first-sound"))
            assertTrue(text, text.contains("metric=$m"))
        // rolling window cleared after the 8th emit
        val cleared = LatencyStats.windowCounts()
        assertArrayEquals(IntArray(9) { 0 }, cleared)
        // a fresh push grows from 0
        LatencyStats.pushStt(50)
        val grown = LatencyStats.windowCounts()
        assertArrayEquals(intArrayOf(0, 0, 0, 0, 1, 0, 0, 0, 0), grown)
    }

    @Test fun reset_zeroes_window() {
        LatencyStats.reset()
        LatencyStats.pushStt(40)
        LatencyStats.pushFirstByte(120)
        LatencyStats.pushFirstText(150)
        LatencyStats.pushFirstAudio(180)
        LatencyStats.pushFullReply(900)
        assertArrayEquals(intArrayOf(1, 1, 1, 1, 1, 0, 0, 0, 0), LatencyStats.windowCounts())
        LatencyStats.reset()
        assertArrayEquals(IntArray(9) { 0 }, LatencyStats.windowCounts())
    }

    @Test fun session_turns_counts_since_reset() {
        LatencyStats.reset()
        // C3: event=turn carries a per-session cumulative count, reset only where the
        // host calls resetConversation (resetSessionTurns beside those call sites).
        val one = LatencyStats.summaryLines("turn", "stream-done", 1L)
        assertTrue(one[0], one[0].contains("session_turns=1"))
        val two = LatencyStats.summaryLines("turn", "stream-done", 2L)
        assertTrue(two[0], two[0].contains("session_turns=2"))
        val three = LatencyStats.summaryLines("turn", "stream-done", 3L)
        assertTrue(three[0], three[0].contains("session_turns=3"))
        LatencyStats.resetSessionTurns()   // what MainActivity does beside resetConversation
        val again = LatencyStats.summaryLines("turn", "stream-done", 4L)
        assertTrue(again[0], again[0].contains("session_turns=1"))
    }

    @Test fun session_e2_survives_the_rolling_window_and_resets_with_the_session() {
        LatencyStats.reset()
        assertNull("nothing measured is null, not 0", LatencyStats.sessionSpeechToAudioP50())
        for (v in listOf(2000L, 4000L, 3000L)) LatencyStats.pushSpeechToAudio(v)
        assertEquals(3000L, LatencyStats.sessionSpeechToAudioP50())
        // Eight emits clear the per-turn rolling window; the call's own number stays.
        repeat(8) { LatencyStats.summaryLines("turn", "stream-done", it.toLong()) }
        assertArrayEquals(IntArray(9) { 0 }, LatencyStats.windowCounts())
        assertEquals(3000L, LatencyStats.sessionSpeechToAudioP50())
        LatencyStats.resetSessionTurns()   // a new call
        assertNull(LatencyStats.sessionSpeechToAudioP50())
    }

    @Test fun speech_end_fields_ride_the_same_turn_line_and_clear() {
        LatencyStats.reset()
        // Phase 1: what a voice turn now reports — all four from the end of speech, plus the
        // recogniser's own time. 700/1400 ms is D18; these are the fields that can prove it.
        LatencyStats.pushSttDecode(420)
        LatencyStats.pushFirstText(2400)
        LatencyStats.pushSpeechToText(700)
        LatencyStats.pushFirstAudio(2100)
        LatencyStats.pushSpeechToAudio(1400)
        LatencyStats.pushSpeechToRender(4200)
        val line = LatencyStats.summaryLines("turn", "stream-done", 9L).first()
        assertTrue(line, line.contains("speechEndToFirstText=700"))
        assertTrue(line, line.contains("speechEndToFirstAudio=1400"))
        assertTrue(line, line.contains("speechEndToRenderDone=4200"))
        assertTrue(line, line.contains("sttDecodeMs=420"))
        // the legacy field is unchanged and still present (continuity with recorded baselines)
        assertTrue(line, line.contains("firstText=2400"))
        val next = LatencyStats.summaryLines("turn", "stream-done", 10L).first()
        assertTrue(next, next.contains("speechEndToFirstText=-"))
        assertTrue(next, next.contains("sttDecodeMs=-"))
    }

    /** G0.1/G0.2: route, segment count, last spoken sound and segment-gap p95, in order. */
    @Test fun turn_route_segments_last_sound_and_gap_are_pinned_in_order() {
        LatencyStats.reset()
        LatencyStats.setTurnRoute("RUNS")
        // Three 200/100/100 ms segments: starts 1000, 1400, 1800 (gaps 200 and 300);
        // the last segment is 1300 ms after the caller's speech-end anchor (500).
        LatencyStats.pushSpeechSegment(1000, 200, 500)
        LatencyStats.pushSpeechSegment(1400, 100, 500)
        LatencyStats.pushSpeechSegment(1800, 100, 500)
        val line = LatencyStats.summaryLines("turn", "stream-done", 1L).first()
        val tail = "route=runs segs=3 lastSound=1300 gapP95=200"
        assertTrue(line, line.endsWith("session_turns=1 $tail"))
        val order = listOf("route=runs", "segs=3", "lastSound=1300", "gapP95=200")
            .map { line.indexOf(it) }
        assertEquals("field order is pinned", order.sorted(), order)
        assertTrue(line, order.all { it >= 0 })
        // The per-turn fields clear after the emit: a typed/no-sound turn reports defaults.
        val next = LatencyStats.summaryLines("turn", "stream-done", 2L).first()
        assertTrue(next, next.endsWith("session_turns=2 route=- segs=0 lastSound=- gapP95=-"))
        // Only one segment: no gap can be measured, so gapP95 is "-" not 0.
        LatencyStats.pushSpeechSegment(2000, 250, 1000)
        val one = LatencyStats.summaryLines("turn", "stream-done", 3L).first()
        assertTrue(one, one.endsWith("segs=1 lastSound=1000 gapP95=-"))
    }

    /** G0.2: a chunk registered before the buffered audio ahead of it has played is placed
     * at its AUDIBLE start (buffered lead = registered samples - playback head), not at the
     * synthesis-registration instant; the gap is measured on that audible clock. */
    @Test fun segment_clock_places_buffered_ahead_chunks_at_their_audible_start() {
        LatencyStats.reset()
        // 44.1 kHz: first segment registered at 1000 ms (no lead) for 1000 ms of audio.
        val firstAt = LatencyStats.audibleSegmentStart(1000, registeredSamples = 0, playedSamples = 0, sampleRate = 44_100)
        assertEquals(1000L, firstAt)
        // The next 1000 ms chunk is registered 100 ms later (t=1100) while only 10 ms
        // (441 samples) of the previous chunk has played: 990 ms still buffered ahead, so
        // it is heard at 2090 ms, leaving a 90 ms audible gap after the first ends at 2000.
        val secondAt = LatencyStats.audibleSegmentStart(1100, registeredSamples = 44_100, playedSamples = 441, sampleRate = 44_100)
        assertEquals(2090L, secondAt)
        LatencyStats.pushSpeechSegment(firstAt, 1000, 0)
        LatencyStats.pushSpeechSegment(secondAt, 1000, 0)
        val line = LatencyStats.summaryLines("turn", "stream-done", 1L).first()
        assertTrue(line, line.endsWith("segs=2 lastSound=- gapP95=90"))
        // A head ahead of registration (or unknown rate) never moves the start into the past.
        assertEquals(5000L, LatencyStats.audibleSegmentStart(5000, 1000, 2000, 44_100))
        assertEquals(5000L, LatencyStats.audibleSegmentStart(5000, 1000, 0, 0))
    }

    /** Naturalness pass: the first sound of the turn, whoever made it, on the same line. */
    @Test fun first_sound_rides_the_turn_line_with_its_source_and_clears() {
        LatencyStats.reset()
        LatencyStats.pushSpeechToFirstSound(180, "cue")
        val line = LatencyStats.summaryLines("turn", "stream-done", 1L).first()
        assertTrue(line, line.contains("speechEndToFirstSound=180 firstSoundBy=cue"))
        assertTrue("the existing fields keep their order", line.contains("speechEndToRenderDone=- sttDecodeMs=- speechEndToFirstSound="))
        val next = LatencyStats.summaryLines("turn", "stream-done", 2L).first()
        assertTrue(next, next.contains("speechEndToFirstSound=- firstSoundBy=-"))
    }
}
