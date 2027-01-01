package com.hermesvox.avatar

import com.hermesvox.avatar.AvatarDirector.Companion.GAP_MS
import com.hermesvox.avatar.AvatarDirector.Companion.SEEN_MS
import com.hermesvox.avatar.AvatarDirector.Companion.STALL_MS
import com.hermesvox.avatar.AvatarDirector.Scene
import com.hermesvox.MotionState
import org.junit.Assert.assertEquals
import org.junit.Test

class AvatarDirectorTest {
    private val rest = Scene(Mood.REST)
    private val think = Scene(Mood.THINK)
    private val globe = Scene(Mood.WORK, "globe")
    private val book = Scene(Mood.WORK, "book")

    private fun read(state: String, tool: String? = null, asking: Boolean = false, stall: Long = 0, before: Scene = rest) =
        AvatarDirector.read(state, tool, asking, stall, before)

    @Test fun theStateOfTheCallBecomesAMood() {
        assertEquals(Scene(Mood.LISTEN), read("listening"))
        assertEquals(Scene(Mood.SPEAK), read("speaking"))
        assertEquals(think, read("thinking"))
        assertEquals(globe, read("thinking", "web_search"))
        assertEquals(Scene(Mood.DONE), read("settle"))
        assertEquals(rest, read("idle"))
        assertEquals(rest, read("drift"))
    }

    /** Otherwise no job would ever run long enough to be played with. */
    @Test fun aSlowToolKeepsItsObject() {
        assertEquals("web_search", AvatarDirector.toolNow(MotionState.Motion.TOOL, true, "web_search"))
        assertEquals(globe, read("waiting", "web_search", stall = STALL_MS * 10, before = globe))
        assertEquals(null, AvatarDirector.toolNow(MotionState.Motion.TOOL_RESULT, true, "web_search"))
    }

    @Test fun aFinishedToolIsPutDown() {
        assertEquals("web_search", AvatarDirector.toolNow(MotionState.Motion.TOOL, false, "web_search"))
        assertEquals("web_search", AvatarDirector.toolNow(MotionState.Motion.TOOL_RESULT, false, "web_search"))
        assertEquals(null, AvatarDirector.toolNow(MotionState.Motion.THINKING, false, "web_search"))
    }

    @Test fun aQuestionForThePersonOutranksTheWork() =
        assertEquals(Scene(Mood.ASK), read("thinking", "terminal", asking = true))

    @Test fun workThatIsHandedOffShowsHelpers() = assertEquals(Scene(Mood.HELPERS), read("thinking", "delegate_task"))

    @Test fun onlyALongStallTurnsTheHourglass() {
        assertEquals(globe, read("waiting", stall = STALL_MS - 1, before = globe))
        assertEquals(think, read("waiting", stall = STALL_MS - 1))
        assertEquals(Scene(Mood.WORK, "hourglass"), read("waiting", stall = STALL_MS, before = globe))
    }

    @Test fun anObjectStaysLongEnoughToBeSeen() {
        val d = AvatarDirector()
        assertEquals(globe, d.direct(globe, 1000))
        assertEquals(globe, d.direct(book, 1200))
        assertEquals(globe, d.direct(book, 1000 + SEEN_MS - 1))
        assertEquals(book, d.direct(book, 1000 + SEEN_MS))
    }

    @Test fun aShortGapBetweenToolsDoesNotBringTheAnimalBack() {
        val d = AvatarDirector()
        d.direct(globe, 0)
        assertEquals(globe, d.direct(think, 10_000))
        assertEquals(globe, d.direct(think, 10_000 + GAP_MS - 1))
        assertEquals(book, d.direct(book, 10_000 + GAP_MS - 1))
        d.direct(think, 20_000)
        assertEquals(think, d.direct(think, 20_000 + GAP_MS))
    }

    @Test fun thePersonNeverWaits() {
        for (m in listOf(Mood.LISTEN, Mood.SPEAK, Mood.ASK)) {
            val d = AvatarDirector()
            d.direct(globe, 1000)
            assertEquals(Scene(m), d.direct(Scene(m), 1001))
        }
    }
}
