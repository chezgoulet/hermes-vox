package com.hermesvox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * #514: a profile's id is its stable identity, not its display label or address. Every
 * construction / reconstruction / persistence site threads it through, so a rename, an
 * address edit, a switch-away sync or a host merge never rebinds a client certificate.
 */
class ProfilesIdTest {

    private val home = Profiles.Profile("home", "https://gw.example/p/home", "enc:home")
    private val work = Profiles.Profile("work", "https://gw.example/p/work", "enc:work")

    @Test fun idsAreStableAndDistinctAcrossRoundTrip() {
        assertTrue(home.id.isNotBlank())
        assertTrue(work.id.isNotBlank())
        assertEquals(home.id, Profiles.Profile("home", "https://gw.example/p/home", "enc:home").id)
        assertNotEquals(home.id, work.id)

        val back = Profiles.decode(Profiles.encode(listOf(home, work)))
        assertEquals(listOf(home, work), back)
        assertEquals(listOf(home.id, work.id), back.map { it.id })
    }

    @Test fun legacyRecordWithoutIdGetsTheSameDeterministicIdEveryRead() {
        val old = """[{"name":"home","url":"https://gw.example/p/home","key":"enc:a","model":"hermes-agent","agent":"home","scope":"","provider":""}]"""
        val first = Profiles.decode(old).single()
        val second = Profiles.decode(old).single()
        assertEquals(first.id, second.id)
        assertTrue(first.id.isNotBlank())
        assertEquals(Profiles.idFor("home", "https://gw.example/p/home/v1/models"), first.id)
    }

    @Test fun fromPrefsThreadsTheLiveIdRatherThanMintingANewOne() {
        val stored = home.copy(id = "p_custom_identity")
        val prefs = mapOf(
            Profiles.K_ID to stored.id,
            Profiles.K_URL to stored.url,
            Profiles.K_KEY to stored.keyEnc,
            Profiles.K_MODEL to stored.model,
            Profiles.K_AGENT to stored.agentName,
        )
        assertEquals(stored, Profiles.fromPrefs("home") { prefs[it].orEmpty() })
        assertEquals(stored.id, Profiles.toPrefs(stored)[Profiles.K_ID])
    }

    @Test fun renameAndSwitchAwaySyncKeepTheRecordId() {
        val renamed = Profiles.rename(listOf(home, work), "work", "Office").list.first { it.name == "Office" }
        assertEquals(work.id, renamed.id)
        assertEquals(work.id, Profiles.decode(Profiles.encode(listOf(renamed))).single().id)

        val live = Profiles.fromPrefs(work.name) {
            when (it) {
                Profiles.K_URL -> "https://new.example/p/office"
                Profiles.K_KEY -> "enc:new"
                Profiles.K_ID -> "wrong-id-must-not-win"
                else -> ""
            }
        }.copy(name = "Office")
        val away = Profiles.syncAway(work, live, mapOf("voice" to "deep"))
        assertEquals(work.id, away.id)
        assertEquals(work.name, away.name)
        assertEquals("https://new.example/p/office", away.url)
        assertEquals("deep", away.own["voice"])
    }

    @Test fun hostMergePreservesExistingIdsAndAssignsStableNewOnes() {
        val served = """{"profiles":[{"name":"home"},{"name":"work"},{"name":"lab"}],"default":"home"}"""
        val a = HostProfiles.answer(200, served) as HostProfiles.Answer.Advertised
        val m = HostProfiles.merge(listOf(home), "https://gw.example", "enc:home", a)
        assertEquals(home.id, m.list.first { it.name == "home" }.id)
        val workAdded = m.list.first { it.name == "work" }
        assertEquals(Profiles.idFor("work", "https://gw.example/p/work"), workAdded.id)
        // The candidate probe and the saved record derive the same id.
        val probe = ProfilesAsk.probes("https://gw.example", a.served, emptyList(), "enc:home")
            .first { it.name == "work" }
        assertEquals(workAdded.id, probe.profileId)
    }

    @Test fun profileScopeAdoptAndMigratePreserveTheId() {
        val adopted = ProfileScope.adopt(home, { null })
        assertEquals(home.id, adopted.id)
        val migrated = ProfileScope.migrate(listOf(home, work), { null })
        assertEquals(listOf(home.id, work.id), migrated.map { it.id })
        val backfilled = ProfileScope.backfillSpeechRate(home, { null })
        assertEquals(home.id, backfilled.id)
    }

    @Test fun activeIdIsDerivedFromTheActiveRecordAndNeverASecondActiveIdPref() {
        val prefs = mapOf(
            Profiles.PREF_LIST to Profiles.encode(listOf(home, work)),
            Profiles.PREF_ACTIVE to "work",
            Profiles.K_ID to "stale-live-id",
        )
        assertEquals(work.id, Profiles.activeId { prefs[it].orEmpty() })
        // No separate PREF_ACTIVE_ID is stored; the record is the source of truth.
        val source = File("src/main/java/com/hermesvox/Profiles.kt").readText()
        assertFalse(source.contains("PREF_ACTIVE_ID"))
    }

    @Test fun switchSyncAndPersistenceSitesThreadTheIdInTheApp() {
        val src = File("src/main/java/com/hermesvox")
        val main = File(src, "MainActivity.kt").readText()
        val switch = main.substringAfter("private fun switchProfile(p: Profiles.Profile) {")
            .substringBefore("protected fun connectFromPrefs")
        assertTrue(switch, switch.contains("Profiles.syncAway("))
        assertTrue(switch, switch.contains("putString(Profiles.K_ID, incoming.id)"))
        assertTrue(switch, switch.contains("resetForProfileSwitch(incoming.id)"))
        assertTrue("session identity includes the profile id",
            main.substringAfter("private fun connectFromPrefs").contains("sesProfileId != pid"))

        val settings = File(src, "SettingsActivity.kt").readText()
        assertTrue("rename offer preserves the id", settings.contains(".copy(id = profile.id"))
        val dialogs = File(src, "ProfileDialogs.kt").readText()
        assertTrue("seeded record persists its id", dialogs.contains("putString(Profiles.K_ID, first.id)"))
    }
}
