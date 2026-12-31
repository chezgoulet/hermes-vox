package com.hermesvox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #228 / #229, proven off-device: the switches' gates, the capture cadence and the wiring of
 * the semantic endpointer to the live partials. The loop that uses them needs an AudioRecord;
 * everything decided here is pure.
 */
class ContinuousCaptureTest {

    // ---- #228: the switch -------------------------------------------------------------

    @Test fun continuousCaptureNeedsBothTheSwitchAndALiveStream() {
        // Off by default: a call with the switch off is the call it always was.
        assertFalse(ContinuousCapture.active(switchOn = false, hasLiveStream = true))
        // On, but the recogniser is a whole-clip leg: there is no stream to keep open, and
        // pretending otherwise would run the loop at a cadence nothing can answer.
        assertFalse(ContinuousCapture.active(switchOn = true, hasLiveStream = false))
        assertTrue(ContinuousCapture.active(switchOn = true, hasLiveStream = true))
    }

    @Test fun cadenceIsTheSwitch() {
        assertEquals(100L, ContinuousCapture.cadenceMs(continuous = true))
        assertEquals(900L, ContinuousCapture.cadenceMs(continuous = false))
        // The two cadences are the numbers the issues name, not round-number guesses:
        // #229's partials are ~100 ms, and 900 ms is the shipped legacy worker's period.
        assertEquals(ContinuousCapture.PARTIAL_MS, ContinuousCapture.cadenceMs(true))
        assertEquals(ContinuousCapture.LEGACY_PARTIAL_MS, ContinuousCapture.cadenceMs(false))
    }

    // ---- #228: the cadence itself -----------------------------------------------------

    @Test fun partialCadenceTicksEveryIntervalAndDoesNotDrift() {
        val c = PartialCadence(100L, startMs = 0L)
        assertFalse(c.due(99L))          // one tick short
        assertTrue(c.due(100L))
        assertFalse(c.due(150L))         // the same tick
        assertTrue(c.due(200L))
        // A decode that overran must not let the next tick fire immediately after it: the
        // clock restarts at the tick that was GRANTED.
        assertTrue(c.due(1_000L))
        assertFalse(c.due(1_050L))
        assertTrue(c.due(1_100L))
    }

    @Test fun theLegacyCadenceIsOnePartialInFourTicks() {
        val c = PartialCadence(ContinuousCapture.LEGACY_PARTIAL_MS, startMs = 0L)
        var granted = 0
        for (t in 100L..800L step 100L) if (c.due(t)) granted++
        assertEquals(0, granted)
        assertTrue(c.due(900L))
        assertEquals(1, granted + 1)
    }

    @Test fun aSegmentStartsOnItsOwnClock() {
        // The tick clock starts at the segment's open, so an utterance that has just begun is
        // fed one cadence later, not immediately (there is nothing to decode yet).
        val c = PartialCadence(100L, startMs = 5_000L)
        assertFalse(c.due(5_050L))
        assertTrue(c.due(5_100L))
        c.reset(7_000L)
        assertFalse(c.due(7_050L))
        assertTrue(c.due(7_100L))
    }

    // ---- #229: the switch is downstream of #228 ---------------------------------------

    @Test fun semanticEndpointingOnlyEngagesOnFreshPartials() {
        assertFalse(ContinuousCapture.semanticReady(semanticSwitchOn = true, continuous = false))
        assertFalse(ContinuousCapture.semanticReady(semanticSwitchOn = false, continuous = true))
        assertTrue(ContinuousCapture.semanticReady(semanticSwitchOn = true, continuous = true))
    }

    // ---- #229: the wiring -------------------------------------------------------------

    private val E = SemanticEndpoint.Eagerness.BALANCED

    @Test fun stabilityIsTheClockTheEndpointerCannotKeepItself() {
        val w = EndpointWatch(E)
        assertEquals(0L, w.stableMs(1_000L))      // nothing heard yet
        w.onSpeech(1_000L)
        w.onPartial("what time is it", 1_100L)
        assertEquals(200L, w.stableMs(1_300L))
        // The recogniser re-sending the same hypothesis is not a revision.
        w.onPartial("what time is it", 1_300L)
        assertEquals(200L, w.stableMs(1_300L))
        // A revision restarts the clock — the corpus' "…nor" → "…northern".
        w.onPartial("what time is it in oslo", 1_400L)
        assertEquals(100L, w.stableMs(1_500L))
    }

