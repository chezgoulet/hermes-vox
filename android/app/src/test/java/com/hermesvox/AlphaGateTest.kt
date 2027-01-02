package com.hermesvox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * #402/D29 — the Alpha gate: one master switch, off by default, and feature sets selected one by
 * one, Presence first. Acceptance: a fresh install reaches nothing alpha; turning the master on
 * and selecting one set enables exactly that set; turning it off returns everything to dimmed.
 */
class AlphaGateTest {

    private class Fake(val m: MutableMap<String, Any> = HashMap()) : AlphaGate.Store {
        override fun getBoolean(key: String, default: Boolean) = (m[key] as? Boolean) ?: default
        override fun contains(key: String) = m.containsKey(key)
        override fun getString(key: String) = m[key] as? String
        override fun putBoolean(key: String, value: Boolean) { m[key] = value }
    }

    private val P = AlphaGate.FeatureSet.PRESENCE

    @Test fun presence_is_the_first_set_and_every_set_has_its_own_key() {
        assertEquals(P, AlphaGate.FeatureSet.entries.first())
        val keys = AlphaGate.FeatureSet.entries.map { it.key }
        assertEquals(keys.size, keys.toSet().size)
        assertFalse(keys.contains(AlphaGate.KEY_MASTER))
    }

    /** 0.9.1 soak: the panel states the trade it asks for, in measured round numbers. */
    @Test fun the_panel_says_what_presence_costs() {
        val blurb = TestStrings.value("en", P.blurbKey)
        assertTrue(blurb, blurb.contains("While a call is live it holds about 3 GB of memory."))
        assertTrue(blurb, blurb.contains("costs about 300 MB more memory during a call."))
        // The panel row shows the resource-banked blurb itself, so this is the text on screen.
        val panel = File("src/main/java/com/hermesvox/AlphaPanel.kt").readText()
        assertTrue(panel.contains("alphaText(set.blurbKey)"))
    }

    @Test fun a_fresh_install_reaches_nothing_alpha() {
        val s = Fake()
        AlphaGate.migrate(s, presenceModelInstalled = false)
        assertEquals(false, s.m[AlphaGate.KEY_MASTER])
        assertFalse(AlphaGate.masterOn(s))
        AlphaGate.FeatureSet.entries.forEach { assertFalse(it.name, AlphaGate.allows(s, it)) }
    }

    @Test fun a_fresh_install_with_the_model_already_on_disk_is_still_off() {
        // A model on disk is not a choice. Only a Presence key written by an earlier version is.
        val s = Fake()
        AlphaGate.migrate(s, presenceModelInstalled = true)
        assertFalse(AlphaGate.masterOn(s))
        assertFalse(AlphaGate.allows(s, P))
    }

    @Test fun master_on_and_one_set_selected_enables_exactly_that_set() {
        val s = Fake(mutableMapOf(AlphaGate.KEY_MASTER to true, P.key to true))
        assertTrue(AlphaGate.allows(s, P))
        assertEquals(1, AlphaGate.selectedCount(s))
        s.putBoolean(P.key, false)
        assertFalse(AlphaGate.allows(s, P))
    }

    @Test fun master_off_returns_everything_to_off_and_keeps_the_selection() {
        val s = Fake(mutableMapOf(AlphaGate.KEY_MASTER to true, P.key to true))
        assertTrue(AlphaGate.allows(s, P))
        s.putBoolean(AlphaGate.KEY_MASTER, false)
        AlphaGate.FeatureSet.entries.forEach { assertFalse(AlphaGate.allows(s, it)) }
        // The tester's pick survives, so turning Alpha back on restores Presence.
        assertEquals(1, AlphaGate.selectedCount(s))
        s.putBoolean(AlphaGate.KEY_MASTER, true)
        assertTrue(AlphaGate.allows(s, P))
    }

    @Test fun a_selected_set_without_the_master_is_not_allowed() {
        val s = Fake(mutableMapOf(P.key to true))
        assertFalse(AlphaGate.allows(s, P))
    }

    /**
     * #437: the session browser is a set of its own, the sibling of Switching profiles — the
     * same class of unfinished surface, off until selected, with the owner's words on the panel.
     *
     * Superseded: Sessions left Alpha (D39, 2026-11-06), so the set is gone from
     * [AlphaGate.FeatureSet]. The claims below are what remains true of it as a feature.
     */
    @Test fun sessions_is_no_longer_a_set_and_the_word_needs_no_gate() {
        assertFalse("the set left the panel",
            AlphaGate.FeatureSet.entries.any { it.key == "alpha_set_sessions" })
        assertFalse("nothing selects it any more",
            AlphaGate.FeatureSet.entries.any { TestStrings.value("en", it.labelKey) == "Sessions" })
        // The word reaches the card with the master off and nothing selected.
        assertEquals(Sessions.COMMAND, Sessions.commandFor("/sessions")?.name)
        assertEquals(Sessions.COMMAND, Sessions.commandFor("  Sessions ")?.name)
        // It is not a gated command: the catalogue lists it even for a gate that allows nothing.
        assertTrue("the catalogue no longer hides it",
            CommandCatalog.commands().any { it.name == Sessions.COMMAND })
        // It is still the last-but-one row of the conversation group, beside /new.
        val c = CommandCatalog.find("/sessions")!!
        assertEquals("This conversation", TestStrings.copy("en").groupLabel(c.group))
        assertNull("nothing is lost, so there is no cost line", TestStrings.copy("en").cost(c))
    }

