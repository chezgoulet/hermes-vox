package com.hermesvox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * #174/#436: the profile switcher is a **picker, not an editor**. Profiles are configured on
 * the host and Vox picks among them, so there is no add and no edit — and a host that served
 * none says so plainly instead of offering to create one.
 *
 * The readers are Android-bound, so the sheet and the dialogs are pinned at source level, the
 * same way [AlphaGateTest] pins the rest of the wiring.
 */
class ProfilePickerTest {

    private val src = File("src/main/java/com/hermesvox")
    private val sheet = File(src, "ProfileSheet.kt").readText()
    private val dialogs = File(src, "ProfileDialogs.kt").readText()

    @Test fun the_picker_offers_no_add_and_no_edit() {
        for (word in listOf("Add a profile", "Edit a profile", "Enter an address manually",
                "addProfile", "pickToEdit", "showEditor", "onAdd", "onEdit", "Delete")) {
            assertFalse("$word in the sheet", sheet.contains(word))
            assertFalse("$word in the dialogs", dialogs.contains(word))
        }
        // The picker is still not an editor: the only registry write in the dialogs is the
        // refused-row key repair (`saveProfileKey`), never an add/edit path, and keys still
        // go through SecureStore.seal (never the raw encrypt call).
        assertFalse("the sheet never writes", sheet.contains("Profiles.upsert"))
        assertEquals("the dialogs have one narrow write, the refused-key repair",
            1, Regex("Profiles\\.upsert").findAll(dialogs).count())
        assertTrue(dialogs.contains("private fun saveProfileKey(p: Profiles.Profile)"))
        assertTrue(dialogs.contains("SecureStore.seal("))
        assertFalse("no profile is created from a typed address here",
            dialogs.contains("SecureStore.encrypt"))
    }

    /**
     * The refused-row state machine: a 401/403 refusal belongs to one saved connection
     * (name/address/key) and one host; it is in memory only. A refresh replaces it, a host
     * switch invalidates it, process death loses it (nothing persists it), a same-host sheet
     * reopen keeps it, a changed key invalidates the row, and a connect-ask origin is named.
     */
    @Test fun the_refused_row_state_machine_is_scoped_and_invalidated() {
        val home = Profiles.Profile("home", "https://gw.example/p/home", "enc:home")
        val work = Profiles.Profile("work", "https://gw.example/p/work", "enc:work")
        val refused = mapOf(
            "home" to ProfilesAsk.Probed("home", "gw.example", 401, "status", "enc:home"),
            "work" to ProfilesAsk.Probed("work", "gw.example", -1, "timeout", "enc:work"),
        )
        val snapshot = ProfileRefusals.fromProbes(
            ProfileRefusals.hostOf(home.url), listOf(home, work), refused,
            ProfileRefusals.Origin.REFRESH,
        )
        assertTrue(snapshot.isRefused(home))
        assertFalse("a timeout is not a key refusal", snapshot.isRefused(work))
        assertFalse("a changed key invalidates the row",
            snapshot.isRefused(home.copy(keyEnc = "enc:new")))
        assertEquals("https://gw.example", snapshot.host)

        // A host switch invalidates; a same-host sheet reopen keeps the proof.
        assertTrue(ProfileRefusals.forHost(snapshot, "https://other.example/p/home").entries.isEmpty())
        assertEquals(snapshot, ProfileRefusals.forHost(snapshot, "https://gw.example/p/work"))
        // A Named answer's completed probes replace the snapshot: an empty probe pass clears it.
        val replaced = ProfileRefusals.fromProbes(
            ProfileRefusals.hostOf(home.url), listOf(home), emptyMap(),
            ProfileRefusals.Origin.REFRESH,
        )
        assertTrue(replaced.entries.isEmpty())
        // A connect-ask origin is recorded, not lost.
        val connect = ProfileRefusals.fromProbes(
            ProfileRefusals.hostOf(home.url), listOf(home), refused,
            ProfileRefusals.Origin.CONNECT,
        )
        assertEquals(ProfileRefusals.Origin.CONNECT, connect.entries.values.single().origin)
        // A same-named profile on another host is never marked refused by this host's probe.
        val other = Profiles.Profile("home", "https://other.example/p/home", "enc:other")
        val scoped = ProfileRefusals.fromProbes(
            ProfileRefusals.hostOf(home.url), listOf(home, other), refused,
            ProfileRefusals.Origin.REFRESH,
        )
        assertTrue(scoped.isRefused(home))
        assertFalse(scoped.isRefused(other))
        // A targeted re-probe: 401 keeps the refusal, 200 clears it.
        val still = ProfileRefusals.withProbe(snapshot, snapshot.host, home,
            ProfilesAsk.Probed("home", "gw.example", 401, "status", "enc:home"),
            ProfileRefusals.Origin.REPROBE)
        assertTrue(still.isRefused(home))
        val fixed = ProfileRefusals.withProbe(snapshot, snapshot.host, home,
            ProfilesAsk.Probed("home", "gw.example", 200, "profile-route", "enc:home"),
            ProfileRefusals.Origin.REPROBE)
        assertFalse(fixed.isRefused(home))
        // Silence is still not evidence: a timed-out or root-refused reprobe keeps the proof.
        val timedOut = ProfileRefusals.withProbe(snapshot, snapshot.host, home,
            ProfilesAsk.Probed("home", "gw.example", -1, "timeout", "enc:home"),
            ProfileRefusals.Origin.REPROBE)
        assertTrue("a timed-out reprobe keeps a proven refusal", timedOut.isRefused(home))
        val rootRefused = ProfileRefusals.withProbe(snapshot, snapshot.host, home,
            ProfilesAsk.Probed("home", "gw.example", 401, "root-status", "enc:home"),
            ProfileRefusals.Origin.REPROBE)
        assertTrue("a root-route refusal keeps a proven refusal", rootRefused.isRefused(home))
        val rootFallback = ProfileRefusals.withProbe(snapshot, snapshot.host, home,
            ProfilesAsk.Probed("home", "gw.example", 200, "root-fallback", "enc:home"),
            ProfileRefusals.Origin.REPROBE)
        assertTrue("a root-fallback 200 proves the root credential, not this profile's key",
            rootFallback.isRefused(home))

        // A refusal of a fallback key is not this row's own saved-key refusal.
        val fallbackRefused = ProfilesAsk.Probed(
            "home", "gw.example", 401, "status", "enc:active")
        val notOwn = ProfileRefusals.fromProbes(
            ProfileRefusals.hostOf(home.url), listOf(home),
            mapOf("home" to fallbackRefused), ProfileRefusals.Origin.REFRESH,
        )
        assertFalse("an active-key fallback refusal never marks the saved own key refused",
            notOwn.isRefused(home))
        assertTrue(notOwn.entries.isEmpty())

        // In memory only: nothing in Profiles or the prefs persists a refusal.
        val profiles = File(src, "Profiles.kt").readText()
        assertFalse("refusals are not part of the persisted profile record",
            profiles.contains("ProfileRefusals"))
        assertFalse("refusals are not written to prefs",
            dialogs.contains("PREF_LIST, Profiles.encode(refusals"))
        assertTrue("sheet open re-scopes/invalidates the snapshot",
            dialogs.contains("refusals = ProfileRefusals.forHost(refusals, base)"))
    }