    @Test fun aFinishedSentenceCommitsBeforeTheFixedPause() {
        val w = EndpointWatch(E)
        w.onSpeech(1_000L)
        w.onPartial("what time is it", 1_100L)
        // 400 ms of silence at this tick: the words are finished but have only held for
        // 200 ms, and BALANCED wants 300 — an unrevised-looking partial is not yet a promise.
        assertEquals(SemanticEndpoint.Verdict.CONTINUE, w.verdict(350L, 1_300L))
        // Once the hypothesis has held, 400 ms of silence is plenty (the fixed pause is 800).
        assertEquals(SemanticEndpoint.Verdict.FINAL, w.verdict(400L, 1_450L))
    }

    @Test fun aTrailingWordKeepsTheTurnOpen() {
        val w = EndpointWatch(E)
        w.onSpeech(1_000L)
        w.onPartial("i need to check the", 1_200L)   // "the" cannot end a sentence
        // The same 400 ms that committed above is only a hint here.
        assertEquals(SemanticEndpoint.Verdict.CONTINUE, w.verdict(400L, 1_700L))
        assertEquals(SemanticEndpoint.Verdict.PROVISIONAL, w.verdict(1_500L, 2_700L))
        // A dangling word does not hold the turn past the ceiling.
        assertEquals(SemanticEndpoint.Verdict.FINAL, w.verdict(2_200L, 3_400L))
    }

    @Test fun aPartialStillBeingRevisedIsNotEvidenceOfFinishing() {
        val w = EndpointWatch(E)
        w.onSpeech(1_000L)
        w.onPartial("open the", 1_000L)
        w.onPartial("open the settings", 1_900L)     // revised 0 ms before this tick
        // A finished-looking sentence that changed a moment ago waits: the endpointer needs
        // the words to have held still, not merely to read as complete.
        assertEquals(SemanticEndpoint.Verdict.PROVISIONAL, w.verdict(900L, 1_900L))
        // Give it the stability BALANCED asks for and the same pause commits.
        assertEquals(SemanticEndpoint.Verdict.FINAL, w.verdict(900L, 2_200L))
    }

    @Test fun theCeilingEndsATurnWhateverTheWordsSay() {
        val w = EndpointWatch(E)
        w.onSpeech(1_000L)                       // speech detected, no partial at all
        assertEquals(SemanticEndpoint.Verdict.FINAL, w.verdict(E.ceilingMs, 1_000L + E.ceilingMs))
    }

    @Test fun withNothingRecognisedTheUnfinishedTimeoutEndsTheTurn() {
        val w = EndpointWatch(E)
        w.onSpeech(1_000L)
        // A turn nobody could recognise still ends: it is silence, so it takes the long
        // timeout rather than the short one a finished sentence earns.
        assertEquals(SemanticEndpoint.Verdict.CONTINUE, w.verdict(700L, 2_000L))
        assertEquals(SemanticEndpoint.Verdict.FINAL, w.verdict(E.unfinishedMs, 2_600L))
    }

    @Test fun anUnfinishedSegmentDoesNotLeakIntoTheNextTurn() {
        val w = EndpointWatch(E)
        w.onSpeech(1_000L)
        w.onPartial("what time is it", 1_100L)
        w.reset()
        assertEquals(0L, w.stableMs(5_000L))
        assertEquals("", w.text())
        // The next turn hears speech again, and its own first partial opens the clock.
        w.onSpeech(5_000L)
        w.onPartial("and the weather", 5_200L)
        assertEquals(200L, w.stableMs(5_400L))
    }

    @Test fun everyEagernessPresetIsReachableByItsKey() {
        for (e in SemanticEndpoint.Eagerness.values())
            assertEquals(e, SemanticEndpoint.Eagerness.of(e.key))
        // The shipping default, and what an unreadable pref falls back to.
        assertEquals(SemanticEndpoint.Eagerness.BALANCED, SemanticEndpoint.Eagerness.of(null))
        assertEquals(SemanticEndpoint.Eagerness.BALANCED, SemanticEndpoint.Eagerness.of("nonsense"))
    }

    // ---- #228: one mic session across the call -----------------------------------------

    @Test fun continuousCaptureStartsTheRecorderOnceAndLeavesItRunningAcrossTurns() {
        val s = MicSession(42)
        // First segment of the call: open the recorder.
        assertEquals("open", s.startReason(continuous = true, recording = false))
        s.onStart("open")
        assertEquals(1, s.starts)
        // Every later turn sees the recorder still recording: nothing to do.
        assertNull(s.startReason(continuous = true, recording = true))
        assertNull(s.startReason(continuous = true, recording = true))
        assertEquals(1, s.starts)
        // Only a deliberate focus-loss stop re-acquires the same recording session.
        s.onStop("focus-loss")
        assertEquals("reacquire", s.startReason(continuous = true, recording = false))
        s.onStart("reacquire")
        assertEquals(2, s.starts)
        assertEquals(1, s.stops)
        assertTrue(s.summary(), s.summary().contains("session=42"))
        assertTrue(s.summary(), s.summary().contains("stops=1"))
    }

