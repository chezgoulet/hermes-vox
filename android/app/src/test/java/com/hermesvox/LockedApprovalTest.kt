package com.hermesvox

import com.hermesvox.core.ApprovalGate
import com.hermesvox.core.ApprovalLock
import com.hermesvox.core.ApprovalRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 0.11 locked-phone approval refusal (ROADMAP "Locked phone, no approval"): a spoken
 * or tapped yes to the agent's own approval request is refused while the phone is
 * locked, the request stays pending until unlocked, and the app says why.
 */
class LockedApprovalTest {

    private val vc = File("src/main/java/com/hermesvox/VoiceController.kt").readText()
    private val main = File("src/main/java/com/hermesvox/MainActivity.kt").readText()

    private fun request(id: String = "req-1") = ApprovalRequest(
        "run-1", id, "rm -rf /tmp/vox-probe", "recursive delete", "destructive",
        listOf("once", "session", "always", "deny"),
    )

    private fun strings(locale: String): Map<String, String> {
        val xml = File("src/main/res/$locale/strings.xml").readText()
        return Regex("""<string name="([^"]+)">(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(xml)
            .associate { it.groupValues[1] to it.groupValues[2] }
    }

    private fun between(src: String, start: String, end: String): String =
        src.substringAfter(start).substringBefore(end)

    @Test fun locked_voice_yes_is_refused() {
        assertTrue(ApprovalLock.refuses("once", locked = true))
        assertTrue(ApprovalLock.refuses("session", locked = true))
        assertTrue(ApprovalLock.refuses("always", locked = true))

        val voice = between(vc, "fun approvalVoice(text: String): Boolean {", "private fun approvalRefusedWhileLocked(")
        assertTrue("voice approval must run the locked check",
            voice.contains("approvalRefusedWhileLocked(request, choice, \"voice\")"))
        val guardAt = voice.indexOf("approvalRefusedWhileLocked")
        val answerAt = voice.indexOf("approvalGate.answer")
        assertTrue("locked check must return before the gate can answer", guardAt in 0 until answerAt)

        val transcript = between(vc, "private fun transcribeApproval(", "private fun initTts(")
        assertTrue("transcription approval must run the locked check",
            transcript.contains("approvalRefusedWhileLocked(request, choice, \"voice\")"))
        assertTrue("transcription must not answer a locked yes",
            transcript.indexOf("approvalRefusedWhileLocked") < transcript.indexOf("approvalGate.answer"))
    }

    @Test fun locked_tap_yes_is_refused() {
        assertTrue(ApprovalLock.refuses("once", locked = true))
        val tap = between(vc, "fun answerApproval(choice: String) {", "fun approvalVoice(")
        assertTrue("tap approval must run the locked check",
            tap.contains("approvalRefusedWhileLocked(request, choice, \"touch\")"))
        assertTrue("tap must not answer a locked yes",
            tap.indexOf("approvalRefusedWhileLocked") < tap.indexOf("approvalGate.answer"))

        val helper = between(vc, "private fun approvalRefusedWhileLocked(", "private fun phoneLocked(")
        assertTrue(helper.contains("ApprovalLock.refuses(choice, phoneLocked())"))
        val keyguard = between(vc, "private fun phoneLocked(): Boolean {", "private fun approvalPending(")
        assertTrue(keyguard.contains("KeyguardManager"))
        assertTrue(keyguard.contains("isKeyguardLocked") && keyguard.contains("isDeviceLocked"))
    }

    @Test fun unlocked_still_approves() {
        val gate = ApprovalGate()
        val offered = gate.offer(request(), runAlive = true)!!
        assertFalse(ApprovalLock.refuses("once", locked = false))
        val answer = gate.answer(offered.key(), "once", "voice")
        assertNotNull("an unlocked yes still answers", answer)
        assertEquals("once", answer!!.choice)
        assertEquals(0, gate.pendingCount())
    }

    @Test fun pending_request_survives_a_locked_refusal() {
        val gate = ApprovalGate()
        val offered = gate.offer(request(), runAlive = true)!!
        assertTrue(ApprovalLock.refuses("once", locked = true))
        // The controller returns before offering the answer to the gate: nothing is
        // consumed, approved or closed, so the same card is still pending.
        assertSame(offered, gate.current())
        assertEquals(1, gate.pendingCount())
        // Deny grants nothing and stays available while locked.
        assertFalse(ApprovalLock.refuses("deny", locked = true))
        // Once unlocked, the same request is still answerable exactly once.
        val answer = gate.answer(offered.key(), "once", "touch")
        assertNotNull(answer)
        assertEquals(offered.key(), answer!!.request.key())
        assertEquals(0, gate.pendingCount())
    }

    @Test fun the_message_path_is_covered() {
        val en = strings("values")
        val fr = strings("values-fr")
        val es = strings("values-es")
        val keys = listOf(
            Triple("values", en["hv_approval_locked"], "Unlock"),
            Triple("values-fr", fr["hv_approval_locked"], "Déverrouillez"),
            Triple("values-es", es["hv_approval_locked"], "Desbloquea"),
        )
        for ((locale, message, word) in keys) {
            assertTrue("$locale hv_approval_locked missing", !message.isNullOrBlank())
            assertTrue("$locale message must say why: $message", message!!.contains(word))
        }
        assertNotEquals(en["hv_approval_locked"], fr["hv_approval_locked"])
        assertNotEquals(en["hv_approval_locked"], es["hv_approval_locked"])

        val helper = between(vc, "private fun approvalRefusedWhileLocked(", "private fun phoneLocked(")
        assertTrue(helper.contains("context.getString(R.string.hv_approval_locked)"))
        assertTrue(helper.contains("listener?.onApprovalLocked(promptOf(request), message)"))
        assertTrue(helper.contains("speakGlue(message, critical = true, source = SOURCE_APPROVAL_LOCKED)"))
        assertTrue(vc.contains("fun onApprovalLocked(prompt: ApprovalPrompt, message: String)"))
        assertTrue(vc.contains("const val SOURCE_APPROVAL_LOCKED = \"approval-locked\""))
        assertFalse("the user-visible message must come from resources", vc.contains("Unlock your phone"))

        val callback = between(main, "override fun onApprovalLocked(", "override fun onApprovalResolved")
        assertTrue(callback.contains("approvalState.text = message"))
        assertTrue(callback.contains("approvalState.visibility = View.VISIBLE"))
        assertTrue("a refused tap must re-enable the card", callback.contains("approvalBusy = false"))
        assertTrue("a refused tap must re-enable the card", callback.contains("isEnabled = true"))

        assertEquals("event=approval-locked request=req-9 source=voice", ApprovalLock.logLine("req-9", "voice"))
    }
}