    private fun strings(locale: String): Map<String, String> {
        val xml = File("src/main/res/$locale/strings.xml").readText()
        return Regex("""<string name="([^"]+)">(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(xml).associate { it.groupValues[1] to it.groupValues[2] }
    }

    /**
     * The refused-row UI: the rendered status text comes from the string resource (not a
     * literal), and a tap opens key entry instead of switching. The masked field and the
     * re-probe wiring are pinned alongside.
     */
    @Test fun a_refused_row_never_switches_and_offers_a_masked_key_and_reprobe() {
        val home = Profiles.Profile("home", "https://gw.example/p/home", "enc:home")
        val en = strings("values")
        val res = mapOf(
            R.string.hv_profile_key_refused to en.getValue("hv_profile_key_refused"),
            R.string.hv_profile_unavailable to en.getValue("hv_profile_unavailable"),
        )
        val refused = ProfileSheet.Row(home, active = false, unavailable = true, refused = true)
        assertEquals("key refused", ProfileSheet.statusText(refused) { res.getValue(it) })
        assertEquals(ProfileSheet.RowTap.OPEN_KEY, ProfileSheet.tapAction(refused))
        assertEquals("unavailable", ProfileSheet.statusText(
            ProfileSheet.Row(home, active = false, unavailable = true)
        ) { res.getValue(it) })
        assertEquals("", ProfileSheet.statusText(ProfileSheet.Row(home, active = false)) { res.getValue(it) })
        assertEquals(ProfileSheet.RowTap.SWITCH, ProfileSheet.tapAction(ProfileSheet.Row(home, active = false)))
        assertEquals(ProfileSheet.RowTap.STAY, ProfileSheet.tapAction(ProfileSheet.Row(home, active = true)))
        // The sheet wires the pure decision: OPEN_KEY calls onRefused, never onSwitch.
        assertTrue(sheet.contains("val tap = tapAction(r)"))
        assertTrue(sheet.contains("RowTap.OPEN_KEY -> onRefused(p)"))
        assertTrue(sheet.contains("val status = statusText(r) { act.getString(it) }"))
        assertTrue(dialogs.contains("onRefused = { p -> promptRefusedKey(p) }"))
        assertTrue("the key field is a password field",
            dialogs.contains("InputType.TYPE_TEXT_VARIATION_PASSWORD"))
        assertTrue(dialogs.contains("SecureStore.seal("))
        // Re-probe bypasses ProfilesAsk.decide and never stamps the ask cache clock.
        val reprobe = dialogs.substringAfter("fun reprobe(p: Profiles.Profile) {")
            .substringBefore("private fun renameError")
        assertFalse(reprobe.contains("ProfilesAsk.decide"))
        assertFalse(reprobe.contains("askedAt ="))
        assertTrue(reprobe.contains("probeOneProfile("))
        assertTrue("re-probe checks the current host", reprobe.contains("ProfileRefusals.hostOf(currentBase) != host"))
        assertTrue("re-probe checks the row is still saved", reprobe.contains("val stillSaved = saved != null"))
        assertTrue("re-probe looks the row up by address", reprobe.contains("Profiles.findByAddress(list(), p.url)"))
        assertTrue("re-probe persists the re-fetched row so a rename survives",
            reprobe.contains("saveProfileKey(saved.copy(keyEnc = proved))"))
        assertFalse("re-probe never saves the stale pre-probe profile copy",
            reprobe.contains("saveProfileKey(p.copy"))
    }

    /** A failed refresh keeps the last proven refusal snapshot; only a Named answer replaces it. */
    @Test fun a_failed_refresh_does_not_erase_a_proven_refusal() {
        val failed = dialogs.substringAfter("is ProfilesAsk.Result.Failed -> {")
            .substringBefore("answer = result")
        assertFalse("a Failed settle must not invalidate refusals",
            failed.contains("ProfileRefusals"))
        val refresh = dialogs.substringAfter("fun refreshFromHost(")
            .substringBefore("/** Run a refresh that was deferred")
        assertFalse("a refresh start must not invalidate refusals",
            refresh.contains("ProfileRefusals.invalidate"))
    }

    /** The one row grammar is unchanged: title, one line, an IN USE chip, and a tap that switches. */
    @Test fun the_picker_is_the_list_the_one_in_use_and_the_switch() {
        assertTrue(sheet.contains("val inUse = act.getString(R.string.hv_profile_in_use)"))
        assertTrue(sheet.contains("chip = if (r.active) inUse else null"))
        assertTrue(sheet.contains("act.getString(R.string.hv_profile_a11y_stay)"))
        assertTrue(sheet.contains("act.getString(R.string.hv_profile_a11y_switch)"))
        assertTrue(sheet.contains("act.getString(R.string.hv_profile_rename_a11y)"))
        for (literal in listOf(
            "\"in use\"", "\"the profile you are talking to\"",
            "\"switch to this profile\"", "\"long press to rename\"",
        )) {
            assertFalse("row copy must come from resources, not $literal", sheet.contains(literal))
        }
        assertTrue(sheet.contains("onSwitch(p)"))
        assertTrue("the switch is the tap", sheet.contains("private val onSwitch: (Profiles.Profile) -> Unit"))
        // The list arrives from the host and can be asked again, in place.
        assertTrue(sheet.contains("act.getString(R.string.hv_profile_refresh)"))
        assertTrue(sheet.contains("act.getString(R.string.hv_profile_refresh_line)"))
        assertTrue(dialogs.contains("onRefresh = { refreshFromHost(ProfilesAsk.AskKind.REFRESH) }"))
    }

    /** A host with no profiles says so — and the line names where profiles are made. */
    @Test fun a_host_with_no_profiles_says_so() {
        val en = strings("values")
        assertEquals(
            "No profiles yet. Profiles are set up on the host, not on this phone.",
            en.getValue("hv_profile_no_profiles"),
        )
        assertEquals("PROFILES", en.getValue("hv_profile_title"))
        assertEquals("Close profiles", en.getValue("hv_profile_close"))
        assertEquals("One at a time — switching starts a fresh conversation",
            en.getValue("hv_profile_default_note"))
        for (locale in listOf("values-fr", "values-es")) {
            val res = strings(locale)
            for (key in listOf(
                "hv_profile_title", "hv_profile_close", "hv_profile_default_note",
                "hv_profile_no_profiles", "hv_profile_refresh", "hv_profile_refresh_line",
            )) {
                assertTrue("$locale is missing $key", res[key].orEmpty().isNotBlank())
            }
        }
        assertTrue("the empty state is what an empty list draws",
            sheet.contains("if (shown.isEmpty()) body.addView(empty())"))
        assertTrue(sheet.contains("act.getString(R.string.hv_profile_no_profiles)"))
        // Nothing in the empty state offers to create one.
        val empty = sheet.substringAfter("private fun empty(): View =").substringBefore("private fun actionRow")
        assertFalse("no add affordance", empty.contains("Add"))
        assertFalse("no detour to an editor", empty.contains("Editor"))
    }

    /**
     * The connection form shares the entity dialog's layout with the picker's old editor. The
     * form stays exactly as it was — first run and Settings → Entity still need it — and the
     * editor went; this pins which of the two still inflates it.
     */
    @Test fun the_connection_form_keeps_the_shared_layout_and_the_editor_is_gone() {
        val settings = File(src, "SettingsActivity.kt").readText()
        assertTrue("the connection form is untouched",
            settings.contains("val view = layoutInflater.inflate(R.layout.dialog_entity, null)"))
        assertTrue(settings.contains("val reason = SessionScope.validationError(escope.text.toString())"))
        assertFalse("the profile editor no longer inflates it",
            dialogs.contains("R.layout.dialog_entity"))
    }
}
