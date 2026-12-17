package com.hermesvox

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * G0.3 (#596/D54): the success sampler keeps ten local samples and evicts the eleventh.
 * Pure JVM — the file rotation is exercised in a temp directory; no upload or share path exists.
 */
class SampleStoreTest {

    private fun dir(): File = Files.createTempDirectory("vox-samples").toFile()

    private fun content(n: Int): String =
        SampleStore.body(SampleStore.Call("0.9.1.4", "off", n.toLong(), "stream-done"), "turn $n\n")

    @Test fun every_fifth_call_and_first_after_install_or_upgrade() {
        assertTrue("first call after install", SampleStore.eligible(1, null, "0.9.1.4"))
        assertTrue("first call after upgrade", SampleStore.eligible(2, "0.9.1.3", "0.9.1.4"))
        assertFalse("second call on the same build", SampleStore.eligible(2, "0.9.1.4", "0.9.1.4"))
        assertTrue("fifth call", SampleStore.eligible(5, "0.9.1.4", "0.9.1.4"))
        assertTrue("tenth call", SampleStore.eligible(10, "0.9.1.4", "0.9.1.4"))
        assertFalse("eleventh call", SampleStore.eligible(11, "0.9.1.4", "0.9.1.4"))
    }

    @Test fun a_stop_with_no_started_call_neither_counts_nor_consumes_the_first_slot() {
        // Fresh install: no calls recorded, no build stamped yet.
        val fresh = SampleStore.Counter(calls = 0, lastBuild = null)
        // A stop with no started call (readiness refusal / onStop without a call) is not a
        // call: the counter and build stay untouched and nothing would be written.
        val stopped = SampleStore.decide(fresh, "0.9.1.4", started = false)
        assertEquals(fresh, stopped.counter)
        assertFalse(stopped.sampled)
        // The first real call still owns the first-after-install slot.
        val first = SampleStore.decide(stopped.counter, "0.9.1.4", started = true)
        assertEquals(SampleStore.Counter(1, "0.9.1.4"), first.counter)
        assertTrue("first started call after install is sampled", first.sampled)
        // And a non-started stop after a real call does not advance the fifth-call cadence.
        val three = SampleStore.Counter(calls = 3, lastBuild = "0.9.1.4")
        val ignored = SampleStore.decide(three, "0.9.1.4", started = false)
        assertEquals(three, ignored.counter)
        assertFalse(ignored.sampled)
        val fourth = SampleStore.decide(ignored.counter, "0.9.1.4", started = true)
        assertFalse(fourth.sampled)
        val fifth = SampleStore.decide(fourth.counter, "0.9.1.4", started = true)
        assertTrue(fifth.sampled)
    }

    @Test fun a_second_route_change_while_the_replacement_warms_writes_once_at_the_terminal_end() {
        // Line A is the live call, then a route change replaces it (REPLACED): never a write.
        val lineA = SampleStore.Line<String>().startListening()
        val (afterA, writeA) = lineA.stop(SampleStore.StopSignal.REPLACED) { "snapshot-A" }
        assertNull("a route rebuild does not write mid-call", writeA)
        assertEquals("snapshot-A", afterA.carried)

        // Replacement B is still warming when a SECOND route change replaces it too: it never
        // started, so it must pass A's carried snapshot through and write nothing.
        val lineB = SampleStore.Line<String>(carried = afterA.carried)
        assertFalse("B never opened the listening loop", lineB.started)
        val (afterB, writeB) = lineB.stop(SampleStore.StopSignal.REPLACED) { "snapshot-B" }
        assertNull("a second rebuild during warm-wait does not write mid-call", writeB)
        assertEquals("the carried snapshot survives the warming replacement", "snapshot-A", afterB.carried)

        // Replacement C starts listening, superseding A's snapshot, and ends the call once.
        val lineC = SampleStore.Line<String>(carried = afterB.carried).startListening()
        assertNull("a started line owns the call's terminal sample", lineC.carried)
        val (afterC, writeC) = lineC.stop(SampleStore.StopSignal.ENDED) { "snapshot-C" }
        assertEquals("terminal end writes the one sample", "snapshot-C", writeC)
        assertNull("no carry is left after the end", afterC.carried)
        val (_, duplicate) = afterC.stop(SampleStore.StopSignal.ENDED) { "snapshot-again" }
        assertNull("a repeated terminal stop never writes a second sample", duplicate)

        // A single mid-call -> terminal sequence contributes exactly one call count.
        val writes = listOfNotNull(writeA, writeB, writeC)
        assertEquals(1, writes.size)
        var counter = SampleStore.Counter(0, null)
        for (w in writes) {
            assertTrue(w.isNotEmpty())
            counter = SampleStore.decide(counter, "0.9.1.4", started = true).counter
        }
        assertEquals(SampleStore.Counter(1, "0.9.1.4"), counter)
    }

    @Test fun replaced_then_ended_with_no_intervening_line_writes_the_carried_snapshot_once() {
        // The real route-rebuild window: A is REPLACED, its snapshot goes to the companion
        // carry, and the user hangs up before a replacement controller exists. There is no
        // Line object to receive ENDED, so the carried snapshot must be flushed directly.
        val (afterA, writeA) = SampleStore.Line<String>().startListening()
            .stop(SampleStore.StopSignal.REPLACED) { "snapshot-A" }
        assertNull("a route rebuild does not write mid-call", writeA)
        val (afterFlush, flushWrite) = SampleStore.endCarried(afterA.carried)
        assertEquals("the no-line ENDED writes the carried snapshot once", "snapshot-A", flushWrite)
        assertNull("the carry is cleared", afterFlush)

        // A repeated ENDED with no line writes nothing (exactly once).
        val (_, duplicate) = SampleStore.endCarried(afterFlush)
        assertNull("a repeated no-line ENDED never writes a second sample", duplicate)

        // After the flush, a later never-started line inherits no stale snapshot and counts
        // nothing; a no-line ENDED with no carry is likewise silent.
        val (_, abortedLine) = SampleStore.Line<String>(carried = afterFlush)
            .stop(SampleStore.StopSignal.ENDED) { "never-started" }
        assertNull("a later aborted line does not inherit a flushed snapshot", abortedLine)
        val (empty, nothing) = SampleStore.endCarried<String>(null)
        assertNull("a no-line end with no carry writes nothing", nothing)
        assertNull(empty)
    }

    @Test fun the_no_line_window_is_flushed_at_every_ended_teardown() {
        val main = File("src/main/java/com/hermesvox/MainActivity.kt").readText()
        val vc = File("src/main/java/com/hermesvox/VoiceController.kt").readText()
        // The helper stops a live line with ENDED, or flushes the companion carry when the
        // route-rebuild window has left liveController null.
        val helper = main.substringAfter("private fun endVoiceLine()")
            .substringBefore("\n        }\n")
        assertTrue(helper, helper.contains("c.stop(SampleStore.StopSignal.ENDED)"))
        assertTrue(helper, helper.contains("VoiceController.flushCarriedSample()"))
        assertTrue(helper, helper.indexOf("c != null") in 0 until helper.indexOf("VoiceController.flushCarriedSample()"))
        // All three ENDED teardowns — hang-up, conversation reset, activity stop — go through it.
        val endCall = main.substringAfter("private fun endCall()")
            .substringBefore("override fun onRequestPermissionsResult")
        assertTrue("endCall flushes the no-line window", endCall.contains("endVoiceLine()"))
        val reset = main.substringAfter("fun resetActiveConversation()").substringBefore("\n        }")
        assertTrue("resetActiveConversation flushes the no-line window", reset.contains("endVoiceLine()"))
        val onStop = main.substringAfter("override fun onStop()")
            .substringBefore("override fun onDestroy()")
        assertTrue("onStop flushes the no-line window", onStop.contains("endVoiceLine()"))
        // The companion flush decides and clears under sampleLock, then writes the snapshot.
        val flush = vc.substringAfter("fun flushCarriedSample()").substringBefore("\n        }\n")
        assertTrue(flush, flush.contains("synchronized(sampleLock)"))
        assertTrue(flush, flush.contains("SampleStore.endCarried(carriedSample)"))
        assertTrue(flush, flush.contains("carriedSample = next"))
        assertTrue(flush, flush.contains("if (toWrite != null) writeSample(toWrite)"))
    }

    @Test fun a_genuine_end_during_warm_wait_writes_the_carried_snapshot_and_an_aborted_line_counts_nothing() {
        // A live line is replaced, then the user hangs up while the replacement is warming:
        // the call did start in A, so its carried snapshot is written once at the genuine end.
        val (afterA, writeA) = SampleStore.Line<String>().startListening()
            .stop(SampleStore.StopSignal.REPLACED) { "snapshot-A" }
        assertNull(writeA)
        val (_, warmEnd) = SampleStore.Line<String>(carried = afterA.carried)
            .stop(SampleStore.StopSignal.ENDED) { "snapshot-B" }
        assertEquals("snapshot-A", warmEnd)

        // A fresh call aborted before start() ever opened listening has no sample and no carry.
        val (abortedState, aborted) = SampleStore.Line<String>()
            .stop(SampleStore.StopSignal.ENDED) { "never-started" }
        assertNull("a call aborted during warming does not count", aborted)
        assertNull(abortedState.carried)
    }

    @Test fun rotates_ten_and_evicts_the_eleventh() {
        val d = dir()
        for (n in 1..10) {
            val f = SampleStore.write(d, n.toLong(), content(n))
            assertNotNull("sample $n written", f)
        }
        assertEquals(10, SampleStore.files(d).size)
        val eleventh = SampleStore.write(d, 11L, content(11))
        assertNotNull(eleventh)
        val kept = SampleStore.files(d)
        assertEquals("ten kept, eleventh evicts the oldest", 10, kept.size)
        assertEquals(SampleStore.fileName(2), kept.first().name)
        assertEquals(SampleStore.fileName(11), kept.last().name)
        assertFalse(File(d, SampleStore.fileName(1)).exists())
        // The headers are the documented stamps; the body is bounded.
        val text = kept.last().readText()
        assertTrue(text, text.contains("build=0.9.1.4"))
        assertTrue(text, text.contains("gate=off"))
        assertTrue(text, text.contains("turns=11"))
        assertTrue(text, text.contains("outcome=stream-done"))
        val huge = SampleStore.body(SampleStore.Call("b", "on", 1, "ok"), "x".repeat(SampleStore.MAX_BYTES * 2))
        assertTrue(huge.length <= SampleStore.MAX_BYTES)
        assertTrue(huge.startsWith("build=b\ngate=on\nturns=1\noutcome=ok\n"))
    }
}
