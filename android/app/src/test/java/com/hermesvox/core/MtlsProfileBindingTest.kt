package com.hermesvox.core

import com.hermesvox.Profiles
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocketFactory

/**
 * #514 per-profile client-certificate binding: `(profileId, origin) -> alias`, fail-closed,
 * legacy migration, seed-on-save, and connection snapshots with a profile-switch generation.
 */
class MtlsProfileBindingTest {
    private class FakeHttps : HttpsURLConnection(URL("https://example.test/")) {
        var applied: SSLSocketFactory? = null
        var connection: String? = null
        override fun setRequestProperty(key: String, value: String) {
            if (key.equals("Connection", ignoreCase = true)) connection = value
        }
        override fun setSSLSocketFactory(sf: SSLSocketFactory?) { applied = sf }
        override fun getSSLSocketFactory(): SSLSocketFactory? = applied
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy(): Boolean = false
        override fun getCipherSuite(): String = "NONE"
        override fun getLocalCertificates(): Array<java.security.cert.Certificate>? = null
        override fun getServerCertificates(): Array<java.security.cert.Certificate>? = null
    }

    private val prefs = FakeSharedPreferences()
    private val origin = MtlsConfig.Origin("gateway.example", 443)

    @After
    fun tearDown() {
        MtlsConfig.setProviderForTest(null)
        MtlsConfig.setPrefsForTest(null)
        MtlsConfig.setLogSinkForTest(null)
    }

    private fun setup(vararg profiles: Profiles.Profile, active: String) {
        prefs.edit()
            .putString(Profiles.PREF_LIST, Profiles.encode(profiles.toList()))
            .putString(Profiles.PREF_ACTIVE, active)
            .putString(Profiles.K_ID, profiles.first { it.name == active }.id)
            .apply()
        MtlsConfig.setPrefsForTest(prefs)
        MtlsConfig.setProviderForTest(TestKeyProvider())
        MtlsConfig.setLogSinkForTest { }
    }

    private val home = Profiles.Profile("home", "https://gateway.example", "enc:h")
    private val work = Profiles.Profile("work", "https://gateway.example/p/work", "enc:w")

    @Test fun sameOriginProfilesSelectTheirOwnCertificateAndNeverBorrowTheOther() {
        setup(home, work, active = "home")
        MtlsConfig.setAlias(prefs, home.id, origin, "first")
        MtlsConfig.setAlias(prefs, work.id, origin, "second")

        assertEquals("first", MtlsConfig.getAlias(prefs, home.id, origin))
        assertEquals("second", MtlsConfig.getAlias(prefs, work.id, origin))

        val unknown = Profiles.Profile("third", "https://gateway.example/p/third", "enc:t")
        assertNull("a profile with no record sends no certificate", MtlsConfig.getAlias(prefs, unknown.id, origin))
        assertEquals(MtlsConfig.Reason.NO_ALIAS,
            MtlsConfig.applyIfConfigured(FakeHttps(), "https://gateway.example/", prefs, unknown.id))
    }

    @Test fun activeApplyUsesTheActiveProfilesRecordAndFailsClosed() {
        setup(home, work, active = "home")
        MtlsConfig.setAlias(prefs, home.id, origin, "first")

        val h = FakeHttps()
        assertNull(MtlsConfig.applyIfConfigured(h, "https://gateway.example/", prefs, home.id))
        assertNotNull(h.applied)
        assertEquals("close", h.connection)
        val snap = MtlsConfig.currentSnapshot()!!
        assertEquals(home.id, snap.profileId)
        assertEquals(origin, snap.origin)
        assertEquals("first", snap.alias)

        // Switching to work with no record must not reuse home's certificate.
        prefs.edit().putString(Profiles.PREF_ACTIVE, "work").putString(Profiles.K_ID, work.id).apply()
        assertEquals(MtlsConfig.Reason.NO_ALIAS,
            MtlsConfig.applyIfConfigured(FakeHttps(), "https://gateway.example/", prefs, work.id))
        assertNull(MtlsConfig.currentSnapshot()!!.alias)
    }

    @Test fun legacyAliasMigratesOnceToTheActiveProfileAndIsConsumed() {
        setup(home, work, active = "home")
        prefs.edit().putString(MtlsConfig.PREF_PREFIX + origin.key, "first").apply()

        // A non-active profile cannot claim the legacy alias, but also must not consume it.
        assertNull(MtlsConfig.getAlias(prefs, work.id, origin))
        assertTrue(prefs.contains(MtlsConfig.PREF_PREFIX + origin.key))

        // The active profile migrates it into its explicit record, and the legacy key is gone.
        assertEquals("first", MtlsConfig.getAlias(prefs, home.id, origin))
        assertNull(prefs.getString(MtlsConfig.PREF_PREFIX + origin.key, null))
        assertEquals("first", MtlsConfig.getAlias(prefs, home.id, origin))
        assertNull("another profile never inherits the migrated alias",
            MtlsConfig.getAlias(prefs, work.id, origin))
    }

