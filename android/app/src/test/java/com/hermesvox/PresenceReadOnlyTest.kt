package com.hermesvox

import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File

/**
 * D38 — **the Presence model exists to make the conversation better, and it does not act on the
 * phone.** The source checks below keep the presence-path files off every mutating entry point.
 */
class PresenceReadOnlyTest {

    private val src = File("src/main/java/com/hermesvox")

    @Test
    fun the_presence_path_may_never_act_on_the_phone() {
        // The being's own files are pure/read-only: no Android action API. This
        // fails if a future change hands the model a lever.
        for (name in listOf(
            "PresenceContext.kt", "ErPresence.kt", "ErSoulTurn.kt",
            "VoxSoul.kt", "GemmaExpress.kt", "VoxExpress.kt",
        )) {
            val body = File(src, name).readText()
            for (capability in listOf(
                "setStreamVolume(", "adjustStreamVolume(", "setInterruptionFilter(",
                "setPrimaryClip(", "AlarmManager",
            )) {
                assertFalse("$name reaches a mutating capability: $capability", body.contains(capability))
            }
        }
    }
}
