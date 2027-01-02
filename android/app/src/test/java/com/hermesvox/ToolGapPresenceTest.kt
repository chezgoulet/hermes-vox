package com.hermesvox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A tool wait after pre-tool text is a Presence window again: cadence and filler timing re-arm
 * from the tool start, a line is deliverable while the pre-tool audio is finished, Presence off
 * stays silent, post-tool text ends the window, and the late rule belongs to the current window.
 */
class ToolGapPresenceTest {

    private val t0 = 100_000L
    private val conversational = PresenceCadence.Density.CONVERSATIONAL

    @Test
    fun a_function_call_after_pre_tool_text_rearms_the_window_for_a_25s_wait() {
        val gap = ToolGap()
        gap.newTurn()
        assertFalse(gap.text())                       // pre-tool text arrives
        val toolStart = t0 + 1_000L
        assertEquals(toolStart, gap.toolCall(toolStart))
        assertTrue(gap.isOpen())

        // First line is due at LAG_AFTER_MS from the tool start (4 s), then the next interval.
        val run = PresenceCadence.Run.rearm(toolStart, linesSaid = 0)
        assertFalse(PresenceCadence.shouldSpeak(toolStart + ErFillers.LAG_AFTER_MS - 1, run, conversational))
        assertTrue(PresenceCadence.shouldSpeak(toolStart + ErFillers.LAG_AFTER_MS, run, conversational))
        val afterLag = run.said(toolStart + ErFillers.LAG_AFTER_MS)
        assertFalse(PresenceCadence.shouldSpeak(
            toolStart + ErFillers.LAG_AFTER_MS + conversational.intervalMs - 1, afterLag, conversational))
        assertTrue(PresenceCadence.shouldSpeak(
            toolStart + ErFillers.LAG_AFTER_MS + conversational.intervalMs, afterLag, conversational))

        // The gap line is deliverable during the wait while the pre-tool audio is done.
        assertTrue(gap.deliveryAllowed(
            presenceOn = true, voiceOn = true, turnLive = true,
            cancelled = false, approvalWaiting = false, replyBusy = false))

        // Post-tool text is the reply again: the gap closes and Presence is no longer allowed.
        assertTrue(gap.text())
        assertFalse(gap.isOpen())
        assertFalse(gap.deliveryAllowed(
            presenceOn = true, voiceOn = true, turnLive = true,
            cancelled = false, approvalWaiting = false, replyBusy = false))
    }

    @Test
    fun presence_off_voice_off_cancel_and_approval_stay_silent() {
        val gap = ToolGap()
        gap.newTurn()
        gap.text()
        assertTrue(gap.toolCall(t0) > 0L)
        fun allowed(
            on: Boolean = true, voice: Boolean = true, live: Boolean = true,
            cancelled: Boolean = false, approval: Boolean = false, busy: Boolean = false,
        ) = gap.deliveryAllowed(on, voice, live, cancelled, approval, busy)

        assertTrue(allowed())
        assertFalse("erPresenceOn=false stays silent", allowed(on = false))
        assertFalse("voice off stays silent", allowed(voice = false))
        assertFalse("a cancelled turn stays silent", allowed(cancelled = true))
        assertFalse("an approval card owns the screen", allowed(approval = true))
        assertFalse("pre-tool reply audio still busy", allowed(busy = true))
        assertFalse("the turn must still be live", allowed(live = false))
    }

    @Test
    fun a_tool_before_text_or_a_consecutive_tool_call_does_not_open_a_new_window() {
        val noText = ToolGap()
        noText.newTurn()
        assertEquals("tool before any text leaves the turn window alone", 0L, noText.toolCall(t0))
        assertFalse(noText.isOpen())

        val gap = ToolGap()
        gap.newTurn()
        gap.text()
        val first = gap.toolCall(t0)
        assertTrue(first > 0L)
        assertEquals("a second tool call inside the same wait keeps the start", 0L, gap.toolCall(t0 + 5_000L))
        assertEquals(first, gap.startedAtMs())
    }