    @Test fun migrateLegacyMovesEveryOriginToTheGivenProfileAndRemovesLegacyKeys() {
        setup(home, work, active = "home")
        val other = MtlsConfig.Origin("other.example", 8443)
        prefs.edit()
            .putString(MtlsConfig.PREF_PREFIX + origin.key, "first")
            .putString(MtlsConfig.PREF_PREFIX + other.key, "second")
            .putString(MtlsConfig.PREF_PREFIX + MtlsConfig.Origin("2001:db8::1", 9000).key, "third")
            .apply()

        // A non-active profile is refused: no record is created and the legacy key survives
        // for the active profile.
        assertEquals(0, MtlsConfig.migrateLegacy(prefs, work.id))
        assertEquals("first", prefs.getString(MtlsConfig.PREF_PREFIX + origin.key, null))
        assertNull(MtlsConfig.getAlias(prefs, work.id, origin))

        assertEquals(3, MtlsConfig.migrateLegacy(prefs, home.id))
        assertEquals("first", MtlsConfig.getAlias(prefs, home.id, origin))
        assertEquals("second", MtlsConfig.getAlias(prefs, home.id, other))
        assertEquals("third", MtlsConfig.getAlias(prefs, home.id, MtlsConfig.Origin("2001:db8::1", 9000)))
        assertNull(MtlsConfig.getAlias(prefs, work.id, origin))
        // Idempotent: nothing left to migrate.
        assertEquals(0, MtlsConfig.migrateLegacy(prefs, home.id))
    }

    @Test fun seedOnSaveCreatesAnExplicitRecordEvenWhenThereWasNone() {
        setup(home, work, active = "home")
        assertFalse(MtlsConfig.hasRecord(prefs, home.id, origin))

        MtlsConfig.seedOnSave(prefs, home.id, origin, "first")
        assertTrue(MtlsConfig.hasRecord(prefs, home.id, origin))
        assertEquals("first", MtlsConfig.getAlias(prefs, home.id, origin))

        // An existing record is never overwritten by a later save.
        MtlsConfig.seedOnSave(prefs, home.id, origin, "second")
        assertEquals("first", MtlsConfig.getAlias(prefs, home.id, origin))

        // No alias + no legacy seeds an explicit "none" record: no later legacy fallback can win.
        MtlsConfig.seedOnSave(prefs, work.id, origin, null)
        assertTrue(MtlsConfig.hasRecord(prefs, work.id, origin))
        assertNull(MtlsConfig.getAlias(prefs, work.id, origin))
    }

    @Test fun seedOnSaveForNonActiveProfileNeverConsumesTheLegacyAlias() {
        setup(home, work, active = "home")
        prefs.edit().putString(MtlsConfig.PREF_PREFIX + origin.key, "legacy").apply()
        // A non-active profile may get its explicit record, but not the legacy certificate.
        MtlsConfig.seedOnSave(prefs, work.id, origin, null)
        assertTrue(MtlsConfig.hasRecord(prefs, work.id, origin))
        assertNull(MtlsConfig.getAlias(prefs, work.id, origin))
        assertEquals("legacy", prefs.getString(MtlsConfig.PREF_PREFIX + origin.key, null))
        // The active profile still receives the legacy alias, once, and consumes the key.
        assertEquals("legacy", MtlsConfig.getAlias(prefs, home.id, origin))
        assertNull(prefs.getString(MtlsConfig.PREF_PREFIX + origin.key, null))
    }

    @Test fun saveAndSeedUsesOnlyTheResolvedWriteAliasForWriteClearAndAddressChange() {
        setup(home, work, active = "home")
        val a = MtlsConfig.Origin("gateway-a.example", 443)
        val b = MtlsConfig.Origin("gateway-b.example", 443)

        // Write: the explicit choice for this origin is stored and seeded.
        val write = MtlsConfig.saveAndSeed(prefs, home.id, a, a, "first", a)
        assertTrue(write is MtlsConfig.SaveAlias.Write)
        assertEquals("first", MtlsConfig.getAlias(prefs, home.id, a))

        // Clear: an explicit empty record, never a delete that could later resurrect legacy.
        val clear = MtlsConfig.saveAndSeed(prefs, home.id, a, a, null, a)
        assertEquals(MtlsConfig.SaveAlias.Write(null), clear)
        assertTrue(MtlsConfig.hasRecord(prefs, home.id, a))
        assertNull(MtlsConfig.getAlias(prefs, home.id, a))

        // Address change: A's on-screen alias is not carried to B; B gets explicit none.
        MtlsConfig.setAlias(prefs, home.id, a, "first")
        val changed = MtlsConfig.saveAndSeed(prefs, home.id, a, a, "first", b)
        assertEquals(MtlsConfig.SaveAlias.Write(null), changed)
        assertTrue(MtlsConfig.hasRecord(prefs, home.id, b))
        assertNull(MtlsConfig.getAlias(prefs, home.id, b))
        assertEquals("first", MtlsConfig.getAlias(prefs, home.id, a))
    }

