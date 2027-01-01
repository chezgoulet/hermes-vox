package com.hermesvox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * #514 call-site and classification checks for the larger TLS surface.
 *
 * Every request path is classified explicitly:
 *  * gateway paths (Entity/SessionsClient, ProfileDialogs, VoiceController probes) carry the
 *    per-profile client certificate and `Connection: close`;
 *  * the profile fetches/posts use the active profile's id, while each candidate `probeOnce`
 *    uses that candidate's own id;
 *  * RemoteStt is another service: it keeps the per-origin server trust but never presents
 *    the gateway's client certificate;
 *  * ModelDownloader fetches public model archives: it uses neither client certificates nor
 *    an approved gateway server certificate.
 */
class ProfileMtlsWiringTest {
    private val root = File("src/main/java/com/hermesvox")
    private fun src(rel: String) = File(root, rel).readText()

    @Test fun profileDialogsUsesTheRightProfileForActiveRequestsAndCandidateProbes() {
        val dialogs = src("ProfileDialogs.kt")
        assertTrue(dialogs.contains("private fun gateway(url: String, profileId: String): HttpURLConnection"))
        assertTrue(dialogs.contains("c.setRequestProperty(\"Connection\", \"close\")"))
        assertTrue(dialogs.contains("MtlsConfig.applyIfConfigured(c, url, prefs, profileId)"))
        assertTrue("active fetch/post captures the active profile id",
            dialogs.contains("val activeId = Profiles.activeId"))
        assertTrue(dialogs.contains("fetch(base, key, scope, activeId)"))
        assertTrue(dialogs.contains("ask(base, key, model, activeId)"))
        assertTrue("probeOnce selects the candidate's own profile id, not the active one",
            dialogs.contains("private fun probeOnce(profileId: String, url: String, key: String)"))
        assertTrue(dialogs.contains("val c = gateway(url, profileId)"))
        assertTrue(dialogs.contains("probeOnce = { probe, url, key -> probeOnce(probe.profileId, url, key) }"))
        assertTrue("reprobe builds the saved row's Probe with its stable id",
            dialogs.contains("profileId = Profiles.withId(p).id"))
        assertFalse("probeOnce must not call the device-wide 2-arg alias path",
            dialogs.contains("MtlsConfig.applyIfConfigured(c, url)"))
    }

    @Test fun candidateProbesCarryDistinctProfileIdsForTwoProfilesOnOneOrigin() {
        val base = "https://gw.example"
        val local = listOf(
            Profiles.Profile("home", "$base/p/home", "enc:h"),
            Profiles.Profile("work", "$base/p/work", "enc:w"),
        )
        val served = listOf(HostProfiles.Served("home", true), HostProfiles.Served("work"), HostProfiles.Served("lab"))
        val probes = ProfilesAsk.probes(base, served, local, "enc:h")
        assertEquals(local[0].id, probes.first { it.name == "home" }.profileId)
        assertEquals(local[1].id, probes.first { it.name == "work" }.profileId)
        assertEquals(Profiles.idFor("lab", "$base/p/lab"), probes.first { it.name == "lab" }.profileId)
        assertNotEquals(probes[0].profileId, probes[1].profileId)
        // Two saved profiles with the same origin still keep separate ids.
        val same = listOf(
            Profiles.Profile("home", "$base/p/home", "enc:h"),
            Profiles.Profile("work", "$base/p/work", "enc:w"),
        )
        val p2 = ProfilesAsk.probes(base, served.take(2), same, "enc:h")
        assertNotEquals(p2[0].profileId, p2[1].profileId)
        assertEquals(same[0].id, p2[0].profileId)
        assertEquals(same[1].id, p2[1].profileId)
    }

    @Test fun entityAndVoiceProbesCarryTheProfileTlsPathAndConnectionClose() {
        val entity = src("core/Entity.kt")
        assertTrue(entity.contains("MtlsConfig.applyIfConfigured("))
        assertTrue(entity.contains("profileId = profileId, expectedGeneration = generation"))
        assertTrue(entity.contains("Reason.PROFILE_SWITCHED"))
        assertTrue(entity.contains("c.setRequestProperty(\"Connection\", \"close\")"))
        val entitySession = src("EntitySession.kt")
        assertTrue("EntitySession captures the profile id while the session is built",
            entitySession.contains("profileId: String = Profiles.activeId(pref)"))
        assertTrue("EntitySession captures the connection generation while the session is built",
            entitySession.contains("generation: Long = MtlsConfig.generation()"))
        val voice = src("VoiceController.kt")
        val probe = voice.substringAfter("fun probeConnection(").substringBefore("fun testConnectionAsync(")
        assertTrue("the probe captures the active profile id at start",
            probe.contains("val probeProfileId = Profiles.activeId"))
        assertTrue("the probe captures the connection generation at start",
            probe.contains("val probeGeneration = com.hermesvox.core.MtlsConfig.generation()"))
        assertTrue("both probe legs delegate to the fenced transport",
            probe.contains("com.hermesvox.core.GatewayProbe.ping(") &&
                probe.contains("com.hermesvox.core.GatewayProbe.stream("))
        assertTrue("a fenced probe leg aborts instead of continuing to headers/response",
            probe.contains("var fenced = ping.fenced") &&
                probe.contains("if (includeStream && !fenced)") &&
                probe.contains("fenced = stream.fenced") &&
                probe.contains("if (fenced) ConnectionPhase.Probe.BLOCKED"))
        assertFalse("the probe must not open raw connections that bypass the fence",
            probe.contains("openConnection()"))
        val probeTransport = src("core/GatewayProbe.kt")
        assertEquals("the fenced opener applies TLS explicitly for the captured profile/generation", 1,
            Regex("MtlsConfig\\.applyIfConfigured\\(c, url, prefs, profileId, generation\\)")
                .findAll(probeTransport).count())
        assertFalse("the probe must not use the ambient two-argument TLS path",
            probeTransport.contains("MtlsConfig.applyIfConfigured(c, url)"))
        assertTrue("both probe legs open through the fenced opener",
            probeTransport.contains("openFenced(url, prefs, profileId, generation)"))
        assertTrue("the fenced opener closes its connection",
            probeTransport.contains("c.setRequestProperty(\"Connection\", \"close\")"))
        val fence = probeTransport.substringAfter("private fun openFenced(")
            .substringBefore("val c = URL(url).openConnection()")
        assertTrue("the generation fence runs before openConnection",
            fence.contains("generation != MtlsConfig.generation()") &&
                fence.contains("MtlsConfig.Reason.PROFILE_SWITCHED"))
        assertTrue("a stale applyIfConfigured result aborts the leg",
            probeTransport.contains("reason == MtlsConfig.Reason.PROFILE_SWITCHED"))
    }