    @Test fun quiet_calls_is_not_an_alpha_set_any_more() {        val gate = File(src, "AlphaGate.kt").readText()
        val callQuiet = File(src, "CallQuiet.kt").readText()
        val settings = File(src, "SettingsActivity.kt").readText()
        assertFalse("no enum entry", gate.contains("QUIET_CALLS"))
        assertFalse("no key use", gate.contains("alpha_set_quiet_calls"))
        assertFalse("enabled is its own preference alone", callQuiet.contains("AlphaGate"))
        assertFalse("the Hearing row is not gated", settings.contains("row_call_quiet, AlphaGate"))
        assertFalse(AlphaGate.FeatureSet.entries.any { it.key == "alpha_set_quiet_calls" })
    }

    /**
     * #437 §1, as amended by D39: Sessions left Alpha, so no door asks the gate any more —
     * with the master off, `/sessions` is on the sheet, opens the card and may adopt. What
     * remains is that the pick still runs: nothing else adopts a session.
     */
    @Test fun sessions_are_reachable_with_the_master_gate_off() {
        val main = File(src, "MainActivity.kt").readText()
        assertFalse("no door refuses on Alpha", main.contains("Sessions.refusal("))
        // The pick is still the only path, and it still sets the conversation.
        val adopt = main.substringAfter("private fun adoptSession(row: Sessions.Row): Boolean {")
            .substringBefore("clearConversationUi()")
        assertFalse(adopt, adopt.contains("AlphaGate"))
        assertTrue(adopt, adopt.contains("s.adoptConversation(row.id)"))
        // The card's door is not gated either.
        val show = main.substringAfter("protected fun showSessions() {").substringBefore("\n    }")
        assertFalse(show, show.contains("AlphaGate"))
        assertTrue(show, show.contains("sessionsSheet.show()"))
        // A typed or dictated word goes straight to the command.
        assertTrue(main.contains("Sessions.commandFor(text)?.let"))
        assertTrue(main.contains("Sessions.COMMAND ->"))
    }

    @Test fun an_upgrade_that_had_presence_running_keeps_it() {
        // 0.9.0 wrote presence_enabled=true on first start; with the model installed it ran.
        val s = Fake(mutableMapOf(PresenceGate.KEY_PRESENCE_ENABLED to true))
        AlphaGate.migrate(s, presenceModelInstalled = true)
        assertTrue(AlphaGate.allows(s, P))
        assertFalse("continuous listening is not a selection of its own",
            s.m.containsKey("alpha_set_continuous_listening"))
    }

    @Test fun an_upgrade_that_chose_presence_without_its_model_was_not_running_it() {
        val s = Fake(mutableMapOf(PresenceGate.KEY_PRESENCE_ENABLED to true))
        AlphaGate.migrate(s, presenceModelInstalled = false)
        assertFalse(AlphaGate.masterOn(s))
    }

    @Test fun an_upgrade_that_had_presence_off_stays_off() {
        val s = Fake(mutableMapOf(PresenceGate.KEY_PRESENCE_ENABLED to false))
        AlphaGate.migrate(s, presenceModelInstalled = true)
        assertFalse(AlphaGate.masterOn(s))
    }

    @Test fun an_upgrade_with_continuous_capture_on_keeps_the_switch_but_does_not_promote_presence() {
        val s = Fake(mutableMapOf(PresenceGate.KEY_PRESENCE_ENABLED to false, ContinuousCapture.KEY to true))
        AlphaGate.migrate(s, presenceModelInstalled = false)
        // The stored switch survives inside Presence's settings, but Presence was not running,
        // so the migration does not turn the alpha set on.
        assertTrue("the stored switch is kept", s.getBoolean(ContinuousCapture.KEY, false))
        assertFalse(AlphaGate.allows(s, P))
        assertFalse(AlphaGate.masterOn(s))
    }

    @Test fun the_legacy_enhanced_choice_counts_as_presence_running() {
        val s = Fake(mutableMapOf(PresenceGate.LEGACY_KEY_VOICE_MODE to PresenceGate.LEGACY_ENHANCED))
        AlphaGate.migrate(s, presenceModelInstalled = true)
        assertTrue(AlphaGate.allows(s, P))
    }