    @Test fun chooseForBThenRevertToAIsLeaveAndNeverWritesBsCertificateToA() {
        setup(home, work, active = "home")
        val a = MtlsConfig.Origin("gateway-a.example", 443)
        val b = MtlsConfig.Origin("gateway-b.example", 443)
        // A has no existing record: the old raw-alias seed would have written B's choice
        // under A here. Leave resolves to null, so A gets an explicit none instead.
        val rule = MtlsConfig.saveAndSeed(prefs, home.id, a, b, "chosen-for-b", a)
        assertEquals(MtlsConfig.SaveAlias.Leave, rule)
        assertTrue(MtlsConfig.hasRecord(prefs, home.id, a))
        assertNull(MtlsConfig.getAlias(prefs, home.id, a))

        // With a legacy alias on the reverted origin, Leave seeds the migrated legacy value,
        // not the on-screen certificate that was chosen for B.
        val c = MtlsConfig.Origin("gateway-c.example", 443)
        prefs.edit().putString(MtlsConfig.PREF_PREFIX + c.key, "legacy-for-c").apply()
        val legacyRule = MtlsConfig.saveAndSeed(prefs, home.id, c, b, "chosen-for-b", c)
        assertEquals(MtlsConfig.SaveAlias.Leave, legacyRule)
        assertEquals("legacy-for-c", MtlsConfig.getAlias(prefs, home.id, c))
        assertNull(prefs.getString(MtlsConfig.PREF_PREFIX + c.key, null))
    }

    @Test fun connectionSnapshotCarriesProfileOriginAliasAndGenerationAndResetsOnSwitch() {
        setup(home, work, active = "home")
        MtlsConfig.setAlias(prefs, home.id, origin, "first")
        val g0 = MtlsConfig.generation()
        val snap = MtlsConfig.snapshotFor(home.id, "https://gateway.example/v1/models", prefs)
        assertEquals(home.id, snap.profileId)
        assertEquals(origin, snap.origin)
        assertEquals("first", snap.alias)
        assertEquals(g0, snap.generation)

        val g1 = MtlsConfig.resetForProfileSwitch(work.id)
        assertTrue(g1 > g0)
        assertEquals(g1, MtlsConfig.generation())
        val next = MtlsConfig.currentSnapshot()!!
        assertEquals(work.id, next.profileId)
        assertEquals(g1, next.generation)
        assertNull(next.alias)
        // A factory cached for the old generation is not kept across the switch.
        val old = MtlsConfig.snapshotFor(home.id, "https://gateway.example/", prefs)
        assertTrue(old.generation == g1)
        MtlsConfig.setAlias(prefs, work.id, origin, "second")
        assertNotNull(MtlsConfig.getSocketFactory(origin, "second", profileId = work.id))
        MtlsConfig.resetForProfileSwitch(home.id)
        assertEquals(g1 + 1, MtlsConfig.generation())
    }

    @Test fun applyIfConfiguredRejectsAStaleProfileGenerationBeforeAnySideEffect() {
        setup(home, work, active = "home")
        val stale = MtlsConfig.resetForProfileSwitch(home.id)
        val current = MtlsConfig.resetForProfileSwitch(work.id)
        // A stale request must not consume a pending legacy alias or stamp the snapshot.
        prefs.edit().putString(MtlsConfig.PREF_PREFIX + origin.key, "legacy").apply()

        val conn = FakeHttps()
        assertEquals(MtlsConfig.Reason.PROFILE_SWITCHED,
            MtlsConfig.applyIfConfigured(conn, "https://gateway.example/", prefs, home.id, stale))
        assertNull("a stale generation never attaches a socket factory", conn.applied)
        assertEquals(MtlsConfig.Reason.PROFILE_SWITCHED, MtlsConfig.failureFor(origin))
        assertEquals("legacy alias survives a stale request",
            "legacy", prefs.getString(MtlsConfig.PREF_PREFIX + origin.key, null))
        assertFalse("no explicit record is created for a stale request",
            MtlsConfig.hasRecord(prefs, home.id, origin))
        val snap = MtlsConfig.currentSnapshot()!!
        assertEquals("the stale request does not overwrite the snapshot", work.id, snap.profileId)
        assertEquals(current, snap.generation)

        // Under the current generation the same profile migrates the legacy alias normally.
        MtlsConfig.setAlias(prefs, home.id, origin, "first")
        assertNull(MtlsConfig.applyIfConfigured(FakeHttps(), "https://gateway.example/", prefs, home.id, current))
    }