    @Test
    fun rearm_restarts_at_four_seconds_and_carries_the_turn_budget() {
        // Pre-tool window already spent 2 lines; the tool window's first line is still 4 s
        // from the tool start, not an interval after the old window's last line.
        val old = PresenceCadence.Run.start(t0).said(t0 + 4_000L).said(t0 + 22_000L)
        val toolStart = t0 + 30_000L
        val rearmed = PresenceCadence.Run.rearm(toolStart, old.linesSaid)
        assertEquals(2, rearmed.linesSaid)
        assertFalse(PresenceCadence.shouldSpeak(toolStart + 3_999L, rearmed, conversational))
        assertTrue(PresenceCadence.shouldSpeak(toolStart + 4_000L, rearmed, conversational))
        assertEquals(4_000L, rearmed.gap(toolStart + 4_000L))
    }

    @Test
    fun multiple_tool_calls_in_one_turn_cannot_produce_unbounded_chatter() {
        val gap = ToolGap()
        gap.newTurn()
        var spent = 0
        var run = PresenceCadence.Run.IDLE
        var start = t0
        repeat(12) { i ->
            gap.text()
            val opened = gap.toolCall(start + i * 100_000L)
            assertTrue(opened > 0L)
            if (spent < conversational.cap) {
                run = PresenceCadence.Run.rearm(opened, spent)
                var now = opened + ErFillers.LAG_AFTER_MS
                while (PresenceCadence.shouldSpeak(now, run, conversational)) {
                    run = run.said(now)
                    spent++
                    now += conversational.intervalMs
                }
            }
            assertTrue("post-tool text closes gap $i", gap.text())
        }
        assertEquals("total lines across all tool gaps are capped", conversational.cap, spent)
        // Once the budget is spent, even a fresh rearm is capped.
        val capped = PresenceCadence.Run.rearm(t0 + 5_000_000L, conversational.cap)
        assertTrue(PresenceCadence.capped(capped, conversational))
        assertFalse(PresenceCadence.shouldSpeak(t0 + 5_004_000L, capped, conversational))
    }

    @Test
    fun the_late_rule_uses_the_current_window_not_the_pre_tool_first_text() {
        val anchor = WorkingRender.TextAnchor()

        // Ordinary turn: the first reply text lands, so a later working aside is late.
        anchor.reset()
        anchor.textLanded(t0 + 5_000L)
        assertTrue(anchor.late(t0 + 5_001L))
        assertTrue("the boundary itself is late too", anchor.late(t0 + 5_000L))

        // Tool gap opens after pre-tool text: the pre-tool text no longer rejects its line.
        anchor.reset()
        assertFalse("a line for the new tool window is not late", anchor.late(t0 + 25_000L))

        // Post-tool reply text lands: any line after the actual reply text is late again.
        anchor.textLanded(t0 + 27_300L)
        assertFalse(anchor.late(t0 + 27_299L))
        assertTrue(anchor.late(t0 + 27_300L))
        assertTrue(anchor.late(t0 + 27_301L))

        // A run with no reply text is never late for this reason.
        anchor.reset()
        assertFalse(anchor.late(t0 + 30_000L))
    }

    @Test
    fun the_controller_and_presence_are_wired_to_the_pure_rules() {
        val vc = File("src/main/java/com/hermesvox/VoiceController.kt").readText()
        val presence = File("src/main/java/com/hermesvox/ErPresence.kt").readText()
        assertTrue(vc.contains("streamBoundary(gen)"))
        assertTrue(vc.contains("erPresence.onToolGap(gapStart)"))
        assertTrue(vc.contains("erPresence.endToolGap(\"reply\")"))
        assertTrue(vc.contains("workingAnchor.late(now)"))
        assertTrue(presence.contains("PresenceCadence.Run.rearm(nowMs, turnLinesUsed)"))
        assertTrue(presence.contains("turnLinesUsed = next.linesSaid"))
        assertTrue(presence.contains("if (allowed) synchronized(cadenceLock)"))
    }
}