    @Test fun withoutContinuousCaptureTheRecorderStillStartsPerTurn() {
        val s = MicSession(7)
        assertEquals("open", s.startReason(continuous = false, recording = false))
        s.onStart("open")
        s.onStop("turn-end")
        assertEquals("turn", s.startReason(continuous = false, recording = false))
        s.onStart("turn")
        assertEquals(2, s.starts)
        assertEquals(1, s.stops)
    }

    // ---- #229 A′: provisional snapshot -----------------------------------------------

    @Test fun aProvisionalSnapshotIsDiscardedOnResumedSpeechAndFinalCommitsFullTextOnce() {
        val p = ProvisionalEndpoint()
        val commits = mutableListOf<ProvisionalEndpoint.Commit>()
        // Segment 7 hits PROVISIONAL after "bonjour": snapshot fields are all captured.
        val s = p.onProvisional(
            segId = 7, audioEndSample = 16_000, text = "bonjour",
            silenceMs = 350, stableMs = 300)
        assertEquals(ProvisionalEndpoint.Snapshot(7, 16_000, "bonjour", 350, 300), s)
        // A second PROVISIONAL tick does not start another decode for the same snapshot.
        assertNull(p.onProvisional(7, 16_320, "bonjour", 450, 400))
        // The tail decode on the copy finishes early:
        assertTrue(p.onDecoded(7, 16_000, "bonjour", tookMs = 80))
        assertEquals("bonjour", p.decoded(7))
        // The caller resumes speaking — the snapshot and its decoded text are discarded.
        assertTrue(p.onResumedSpeech(7))
        assertNull(p.decoded(7))
        // FINAL arrives with no surviving snapshot; the ordinary full decode supplies the
        // complete utterance text ("bonjour" was only the first half).
        val cached = p.resolveFinal(7, 100L)
        assertNull("a discarded snapshot must never be used", cached)
        val commit = p.commit(7, "bonjour, je voudrais un café")
        assertNotNull(commit)
        commits += commit!!
        // A late decode of the discarded snapshot is refused, and a second commit is refused.
        assertFalse(p.onDecoded(7, 16_000, "bonjour", tookMs = 200))
        assertNull(p.commit(7, "bonjour"))
        assertEquals(1, commits.size)
        assertEquals(7L, commits.single().segId)
        assertEquals("bonjour, je voudrais un café", commits.single().text)
    }

    @Test fun aSnapshotReadyAtFinalIsUsedUnderTheSameSegIdAndCommitsOnce() {
        val p = ProvisionalEndpoint()
        val s = p.onProvisional(11, 32_000, "où est la gare", 300, 300)!!
        assertEquals(11L, s.segId)
        assertTrue(p.onDecoded(11, 32_000, "où est la gare", tookMs = 120))
        // FINAL consumes the snapshot's decoded copy and commits it under the same segId.
        assertEquals("où est la gare", p.resolveFinal(11, 1_000L))
        assertEquals(120L, p.decodeMs(11))
        val commit = p.commit(11, "où est la gare")
        assertNotNull(commit)
        assertEquals(11L, commit!!.segId)
        assertEquals("où est la gare", commit.text)
        assertNull("one commit per segId", p.commit(11, "où est la gare"))
        // A committed segment cannot be reopened by a late PROVISIONAL.
        assertNull(p.onProvisional(11, 33_000, "où est la gare", 400, 400))
    }

    @Test fun aResumedSpeechThenNewProvisionalRefusesTheOldDecodeByAudioEnd() {
        val p = ProvisionalEndpoint()
        val first = p.onProvisional(9, 16_000, "je voudrais", 300, 300)!!
        assertTrue(p.onResumedSpeech(9))
        val second = p.onProvisional(9, 48_000, "je voudrais un café", 300, 300)!!
        assertEquals(16_000, first.audioEndSample)
        assertEquals(48_000, second.audioEndSample)
        // The late result from the first copy carries the old audio-end sample: refused.
        assertFalse(p.onDecoded(9, 16_000, "je voudrais", tookMs = 90))
        assertTrue(p.onDecoded(9, 48_000, "je voudrais un café", tookMs = 140))
        assertEquals("je voudrais un café", p.resolveFinal(9, 100L))
    }

