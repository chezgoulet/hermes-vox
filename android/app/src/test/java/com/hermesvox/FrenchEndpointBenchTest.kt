package com.hermesvox

import com.hermesvox.core.JArr
import com.hermesvox.core.JNum
import com.hermesvox.core.JObj
import com.hermesvox.core.JStr
import com.hermesvox.core.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * #229's French/Unicode bench. The English [EndpointBenchTest] corpus is read English speech;
 * this fixture replays constructed 100 ms traces with French accents, a typographic apostrophe
 * and a resumed-speech pause. It is a regression fixture, not recorded audio-derived traces
 * (the repository has no French audio corpus), so its numbers show that the endpointer does
 * not crash or commit on French closed-class endings — not that it is a French field result.
 */
class FrenchEndpointBenchTest {

    private class Clip(val id: String, val category: String, val speech: List<Boolean>, val partial: List<String>)

    private val clips: List<Clip> by lazy {
        val root = Json.parse(File("src/test/resources/endpointbench/french_traces.json").readText()) as JObj
        (root["clips"] as JArr).items.map { n ->
            val o = n as JObj
            val fr = (o["frames"] as JArr).items.map { it as JObj }
            Clip((o["id"] as JStr).value, (o["category"] as JStr).value,
                fr.map { ((it["s"] as JNum).raw.toInt()) == 1 }, fr.map { (it["p"] as JStr).value })
        }
    }

    private class Result(val falseEndpoints: Int, val latenciesMs: List<Long>, val missed: Int)

    private fun run(decide: (silenceMs: Long, partial: String, stableMs: Long) -> Boolean): Result {
        var falses = 0; var missed = 0
        val lat = ArrayList<Long>()
        for (c in clips) {
            val lastSpeech = c.speech.indexOfLast { it }
            if (lastSpeech < 0) continue
            var seen = false; var silence = 0L; var committed = false; var stable = 0L
            for (i in c.speech.indices) {
                if (c.speech[i]) { seen = true; silence = 0 } else if (seen) silence += 100
                stable = if (i > 0 && c.partial[i] == c.partial[i - 1]) stable + 100 else 0
                if (seen && !c.speech[i] && decide(silence, c.partial[i], stable)) {
                    if (i < lastSpeech) falses++ else lat += (i - lastSpeech) * 100L
                    committed = true
                    if (i < lastSpeech) { seen = false; silence = 0; committed = false; continue }
                    break
                }
            }
            if (!committed) missed++
        }
        return Result(falses, lat.sorted(), missed)
    }

    private fun median(l: List<Long>) = if (l.isEmpty()) -1 else l[l.size / 2]

    private val baseline by lazy { run { s, _, _ -> s > 800 } }
    private val balanced by lazy {
        run { s, p, st -> SemanticEndpoint.decide(s, p, st, SemanticEndpoint.Eagerness.BALANCED) == SemanticEndpoint.Verdict.FINAL }
    }

    @Test fun theFrenchBenchHasUnicodeAndAResumedSpeechClip() {
        assertTrue(clips.size >= 5)
        assertTrue(clips.any { c -> c.partial.any { it.any { ch -> ch.code > 127 } } })
        assertTrue(clips.any { c -> c.partial.any { it.contains('’') } })
        assertTrue(clips.any { it.id == "fr_pause_resumed" })
    }

    @Test fun unicodeWordsKeepTheirAccentsAndFrenchDanglingWordsWait() {
        assertEquals(listOf("où", "est", "la", "gare"), SemanticEndpoint.words("Où est la gare ?"))
        assertEquals(listOf("c'est", "l'été"), SemanticEndpoint.words("c’est l’été"))
        assertTrue(SemanticEndpoint.finished("où est la gare"))
        assertTrue(SemanticEndpoint.finished("bonjour, je voudrais un café"))
        assertFalse(SemanticEndpoint.finished("je voudrais"))
        assertFalse(SemanticEndpoint.finished("je vais à la"))
        assertFalse(SemanticEndpoint.finished("je pense que"))
        // Balanced does not commit a French dangling ending at the short finished pause.
        val e = SemanticEndpoint.Eagerness.BALANCED
        assertEquals(SemanticEndpoint.Verdict.CONTINUE,
            SemanticEndpoint.decide(600, "je vais à la", 600, e))
        assertEquals(SemanticEndpoint.Verdict.FINAL,
            SemanticEndpoint.decide(e.unfinishedMs, "je vais à la", e.unfinishedMs, e))
    }

    @Test fun theFrenchBenchDoesNotCommitEarlyOnResumedSpeechAndKeepsTheFullUtterance() {
        println("french endpoint bench: baseline false=${baseline.falseEndpoints} medianMs=${median(baseline.latenciesMs)} missed=${baseline.missed}")
        println("french endpoint bench: balanced false=${balanced.falseEndpoints} medianMs=${median(balanced.latenciesMs)} missed=${balanced.missed}")
        for (e in SemanticEndpoint.Eagerness.values()) {
            val r = run { s, p, st -> SemanticEndpoint.decide(s, p, st, e) == SemanticEndpoint.Verdict.FINAL }
            println("french endpoint bench: ${e.key.padEnd(9)} false=${r.falseEndpoints} medianMs=${median(r.latenciesMs)} missed=${r.missed}")
        }
        assertTrue("fixed 800 ms cuts the resumed French pause", baseline.falseEndpoints >= 1)
        assertEquals("balanced must not cut the resumed French pause", 0, balanced.falseEndpoints)
        assertTrue("balanced missed a turn", balanced.missed == 0)
        assertTrue("balanced median ${median(balanced.latenciesMs)} >= baseline ${median(baseline.latenciesMs)}",
            median(balanced.latenciesMs) < median(baseline.latenciesMs))
        // The full final partial of the resumed clip is kept intact (accents and apostrophe).
        val resumed = clips.first { it.id == "fr_pause_resumed" }
        assertEquals("je voudrais un café s'il vous plaît", resumed.partial.last())
    }
}