    @Test fun the_migration_runs_once() {
        val s = Fake(mutableMapOf(AlphaGate.KEY_MASTER to false, PresenceGate.KEY_PRESENCE_ENABLED to true))
        AlphaGate.migrate(s, presenceModelInstalled = true)
        assertFalse("a stored master is never rewritten", AlphaGate.masterOn(s))
    }

    @Test fun continuous_capture_defaults_on_and_semantic_endpointing_defaults_off_behind_the_gate() {
        // Continuous capture still defaults on behind the gate; semantic endpointing is opt-in
        // (R1.3): the shipped default matches the decision.
        assertTrue(ContinuousCapture.DEFAULT_ON)
        assertFalse(SemanticEndpoint.DEFAULT_ON)
    }

    /**
     * D29 + the owner's 2026-12-25 simplification: continuous listening and turn-taking are part
     * of Presence. They keep their settings entries and have no alpha selection of their own.
     */
    @Test fun continuous_listening_and_turn_taking_have_no_alpha_selection_of_their_own() {
        val gate = File(src, "AlphaGate.kt").readText()
        assertFalse("no set", gate.contains("CONTINUOUS_LISTENING"))
        assertFalse("no set", gate.contains("TURN_TAKING"))
        assertFalse("no old selection key", gate.contains("alpha_set_continuous_listening"))
        assertFalse("no old selection key", gate.contains("alpha_set_turn_taking"))
        assertFalse("no dependency rule left", gate.contains("dependencyRefusal"))
    }

    /** The settings entries stay; they are dimmed with Presence, so one switch governs both. */
    @Test fun continuous_listening_and_turn_taking_are_settings_under_presence() {
        val s = File(src, "SettingsActivity.kt").readText()
        for (row in listOf("row_mic_continuous", "row_mic_semantic", "row_backchannel")) {
            assertTrue(row, s.contains("gate(R.id.$row, presence)"))
        }
        val vc = File(src, "VoiceController.kt").readText()
        assertTrue(vc.contains("val listeningAlpha = AlphaGate.allows(context, AlphaGate.FeatureSet.PRESENCE)"))
        assertTrue(vc.contains("val turnTaking = AlphaGate.allows(context, AlphaGate.FeatureSet.PRESENCE)"))
        val panel = File(src, "AlphaPanel.kt").readText()
        assertFalse("the picker has no dependency left to refuse", panel.contains("dependencyRefusal"))
    }

    /**
     * #436/D39: Switching profiles left Alpha on 2026-11-06, its device pass made, so the set is
     * gone and a profile switch is reachable with the master off and nothing selected.
     */
    @Test fun profiles_are_reachable_with_the_master_gate_off() {
        assertFalse("the set left the panel",
            AlphaGate.FeatureSet.entries.any { it.key == "alpha_set_profiles" })
        assertFalse("nothing selects it any more",
            AlphaGate.FeatureSet.entries.any { TestStrings.value("en", it.labelKey) == "Switching profiles" })
        val main = File(src, "MainActivity.kt").readText()
        // The last door asks nothing of the gate any more.
        val switch = main.substringAfter("private fun switchProfile(p: Profiles.Profile) {")
            .substringBefore("protected fun connectFromPrefs")
        assertFalse(switch, switch.contains("AlphaGate"))
        assertTrue("the switch still switches", switch.contains("putString(Profiles.PREF_ACTIVE"))
        // Nor does the command, nor the picker's opening.
        assertTrue(main.contains("\"/profiles\" -> {"))
        val dialogs = File(src, "ProfileDialogs.kt").readText()
        assertFalse(dialogs, dialogs.contains("AlphaGate"))
        // The catalogue no longer hides it either.
        assertTrue(CommandCatalog.commands()
            .any { it.name == "/profiles" })
    }