    @Test fun aMutedResumeInsideTheBackchannelWindowStillDiscardsTheSnapshot() {
        // Regression: the silence clock mutes during a backchannel acknowledgement, but the
        // snapshot is about audio content. The capture loop must discard it on ANY spoke.
        val ledger = Backchannel.Ledger()
        val fireAt = 9_000L
        assertTrue(Backchannel.tryFire(
            Backchannel.Moment(fireAt, 1_000L, 300L, 800L, "and then we went over to the", null, false),
            Backchannel.Rate.SPARSE, ledger))
        val resumeAt = fireAt + 100L
        assertTrue("resumed frame is inside the backchannel mute window", Backchannel.vadMuted(resumeAt, ledger))
        val p = ProvisionalEndpoint()
        assertNotNull(p.onProvisional(21, 16_000, "je voudrais", 350, 300))
        assertTrue(p.onDecoded(21, 16_000, "je voudrais", tookMs = 80))
        // VoiceController's per-read wiring: spoke=true, with the VAD mute window active.
        assertTrue(p.onSpeechFrame(spoke = true, segId = 21))
        assertNull(p.snapshot(21))
        assertNull(p.decoded(21))
        // FINAL at the later speech end must not consume the discarded snapshot.
        assertNull(p.resolveFinalFor(21, lastSpeechEnd = 32_000, timeoutMs = 100L))
        val commit = p.commit(21, "je voudrais un café, s'il vous plaît")
        assertNotNull(commit)
        assertEquals("je voudrais un café, s'il vous plaît", commit!!.text)
        assertFalse("a late decode of the discarded snapshot is refused", p.onDecoded(21, 16_000, "je voudrais", 200L))
        assertNull("one commit per segId", p.commit(21, "je voudrais"))
    }

    @Test fun finalRefusesASnapshotWhenSpeechMovedPastItsAudioEnd() {
        val p = ProvisionalEndpoint()
        assertNotNull(p.onProvisional(22, 16_000, "bonjour", 350, 300))
        assertTrue(p.onDecoded(22, 16_000, "bonjour", tookMs = 80))
        // Defense in depth even if the discard wiring were missed: speech after audioEnd wins.
        assertNull(p.resolveFinalFor(22, lastSpeechEnd = 16_032, timeoutMs = 100L))
        assertNull(p.decoded(22))
        val commit = p.commit(22, "bonjour, je voudrais un café")
        assertNotNull(commit)
        assertEquals("bonjour, je voudrais un café", commit!!.text)
    }

    @Test fun theCopyDecodeIsBoundedAndSerialized() {
        assertTrue(ProvisionalEndpoint.withinCopyBudget(64_000, 16_000))   // exactly 4 s
        assertFalse(ProvisionalEndpoint.withinCopyBudget(64_001, 16_000))  // longer: ordinary path
        assertFalse(ProvisionalEndpoint.withinCopyBudget(16_000, 0))
        val p = ProvisionalEndpoint()
        assertNotNull(p.onProvisional(30, 16_000, "je voudrais", 300, 300))
        assertTrue(p.beginCopyDecode(30))
        assertFalse("only one copy decode in flight", p.beginCopyDecode(30))
        // Resumed speech frees the snapshot for a new one, but the old decode still owns the
        // single slot until its worker finishes — no queued full-copy decodes.
        assertTrue(p.onResumedSpeech(30))
        assertNotNull(p.onProvisional(30, 32_000, "je voudrais un café", 300, 300))
        assertFalse(p.beginCopyDecode(30))
        p.endCopyDecode()
        assertTrue(p.beginCopyDecode(30))
        assertTrue(p.onDecoded(30, 32_000, "je voudrais un café", tookMs = 100))
        p.endCopyDecode()
        assertEquals("je voudrais un café", p.resolveFinalFor(30, 32_000, 100L))
    }

    @Test fun voiceControllerWiresTheMutedResumeDiscardAndSuccessfulStops() {
        val vc = java.io.File("src/main/java/com/hermesvox/VoiceController.kt").readText()
        assertTrue("discard is driven by spoke alone, never gated on !ackMuted",
            vc.contains("if (semantic != null && provisional.onSpeechFrame(spoke, segId))"))
        assertTrue("FINAL validates the snapshot against lastSpeechEnd",
            vc.contains("provisional.resolveFinalFor(segId, lastSpeechEnd, 2_000L)"))
        assertTrue("copy decode is bounded to short segments",
            vc.contains("ProvisionalEndpoint.withinCopyBudget(seg.size, sr)"))
        assertTrue("copy decode is single-flight",
            vc.contains("if (!provisional.beginCopyDecode(segId))"))
        assertTrue("MicSession counts only a recorder that was actually recording",
            vc.contains("if (r.recordingState != AudioRecord.RECORDSTATE_RECORDING)"))
    }
}