    @Test fun staleGenerationProbeSendsNoRequestAndOnlyTheCurrentGenerationDoes() {
        setup(home, work, active = "home")
        TestServer { _, w -> w.send(200, "OK", "{\"data\":[]}") }.use { srv ->
            val stale = MtlsConfig.resetForProfileSwitch(home.id)
            val current = MtlsConfig.resetForProfileSwitch(work.id)
            assertTrue(current > stale)

            val ping = GatewayProbe.ping(srv.url + "/v1/models", "secret", prefs, home.id, stale)
            assertTrue("a stale ping probe is fenced", ping.fenced)
            assertEquals(MtlsConfig.Reason.PROFILE_SWITCHED.token, ping.error)
            assertEquals("a stale ping probe sends no request", 0, srv.requests.size)

            val stream = GatewayProbe.stream(srv.url + "/v1/responses", "secret", prefs, home.id, stale)
            assertTrue("a stale stream probe is fenced", stream.fenced)
            assertEquals(MtlsConfig.Reason.PROFILE_SWITCHED.token, stream.error)
            assertEquals("neither stale probe leg reaches the gateway", 0, srv.requests.size)

            val live = GatewayProbe.ping(srv.url + "/v1/models", "secret", prefs, work.id, current)
            assertFalse("the current generation is not fenced", live.fenced)
            assertEquals(200, live.code)
            assertEquals(1, srv.requests.size)
            assertEquals("Bearer secret", srv.requests.single().header("Authorization"))
            assertEquals("close", srv.requests.single().header("Connection"))
        }
    }

    @Test fun legacyMigrationPinsTheFallbackIdBeforeFirstSeedAndHostNameAdoption() {
        val p = FakeSharedPreferences()
        val url = "https://gateway.example"
        val o = MtlsConfig.originOf(url)!!
        // No PREF_LIST, no K_ID, blank agent_name: the startup id is the deterministic fallback.
        p.edit()
            .putString(Profiles.K_URL, url)
            .putString(MtlsConfig.PREF_PREFIX + o.key, "legacy")
            .apply()
        val startupId = Profiles.activeId { p.getString(it, "").orEmpty() }
        assertEquals(Profiles.idFor("Default", url), startupId)

        assertEquals(1, MtlsConfig.migrateLegacy(p, startupId))
        assertEquals("the migrated fallback id is persisted as the live copy",
            startupId, p.getString(Profiles.K_ID, null))

        // A probe adopts the host-derived name before the first profile is seeded.
        p.edit().putString(Profiles.K_AGENT, "hosted-agent").apply()
        assertEquals(startupId, Profiles.activeId { p.getString(it, "").orEmpty() })
        val seedName = p.getString(Profiles.K_AGENT, "").orEmpty().ifBlank { "Default" }
            .take(Profiles.NAME_MAX)
        val first = Profiles.fromPrefs(seedName) { p.getString(it, "").orEmpty() }
        assertEquals(startupId, first.id)
        assertEquals("the migrated certificate is reachable by the seeded profile",
            "legacy", MtlsConfig.getAlias(p, first.id, o))
        assertNull(p.getString(MtlsConfig.PREF_PREFIX + o.key, null))
    }

    @Test fun savedAddressEditIsScopedToTheProfileRecordNotTheDevice() {
        setup(home, work, active = "home")
        MtlsConfig.setAlias(prefs, home.id, origin, "first")
        MtlsConfig.setAlias(prefs, work.id, origin, "second")
        val a = MtlsConfig.Origin("a.example", 443)
        val b = MtlsConfig.Origin("b.example", 443)
        MtlsConfig.setAlias(prefs, home.id, a, "first")
        MtlsConfig.setAlias(prefs, work.id, a, "second")

        // Saving home's address edit on B writes only home's record; work keeps a.example.
        val rule = MtlsConfig.saveAlias(a, b, "renewed", b) as MtlsConfig.SaveAlias.Write
        MtlsConfig.setAlias(prefs, home.id, b, rule.alias)
        assertTrue(MtlsConfig.hasRecord(prefs, home.id, b))
        assertEquals("renewed", MtlsConfig.getAlias(prefs, home.id, b))
        assertEquals("second", MtlsConfig.getAlias(prefs, work.id, a))
        assertNull("work did not inherit home's a.example record", MtlsConfig.getAlias(prefs, work.id, b))
    }
}
