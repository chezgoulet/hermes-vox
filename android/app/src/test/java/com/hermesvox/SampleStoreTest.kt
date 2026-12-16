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
