package com.hermesvox.avatar

import com.hermesvox.AvatarView
import com.hermesvox.avatar.objects.ObjectShelf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** What every avatar has to hold to, including the ones that are not written yet. */
class AvatarFormsTest {
    private val shelf = ObjectShelf(Particle(), Scene())

    @Test fun everyFormIsWellMade() {
        for (f in AvatarForms.ALL) assertEquals("${f.id}: ${problems(f)}", emptyList<String>(), problems(f))
        assertEquals("two forms share an id", AvatarForms.ALL.size, AvatarForms.ALL.map { it.id }.toSet().size)
    }

    @Test fun anUnknownAvatarFallsBackAndTheNonAvatarsAreNotForms() {
        assertEquals(AvatarForms.DEFAULT, AvatarForms.known("gone"))
        assertEquals(AvatarForms.DEFAULT, AvatarForms.known(null))
        assertNull(AvatarForms.of(AvatarForms.SHAPES))
        assertNull(AvatarForms.of(AvatarForms.NOTHING))
    }

    /** No particle may be lost or blow up, whatever the avatar does and with whichever object. */
    @Test fun everyFormSurvivesEveryMoodAndObject() {
        for (form in AvatarForms.ALL) for (style in listOf(WorkStyle.BECOME, WorkStyle.PLAY)) {
            val e = AvatarEngine(form = form)
            e.settings = AvatarSettings(work = style, detail = 0.3f)
            for (m in Mood.values()) if (m != Mood.WORK) { e.set(m, null); run(e, 20, "${form.id} $m") }
            for (o in shelf.all) { e.set(Mood.WORK, o.id); run(e, 24, "${form.id} $style ${o.id}") }
        }
    }

    private fun run(e: AvatarEngine, frames: Int, what: String) {
        repeat(frames) { e.step(0.05, 0.6) }
        assertTrue("$what draws nothing", e.drawn > 0)
        for (i in 0 until e.drawn * AvatarEngine.STRIDE) assertTrue("$what: value $i is ${e.out[i]}", e.out[i].isFinite())
    }

    @Test fun theClassicShapesAreAllStillThere() {
        for (t in AvatarView.SHAPE_TOKENS) assertTrue("$t has no object", shelf.has(AvatarCast.objectForShape(t)))
    }

    @Test fun everyToolTheAppKnowsHasItsObject() {
        val named = Regex("^\\s+\"([a-z_]+)\" to Verb\\(", RegexOption.MULTILINE)
            .findAll(File("src/main/java/com/hermesvox/Operations.kt").readText()).map { it.groupValues[1] }.toList()
        assertTrue(named.size > 20)
        for (t in named) {
            if (AvatarCast.isHandOff(t)) continue
            val o = AvatarCast.objectFor(t)
            assertTrue("$t -> $o is not on the shelf", shelf.has(o))
            assertTrue("$t has no object of its own", o != AvatarCast.PLAIN)
        }
    }

    @Test fun anUnknownToolGetsWhatItsNameSuggests() {
        assertEquals("cloud", AvatarCast.objectFor("get_weather"))
        assertEquals("calendar", AvatarCast.objectFor("google_calendar_list"))
        assertEquals(AvatarCast.PLAIN, AvatarCast.objectFor("alpha_beta"))
        assertEquals(AvatarCast.PLAIN, AvatarCast.objectFor(null))
        for (o in listOf(AvatarCast.PLAIN, AvatarCast.WAITING)) assertTrue(shelf.has(o))
        val src = File("src/main/java/com/hermesvox/avatar/AvatarCast.kt").readText().substringBefore("val SHAPES")
        for (m in Regex("\" to \"([a-z]+)\"").findAll(src)) assertTrue("${m.groupValues[1]} is not on the shelf", shelf.has(m.groupValues[1]))
    }

    /** "Decides by itself" is the object for a short job, and plays beside it once the job runs long. */
    @Test fun decidingByItselfBecomesFirstAndPlaysLater() {
        fun at(style: WorkStyle): AvatarEngine = AvatarEngine(form = Axolotl).apply {
            settings = AvatarSettings(work = style, after = 10f)
            step(0.05, 0.6)   // the first frame goes straight to its end state
            set(Mood.WORK, "globe")
        }
        val auto = at(WorkStyle.AUTO)
        val become = at(WorkStyle.BECOME)
        fun same() = (0 until auto.drawn * AvatarEngine.STRIDE).all { auto.out[it] == become.out[it] }
        repeat(180) { auto.step(0.05, 0.6); become.step(0.05, 0.6) }   // 9 s
        assertTrue("it should still be the object", same())
        repeat(100) { auto.step(0.05, 0.6); become.step(0.05, 0.6) }   // 14 s
        assertTrue("it should have come back to play", !same())
    }

    /** What is wrong with a form, in words its author can act on. Empty when it is sound. */
    private fun problems(f: AvatarForm): List<String> {
        val out = ArrayList<String>()
        if (!Regex("[a-z][a-z0-9_]*").matches(f.id)) out += "id '${f.id}' must be lower-case letters, digits and underscores"
        if (f.id == AvatarForms.SHAPES || f.id == AvatarForms.NOTHING) out += "id '${f.id}' is taken"
        if (f.curves.isEmpty() || f.curves[0] < 14) out += "curve 0, the spine, needs at least 14 points"
        if (f.curves.any { it < 2 }) out += "every curve needs at least 2 points"
        if (f.curves.size > 127) out += "at most 127 curves"
        if (f.curves.isNotEmpty() && f.tail !in 0 until f.curves[0]) out += "tail must be a point of the spine"
        return out
    }
}
