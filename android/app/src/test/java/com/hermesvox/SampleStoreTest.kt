package com.hermesvox

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