    /**
     * The panel is drawn from [AlphaGate.FeatureSet.entries], so the list the owner sees is this
     * list: one set since the 2026-12-25 simplification, and no row left behind for the sets
     * that graduated or left.
     */
    @Test fun the_panel_lists_every_set_and_no_stale_row() {
        assertEquals(
            listOf("Presence"),
            AlphaGate.FeatureSet.entries.map { TestStrings.value("en", it.labelKey) },
        )
        assertEquals(1, AlphaGate.FeatureSet.entries.size)
        assertEquals(
            listOf("PRESENCE"),
            AlphaGate.FeatureSet.entries.map { it.name },
        )
        val gate = File(src, "AlphaGate.kt").readText()
        assertFalse(gate.contains("alpha_set_profiles"))
        assertFalse(gate.contains("alpha_set_sessions"))
        assertFalse("Continuous listening is a Presence setting, not an alpha set",
            gate.contains("CONTINUOUS_LISTENING"))
        assertFalse("Turn-taking is a Presence setting, not an alpha set",
            gate.contains("TURN_TAKING"))
        assertFalse("Phone tools was removed in 0.11", gate.contains("PHONE_TOOLS"))
        assertFalse("Wake word left the panel (R1.1)", gate.contains("WAKE_WORD"))
        assertFalse("Wake word left the panel (R1.1)", gate.contains("alpha_set_wake_word"))
        assertFalse("Digital assistant is not an alpha set (R1.2)", gate.contains("DIGITAL_ASSISTANT"))
        assertFalse("Digital assistant is not an alpha set (R1.2)",
            gate.contains("alpha_set_digital_assistant"))
        // The panel renders exactly the entries and nothing else.
        val panel = File(src, "AlphaPanel.kt").readText()
        assertTrue(panel.contains("for (set in AlphaGate.FeatureSet.entries) list.addView(row(set))"))
        assertFalse("no hand-written row survives", panel.contains("\"Switching profiles\""))
        assertFalse(panel.contains("\"Sessions\""))
        assertFalse(panel.contains("\"Wake word\""))
        assertFalse(panel.contains("\"Digital assistant\""))
    }

    @Test fun the_assistant_is_not_gated_by_alpha() {
        val block = File(src, "AlphaBlock.kt").readText()
        val settings = File(src, "SettingsActivity.kt").readText()
        assertFalse(block.contains("row_grp_wake"))
        assertFalse(block.contains("row_grp_assistant"))
        assertFalse(settings.contains("select Digital assistant"))
        assertFalse(settings.contains("AlphaGate.FeatureSet.DIGITAL_ASSISTANT"))
        // The ordinary assistant row still opens its section and asks Android.
        assertTrue(settings.contains("R.id.row_grp_assistant)?.setOnClickListener { showSection(SECTION_ASSISTANT) }"))
    }

    // ---- the wiring, pinned at source level (the readers are Android-bound) ----

    private val src = File("src/main/java/com/hermesvox")

    @Test fun presence_runs_only_through_the_gate() {
        val gate = File(src, "PresenceGate.kt").readText()
        assertTrue(gate.contains("AlphaGate.allows(prefs, AlphaGate.FeatureSet.PRESENCE) && chosen(prefs)"))
    }

    @Test fun the_call_reads_continuous_listening_through_the_gate() {
        val vc = File(src, "VoiceController.kt").readText()
        assertTrue(vc.contains("listeningAlpha && micBool(ContinuousCapture.KEY"))
        assertTrue(vc.contains("listeningAlpha && micBool(SemanticEndpoint.KEY"))
    }

    @Test fun the_master_switch_sits_above_the_alpha_block_and_not_at_the_top() {
        val layout = File("src/main/res/layout/activity_settings.xml").readText()
        val list = layout.substringAfter("@+id/grp_list\"")
        val masterAt = list.indexOf("@+id/row_grp_alpha\"")
        assertTrue("the ordinary sections come first", masterAt > list.indexOf("@+id/row_grp_entity\""))
        assertTrue("the switch is above the block it governs",
            masterAt < list.indexOf("@+id/row_grp_presence\""))
    }

    @Test fun settings_dims_every_alpha_row() {
        val s = File(src, "SettingsActivity.kt").readText()
        // The block's rows are dimmed from the one table, so none can be forgotten.
        assertTrue(s.contains("for (row in AlphaBlock.ROWS)"))
        assertTrue(s.contains("gate(it, allowed)"))
        assertTrue(AlphaBlock.ROWS.any { it.row == "row_grp_presence" })
        // The Hearing rows behind sets that are not rows of the block.
        for (row in listOf("row_er_hears", "row_mic_continuous", "row_mic_semantic")) {
            assertTrue(row, s.contains("gate(R.id.$row,"))
        }
    }

    /**
     * D39, met: the header is still a connection fact and not a control, and it is unchanged by
     * the promotion. The switcher's doors are pinned by
     * [profiles_are_reachable_with_the_master_gate_off].
     */
    @Test fun the_header_names_the_active_profile_and_is_not_a_control() {
        val main = File(src, "MainActivity.kt").readText()
        val header = main.substringAfter("private fun headerLabel(model: String): String {")
            .substringBefore("fun switchProfile")
        assertTrue(header, header.contains("profiles.activeName()"))
        assertFalse(header, header.contains("AlphaGate"))
        // The commands sheet is still the way in, and it has no switch left to ask.
        val sheet = File(src, "CommandsSheet.kt").readText()
        assertFalse(sheet, sheet.contains("Gate"))
        assertFalse(main, main.contains("commandGate()"))
    }
}
