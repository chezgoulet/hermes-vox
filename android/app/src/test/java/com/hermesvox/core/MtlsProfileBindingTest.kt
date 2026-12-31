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

    @Test fun seedOnSaveMigratesLegacyIfPresentButProfileIsNotActive() {
        setup(home, work, active = "home")
        prefs.edit().putString(MtlsConfig.PREF_PREFIX + origin.key, "legacy").apply()
        MtlsConfig.seedOnSave(prefs, work.id, origin, null)
        assertEquals("legacy", MtlsConfig.getAlias(prefs, work.id, origin))
        assertNull(prefs.getString(MtlsConfig.PREF_PREFIX + origin.key, null))
        // The active home profile did not silently get the same legacy certificate.
        assertNull(MtlsConfig.getAlias(prefs, home.id, origin))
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