    @Test fun sessionsClientIsClassifiedAsAGatewayClientThroughEntity() {
        val sessions = src("SessionsClient.kt")
        assertTrue("SessionsClient uses the shared gateway opener (per-profile mTLS + close)",
            sessions.contains("Entity.open(\"GET\", url, Entity.headers(key, \"\"),"))
        assertFalse("SessionsClient must not open raw connections that bypass TLS/profile binding",
            sessions.contains("openConnection()"))
        assertFalse(sessions.contains("MtlsConfig"))
    }

    @Test fun remoteSttIsClassifiedAsASeparateServiceNotTheGateway() {
        val stt = src("RemoteStt.kt")
        assertTrue("remote STT keeps per-origin server trust",
            stt.contains("ServerTrust.applyIfConfigured(c, url, prefs)"))
        assertFalse("the gateway's client certificate must not be sent to the STT server",
            stt.contains("MtlsConfig"))
    }

    @Test fun modelDownloaderIsClassifiedAsPublicModelTraffic() {
        val dl = src("ModelDownloader.kt")
        assertTrue("model downloads still use their own raw ranged transfer",
            dl.contains("openConnection() as HttpURLConnection"))
        assertFalse("public model archives never receive gateway client certificates",
            dl.contains("MtlsConfig"))
        assertFalse("public model archives never use a gateway server-certificate approval",
            dl.contains("ServerTrust"))
    }

    @Test fun connectionOwnershipIsRequiredNotDerivedAmbiently() {
        val mtls = src("core/MtlsConfig.kt")
        val apply = mtls.substringAfter("fun applyIfConfigured(").substringBefore("fun notePicked(")
        assertFalse("applyIfConfigured must require profileId, not default to the active profile",
            apply.contains("profileId: String?") || apply.contains("profileId: String = \"\""))
        assertFalse("applyIfConfigured must not derive the active profile",
            apply.contains("activeProfileId("))
        val factory = mtls.substringAfter("fun getSocketFactory(").substringBefore("fun applyIfConfigured(")
        assertFalse("getSocketFactory must require profileId, not default to blank/null",
            factory.contains("profileId: String?") || factory.contains("profileId: String = \"\""))
        val entity = src("core/Entity.kt")
        assertFalse("Entity.open must require profileId and generation", entity.contains("profileId: String?"))
        for (file in listOf(
            "core/Entity.kt", "core/HermesSession.kt", "core/GatewayClient.kt",
            "core/ResponsesClient.kt", "SessionsClient.kt", "EntitySession.kt",
        )) {
            val text = src(file)
            assertFalse("$file must not default profileId to null/empty",
                text.contains("profileId: String?") || text.contains("profileId: String = \"\""))
            assertFalse("$file must not default generation to null",
                Regex("(?<![A-Za-z])generation: Long\\? = null").containsMatchIn(text))
        }
    }

    @Test fun settingsEntityDialogBindsCertificatesToTheActiveProfileAndSeedsOnSave() {
        val settings = src("SettingsActivity.kt")
        assertTrue(settings.contains("val profileId = Profiles.activeId"))
        assertTrue(settings.contains("MtlsConfig.getAlias(prefs, profileId,"))
        assertTrue(settings.contains("MtlsConfig.saveAndSeed("))
        assertTrue("the dialog must not seed the raw on-screen alias",
            !settings.contains("seedOnSave("))
        assertTrue(settings.contains("putString(Profiles.K_ID, profileId)"))
        val mtls = src("core/MtlsConfig.kt")
        assertTrue(mtls.contains("fun saveAndSeed("))
        assertTrue(mtls.contains("setAlias(prefs, profileId, finalOrigin, rule.alias)"))
        assertTrue(mtls.contains("seedOnSave(prefs, profileId, finalOrigin, resolved, allowLegacy = finalOrigin == initialOrigin)"))
        assertFalse("the ambient two-argument alias overloads must be gone",
            mtls.contains("fun getAlias(prefs: SharedPreferences, origin: Origin)"))
        assertFalse(mtls.contains("fun setAlias(prefs: SharedPreferences, origin: Origin"))
        val main = src("MainActivity.kt")
        assertFalse(main.contains("PREF_ACTIVE_ID"))
        assertTrue(main.contains("MtlsConfig.resetForProfileSwitch(incoming.id)"))
        assertTrue(main.contains("Profiles.syncAway(left, live"))
    }
}
