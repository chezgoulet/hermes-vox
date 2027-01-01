package com.hermesvox.core

import com.hermesvox.Profiles
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.Collections
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory

/**
 * The approved server certificate over the production path: [Entity.open] against a real
 * `SSLServerSocket`, with only the preferences faked (#629).
 *
 * The test JVM's own trust store holds `system-ca` and nothing else, so `user`, `unknown` and
 * `expired` (tls/server-trust.p12) are servers "the phone" does not trust, and `system` is one it
 * does. tls/server-trust-edge.p12 adds expired and not-yet-valid anchors and servers.
 */
class ServerTrustTest {
    private val prefs = FakeSharedPreferences()
    private fun active(): String = Profiles.activeId { prefs.getString(it, "").orEmpty() }
    private val lines = Collections.synchronizedList(mutableListOf<String>())
    private val servers = mutableListOf<Server>()

    @Before fun setUp() {
        MtlsConfig.setPrefsForTest(prefs)
        MtlsConfig.setProviderForTest(TestKeyProvider())
        ServerTrust.logSink = { lines += it }
    }

    @After fun tearDown() {
        servers.forEach { it.socket.close() }
        MtlsConfig.setProviderForTest(null)
        MtlsConfig.setPrefsForTest(null)
        MtlsConfig.setLogSinkForTest(null)
        ServerTrust.logSink = null
    }

    // ---- fixtures ---------------------------------------------------------------------

    private val store by lazy { keyStore("/tls/server-trust.p12") }
    private val edgeStore by lazy { keyStore("/tls/server-trust-edge.p12") }
    private fun cert(alias: String): X509Certificate {
        val fromPrimary = store.getCertificate(alias)
        if (fromPrimary != null) return fromPrimary as X509Certificate
        return edgeStore.getCertificate(alias) as X509Certificate
    }

    private fun keyStore(resource: String): KeyStore = KeyStore.getInstance("PKCS12").apply {
        ServerTrustTest::class.java.getResourceAsStream(resource).use { load(it, PASSWORD) }
    }

    /** Serves [alias]'s certificate; each connection records its request line and client. */
    private inner class Server(
        alias: String,
        address: String,
        clientAuth: Boolean,
        val redirect: String?,
        source: KeyStore,
    ) {
        val requests: MutableList<String> = Collections.synchronizedList(mutableListOf())
        @Volatile var client: String? = null
        val socket: SSLServerSocket

        init {
            val keys = KeyStore.getInstance("PKCS12").apply {
                load(null, null)
                setKeyEntry("s", source.getKey(alias, PASSWORD), PASSWORD, source.getCertificateChain(alias))
            }
            val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, PASSWORD) }
            val clients = KeyStore.getInstance("PKCS12").apply {
                load(null, null)
                setCertificateEntry("c", keyStore("/tls/client-identities.p12").getCertificate("first"))
            }
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(clients) }
            val ctx = SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, tmf.trustManagers, null) }
            socket = ctx.serverSocketFactory.createServerSocket(0, 8, InetAddress.getByName(address)) as SSLServerSocket
            socket.needClientAuth = clientAuth
            Thread({ while (!socket.isClosed) accept() }, "server-trust-test").apply { isDaemon = true }.start()
        }

        private fun accept() = try {
            (socket.accept() as SSLSocket).use { s ->
                s.soTimeout = 5000
                s.startHandshake()
                if (socket.needClientAuth) client = (s.session.peerCertificates[0] as X509Certificate).subjectX500Principal.name
                val request = s.inputStream.bufferedReader(Charsets.ISO_8859_1)
                requests += request.readLine().orEmpty()
                while (!request.readLine().isNullOrEmpty()) { /* headers */ }
                val head = if (redirect != null && requests.size == 1) "302 Found\r\nLocation: https://$redirect:${socket.localPort}/x" else "200 OK"
                s.outputStream.write("HTTP/1.1 $head\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            }
        } catch (_: Exception) { /* a refused handshake is the point of most of these tests */ }
    }

    private fun server(
        alias: String,
        address: String = "localhost",
        clientAuth: Boolean = false,
        redirect: String? = null,
        source: KeyStore = store,
    ) = Server(alias, address, clientAuth, redirect, source).also { servers += it }

    private fun url(s: Server, host: String = "localhost") = "https://$host:${s.socket.localPort}/v1/models"
    private fun origin(s: Server, host: String = "localhost") = MtlsConfig.originOf(url(s, host))!!
    private fun trust(s: Server, vararg aliases: String, host: String = "localhost") =
        ServerTrust.save(prefs, origin(s, host), aliases.map { cert(it) })

    private fun get(url: String): Int {
        val c = Entity.open("GET", url, mapOf("Authorization" to "Bearer secret"), 5000, 5000, active(), MtlsConfig.generation())
        try { return c.responseCode } finally { c.disconnect() }
    }

    private fun failure(url: String): IOException = try {
        get(url)
        throw AssertionError("the connection must be refused: $url")
    } catch (e: IOException) { e }

    private fun refusal(e: Throwable): ServerTrust.Refusal? =
        generateSequence(e) { it.cause }.firstNotNullOfOrNull { it as? ServerTrust.Refusal }

    private fun assertRefused(s: Server, reason: ServerTrust.Reason, host: String = "localhost") {
        val e = failure(url(s, host))
        assertEquals("$e", reason, refusal(e)?.reason)
        assertEquals(reason, ServerTrust.failureFor(origin(s, host)))
        assertTrue("no request may be sent to a refused server", s.requests.isEmpty())
    }

    // ---- what it lets in ----------------------------------------------------------------

    @Test fun aPrivateCaIsRefusedUntilApprovedForItsOrigin() {
        val s = server("user")
        val e = failure(url(s))
        assertNull(refusal(e))
        assertTrue(ServerTrust.explain(e)!!.contains("does not trust"))

        trust(s, "user-ca")
        assertEquals(200, get(url(s)))

        // The same certificate on another port is another origin, and nobody approved that one.
        assertNull(refusal(failure(url(server("user")))))

        ServerTrust.save(prefs, origin(s), emptyList())
        failure(url(s))
    }

    @Test fun theServersOwnCertificateIsAnExactPin() {
        val s = server("user")
        trust(s, "user")
        assertEquals(200, get(url(s)))

        val other = server("unknown")
        trust(other, "user")
        assertRefused(other, ServerTrust.Reason.NOT_TRUSTED)
    }

    @Test fun aBundleTrustsEachCertificateInIt() {
        val s = server("user")
        trust(s, "unknown-ca", "user-ca")
        assertEquals(200, get(url(s)))
    }

    @Test fun aWrongFingerprintIsNotApproval() {
        // Approving the wrong certificate (its SHA-256 differs from the server's) is refused;
        // fingerprintMatches is the rule the approval dialog's comparison rests on.
        val s = server("user")
        val serverCert = cert("user")
        val otherCert = cert("unknown-ca")
        assertTrue(ServerTrust.fingerprintMatches(serverCert, ServerTrust.fingerprint(serverCert)))
        assertTrue(ServerTrust.fingerprintMatches(serverCert, ServerTrust.fingerprint(serverCert).replace(":", "").lowercase()))
        assertFalse(ServerTrust.fingerprintMatches(serverCert, ServerTrust.fingerprint(otherCert)))
        assertFalse(ServerTrust.fingerprintMatches(serverCert, ""))
        trust(s, "unknown-ca")
        assertRefused(s, ServerTrust.Reason.NOT_TRUSTED)
    }

    @Test fun itComposesWithAClientCertificate() {
        val s = server("user", clientAuth = true)
        MtlsConfig.setAlias(prefs, active(), origin(s), "first")
        failure(url(s))
        trust(s, "user-ca")
        assertEquals(200, get(url(s)))
        assertEquals("CN=first-client", s.client)
        // ...and the client certificate does not loosen the server check.
        trust(s, "unknown-ca")
        val e = failure(url(s))
        assertEquals(ServerTrust.Reason.NOT_TRUSTED, refusal(e)?.reason)
    }

    @Test fun aProbeAndALiveRequestUseTheSameApprovedTrust() {
        val s = server("user", clientAuth = true)
        val o = origin(s)
        MtlsConfig.setAlias(prefs, active(), o, "first")
        // Probe-style GET /v1/models and the live /v1/responses route both go through
        // Entity.open -> MtlsConfig.applyIfConfigured -> ServerTrust, with the same client cert.
        assertNull(refusal(failure(url(s))))
        trust(s, "user-ca")
        assertEquals(200, get(url(s)))
        val probeConn = Entity.open("GET", url(s), mapOf("Authorization" to "Bearer secret"), 5000, 5000, active(), MtlsConfig.generation())
        try { assertEquals(200, probeConn.responseCode) } finally { probeConn.disconnect() }
        assertEquals("CN=first-client", s.client)
        assertTrue(s.requests.size >= 2)
        // Source wiring: every app connection path applies the origin's TLS choices, and the
        // probe path is one of them.
        val root = File("src/main/java")
        val sources = root.walkTopDown().filter { it.extension == "kt" }.toList()
        assertTrue(sources.isNotEmpty())
        val opened = sources.filter { it.name != "ModelDownloader.kt" }.flatMap { file ->
            val text = file.readLines()
            text.indices.filter { "openConnection()" in text[it] }.map { i ->
                "${file.name}:${i + 1}" to text.subList(i, minOf(i + 4, text.size)).any { "applyIfConfigured(" in it }
            }
        }
        assertTrue(opened.size >= 5)
        assertEquals(emptyList<String>(), opened.filterNot { it.second }.map { it.first })
        val voice = File("src/main/java/com/hermesvox/VoiceController.kt").readText()
        val probeSrc = voice.substringAfter("fun probeConnection(").substringBefore("fun testConnectionAsync(")
        assertTrue("the probe's ping leg applies the origin trust",
            probeSrc.contains("MtlsConfig.applyIfConfigured(\n                    c, u, probePrefs, probeProfileId, probeGeneration)"))
        assertEquals("both probe legs apply the origin trust", 2,
            Regex("MtlsConfig\\.applyIfConfigured\\(\\s*c, u, probePrefs, probeProfileId, probeGeneration\\)").findAll(probeSrc).count())
    }

    // ---- what it refuses -------------------------------------------------------------------

    @Test fun anotherCaIsRefusedByNameAndLoggedOnce() {
        val s = server("user")
        trust(s, "unknown-ca")
        assertRefused(s, ServerTrust.Reason.NOT_TRUSTED)
        assertEquals("Server certificate does not match the one you trusted for ${origin(s).key}",
            ServerTrust.explain(failure(url(s))))
        assertEquals(listOf("event=server-trust state=refused reason=server-cert-mismatch host=${origin(s).key}"), lines)
    }

    @Test fun theSystemStoreIsNotAFallback() {
        val s = server("system")
        assertEquals(200, get(url(s)))
        s.requests.clear()
        trust(s, "user-ca")
        assertRefused(s, ServerTrust.Reason.NOT_TRUSTED)
    }

    @Test fun anExpiredServerIsRefusedEvenWhenPinned() {
        val s = server("expired")
        trust(s, "user-ca")
        assertRefused(s, ServerTrust.Reason.EXPIRED)
        trust(s, "expired")
        assertRefused(s, ServerTrust.Reason.EXPIRED)
        assertFalse(ServerTrust.isCurrent(cert("expired")))
    }

    @Test fun anExpiredAnchorIsRefused() {
        val s = server("expired-by-ca", source = edgeStore)
        trust(s, "expired-ca")
        assertRefused(s, ServerTrust.Reason.EXPIRED)
        assertFalse(ServerTrust.isCurrent(cert("expired-ca")))
        assertTrue("the leaf itself is still in date", ServerTrust.isCurrent(cert("expired-by-ca")))
    }

    @Test fun aNotYetValidServerOrAnchorIsRefused() {
        val s = server("future", source = edgeStore)
        trust(s, "future-ca")
        assertRefused(s, ServerTrust.Reason.EXPIRED)
        trust(s, "future")
        assertRefused(s, ServerTrust.Reason.EXPIRED)
        assertFalse(ServerTrust.isCurrent(cert("future")))
        assertFalse(ServerTrust.isCurrent(cert("future-ca")))
    }

    @Test fun theHostNameIsStillVerified() {
        // The certificate names localhost and 127.0.0.1. This is neither.
        val s = server("user", address = "127.0.0.2")
        for (approved in listOf("user-ca", "user")) {
            trust(s, approved, host = "127.0.0.2")
            val e = failure(url(s, "127.0.0.2"))
            assertNull("the certificate matches; only the name is wrong: $e", refusal(e))
            assertTrue(ServerTrust.explain(e)!!, ServerTrust.explain(e)!!.contains("different host name"))
        }
        assertTrue(s.requests.isEmpty())
    }

    @Test fun aRedirectDoesNotCarryTheApprovalToAnotherHost() {
        // The certificate is valid for both names, so only the origin check can refuse.
        val s = server("user", address = "0.0.0.0", redirect = "127.0.0.1")
        trust(s, "user-ca")
        assertEquals(ServerTrust.Reason.ORIGIN_MISMATCH, refusal(failure(url(s)))?.reason)
        assertEquals(1, s.requests.size)
    }

    @Test fun aDamagedStoredValueFailsClosed() {
        val s = server("system")
        for (damaged in listOf("", "zz", "3082", "not hex at all")) {
            prefs.edit().putString(ServerTrust.PREF_PREFIX + origin(s).key, damaged).apply()
            assertRefused(s, ServerTrust.Reason.STORE_UNREADABLE)
        }
    }

    // ---- address-edit clearing --------------------------------------------------------------

    @Test fun editingTheAddressClearsTheOldAndReplacementApprovals() {
        val a = MtlsConfig.Origin("gateway-a.example", 443)
        val b = MtlsConfig.Origin("gateway-b.example", 443)
        ServerTrust.save(prefs, a, listOf(cert("user-ca")))
        ServerTrust.save(prefs, b, listOf(cert("unknown-ca")))

        // The pure rule: A -> B with no approval during the edit clears BOTH origins.
        assertEquals(ServerTrust.AddressEdit.Clear(listOf(a, b)),
            ServerTrust.addressEdit(a, null, b))
        assertEquals(listOf(a, b), ServerTrust.clearOnAddressEdit(prefs, a, null, b))
        assertNull(ServerTrust.stored(prefs, a))
        assertNull(ServerTrust.stored(prefs, b))
    }

    @Test fun editingTheAddressToAnExplicitlyApprovedOriginKeepsOnlyTheNewApproval() {
        val a = MtlsConfig.Origin("gateway-a.example", 443)
        val b = MtlsConfig.Origin("gateway-b.example", 443)
        ServerTrust.save(prefs, a, listOf(cert("user-ca")))
        ServerTrust.save(prefs, b, listOf(cert("unknown-ca")))

        // The user approved B again during this edit: B stands, old A is cleared.
        assertEquals(ServerTrust.AddressEdit.Clear(listOf(a)),
            ServerTrust.addressEdit(a, b, b))
        ServerTrust.clearOnAddressEdit(prefs, a, b, b)
        assertNull("old origin approval must not be retained", ServerTrust.stored(prefs, a))
        assertNotNull("explicit re-approval for B stands", ServerTrust.stored(prefs, b))
    }

    @Test fun unchangedAddressKeepsItsApprovalAndAbandonedApprovalIsCleared() {
        val a = MtlsConfig.Origin("gateway-a.example", 443)
        val b = MtlsConfig.Origin("gateway-b.example", 443)
        ServerTrust.save(prefs, a, listOf(cert("user-ca")))
        assertEquals(ServerTrust.AddressEdit.Leave, ServerTrust.addressEdit(a, null, a))
        assertEquals(emptyList<MtlsConfig.Origin>(), ServerTrust.clearOnAddressEdit(prefs, a, null, a))
        assertNotNull(ServerTrust.stored(prefs, a))

        // Approving B mid-edit then reverting the field to A clears the abandoned B approval.
        ServerTrust.save(prefs, b, listOf(cert("unknown-ca")))
        assertEquals(ServerTrust.AddressEdit.Clear(listOf(b)),
            ServerTrust.addressEdit(a, b, a))
        ServerTrust.clearOnAddressEdit(prefs, a, b, a)
        assertNull(ServerTrust.stored(prefs, b))
        assertNotNull(ServerTrust.stored(prefs, a))
    }

    @Test fun nullAndInvalidAddressEditsClearOldAndStaleApprovals() {
        val a = MtlsConfig.Origin("gateway-a.example", 443)
        val b = MtlsConfig.Origin("gateway-b.example", 443)

        // https -> http/invalid -> https: leaving a valid origin clears it even when the
        // replacement is http/invalid; returning from a null initial clears the stale approval.
        assertEquals(ServerTrust.AddressEdit.Clear(listOf(a)), ServerTrust.addressEdit(a, null, null))
        assertEquals(ServerTrust.AddressEdit.Clear(listOf(a)), ServerTrust.addressEdit(null, null, a))
        // valid -> invalid -> valid in one edit: only an origin approved during the edit stands.
        assertEquals(ServerTrust.AddressEdit.Clear(listOf(a)), ServerTrust.addressEdit(a, a, null))
        assertEquals(ServerTrust.AddressEdit.Leave, ServerTrust.addressEdit(null, a, a))
        assertEquals(ServerTrust.AddressEdit.Clear(listOf(a)), ServerTrust.addressEdit(null, a, null))
        assertEquals(ServerTrust.AddressEdit.Clear(listOf(a, b)), ServerTrust.addressEdit(null, b, a))

        ServerTrust.save(prefs, a, listOf(cert("user-ca")))
        assertEquals(listOf(a), ServerTrust.clearOnAddressEdit(prefs, a, null, null))
        assertNull(ServerTrust.stored(prefs, a))
        // Saving the original https address again from an invalid initial does not resurrect it.
        ServerTrust.save(prefs, a, listOf(cert("user-ca")))
        assertEquals(listOf(a), ServerTrust.clearOnAddressEdit(prefs, null, null, a))
        assertNull(ServerTrust.stored(prefs, a))

        // The live-saved STT field walks one origin transition at a time; both clear.
        ServerTrust.save(prefs, a, listOf(cert("user-ca")))
        assertEquals(listOf(a), ServerTrust.clearOnAddressEdit(prefs, a, null, null))
        assertEquals(listOf(a), ServerTrust.clearOnAddressEdit(prefs, null, null, a))
        assertNull(ServerTrust.stored(prefs, a))
    }

    @Test fun aProbeSuppressesPendingClearsWithoutDeletingStoredApprovals() {
        val s = server("user", clientAuth = true)
        val o = origin(s)
        MtlsConfig.setAlias(prefs, active(), o, "first")
        trust(s, "user-ca")
        val stored = ServerTrust.stored(prefs, o)
        assertNotNull(stored)

        // A pending address-edit clear is suppressed for the probe thread only: the stale
        // approval cannot carry the probe (with or without a client certificate), yet the
        // stored value survives a failed probe.
        val e = ServerTrust.withSuppressed(listOf(o)) { failure(url(s)) }
        assertNull(refusal(e))
        assertTrue("no request may reach a server whose approval is pending clear", s.requests.isEmpty())
        assertEquals(stored, ServerTrust.stored(prefs, o))
        assertEquals(200, get(url(s)))
        assertEquals("CN=first-client", s.client)
        assertEquals(stored, ServerTrust.storedForConnection(prefs, o))
    }

    @Test fun aTrustCheckWithoutASocketFailsClosedAsAnOriginMismatch() {
        val a = MtlsConfig.Origin("gateway-a.example", 443)
        val tm = ServerTrust.trustManager(a, ServerTrust.encode(listOf(cert("user-ca"))))
            as javax.net.ssl.X509ExtendedTrustManager
        try {
            tm.checkServerTrusted(arrayOf(cert("user")), "RSA")
            fail("a trust check with no peer socket must be refused")
        } catch (e: ServerTrust.Refusal) {
            assertEquals(ServerTrust.Reason.ORIGIN_MISMATCH, e.reason)
        }
    }

    @Test fun theAddressFormsClearOnEdit() {
        val settings = File("src/main/java/com/hermesvox/SettingsActivity.kt").readText()
        val onboarding = File("src/main/java/com/hermesvox/OnboardingActivity.kt").readText()
        val row = File("src/main/java/com/hermesvox/ServerTrustRow.kt").readText()
        assertTrue(settings.contains("ServerTrust.clearOnAddressEdit("))
        assertTrue(onboarding.contains("ServerTrust.clearOnAddressEdit("))
        assertTrue(row.contains("Address changed") || row.contains("hv_server_cert_changed"))
        assertTrue(File("src/main/java/com/hermesvox/VoiceController.kt").readText()
            .let { !it.contains("fun testConnection(): String") })
        // The Settings Entity dialog defers Trust/Clear to Save; a Cancel leaves the stored
        // approval alone. The live-saved remote STT row keeps its default immediate writes.
        val saveTrust = "                    com.hermesvox.core.ServerTrust.clearOnAddressEdit(\n" +
            "                        prefs, initialOrigin, approvedTrust, finalOrigin)"
        assertTrue(settings.contains("deferWrites = true"))
        val commitAt = settings.indexOf("serverTrustRow.commit()")
        val clearAt = settings.indexOf(saveTrust)
        assertTrue("dialog Save commits deferred approvals before the top-level address edit clear",
            commitAt >= 0 && clearAt > commitAt)
        assertTrue(row.contains("if (deferWrites) pending = Pending"))
        assertTrue(row.contains("fun commit()"))
        assertEquals("writes happen only in write() and commit()", 2,
            Regex("ServerTrust\\.save\\(").findAll(row).count())
        // Onboarding clears only on the success path, after the probe, and suppresses the
        // pending clear during the probe so a stale approval cannot carry it.
        val suppressedAt = onboarding.indexOf("ServerTrust.withSuppressed(pendingClear)")
        val probeAt = onboarding.indexOf("HostEntity.answer(200, session.ping())")
        val onboardClearAt = onboarding.indexOf("ServerTrust.clearOnAddressEdit(")
        assertTrue(suppressedAt >= 0 && probeAt > suppressedAt)
        assertTrue("onboarding persists the address-edit clear only after a successful probe",
            onboardClearAt > probeAt)
        assertTrue(settings.contains("if (oldOrigin != newOrigin)"))
    }

    // ---- fetching ----------------------------------------------------------------------------

    @Test fun fetchReadsTheChainAndSendsNothing() {
        val s = server("unknown")
        val chain = ServerTrust.fetch(origin(s))
        assertEquals(listOf(cert("unknown"), cert("unknown-ca")), chain)
        assertTrue(s.requests.isEmpty())
        assertNull("looking is not approving", ServerTrust.stored(prefs, origin(s)))
        failure(url(s))
    }

    @Test fun fetchFromAClosedPortFails() {
        val s = server("user").apply { socket.close() }
        try { ServerTrust.fetch(origin(s)); fail("nothing is listening") } catch (_: IOException) { }
    }

    @Test fun aStrayCertificateIsNotOffered() {
        assertEquals(listOf(cert("user"), cert("user-ca")),
            ServerTrust.linked(listOf(cert("user"), cert("user-ca"), cert("system-ca"))))
        assertEquals(listOf(cert("user")), ServerTrust.linked(listOf(cert("user"), cert("unknown-ca"))))
    }

    // ---- files and storage ----------------------------------------------------------------------

    private fun pem(type: String, bytes: ByteArray) =
        "-----BEGIN $type-----\n${Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(bytes)}\n-----END $type-----\n"

    @Test fun readsPemDerAndBundles() {
        val ca = cert("user-ca")
        assertEquals(listOf(ca), ServerTrust.parse(ca.encoded.inputStream()))
        assertEquals(listOf(ca), ServerTrust.parse(pem("CERTIFICATE", ca.encoded).replace("\n", "\r\n").byteInputStream()))
        val bundle = "subject=CN = notes\n" + pem("CERTIFICATE", ca.encoded) +
            pem("PRIVATE KEY", ByteArray(300) { it.toByte() }) + pem("CERTIFICATE", cert("system-ca").encoded)
        assertEquals(listOf(ca, cert("system-ca")), ServerTrust.parse(bundle.byteInputStream()))
    }

    @Test fun refusesWhatIsNotACertificate() {
        val ca = pem("CERTIFICATE", cert("user-ca").encoded)
        for (bad in listOf("", "hello", pem("PRIVATE KEY", ByteArray(40)), pem("CERTIFICATE", ByteArray(40)),
            ca.repeat(ServerTrust.MAX_CERTIFICATES + 1), "x".repeat(ServerTrust.MAX_FILE_BYTES + 1))) {
            try {
                ServerTrust.parse(bad.byteInputStream())
                fail("accepted ${bad.take(40)}")
            } catch (e: CertificateException) { assertTrue(e.message!!.startsWith("That file")) }
        }
    }

    @Test fun whatIsStoredIsWhatWasApproved() {
        val certs = listOf(cert("user-ca"), cert("user"))
        assertEquals(certs, ServerTrust.decode(ServerTrust.encode(certs)))
    }

    @Test fun theOwnerSeesTheFingerprintOpensslPrints() {
        val text = ServerTrust.details(cert("system-ca"))
        assertTrue(text, text.contains("SHA-256: 1C:F3:33:FA:AD:D2:8C:EC:8A:4D:64:84:66:46:12:CA:" +
            "9B:F2:84:0B:E0:2D:E5:7A:30:5B:9B:40:2C:F4:D8:E3"))
        assertTrue(text.startsWith("Certificate authority"))
        assertTrue(ServerTrust.details(cert("user")).contains("For: localhost, 127.0.0.1"))
    }

    @Test fun anEmailAddressInACaNameIsReadable() {
        val ca = ServerTrust.parse(EMAIL_CA.byteInputStream())
        assertTrue(ServerTrust.summary(ca), ServerTrust.summary(ca).startsWith("emailAddress=ca@example.test,CN=Email Test CA"))
        assertFalse(ServerTrust.details(ca[0]).contains("1.2.840"))
    }

    @Test fun aCaThisDeviceCannotCheckIsNotCalledAMismatch() {
        // RIPEMD-160 is to the test JVM what RSA with SHA-3 is to Android: a signature it cannot check.
        val odd = ServerTrust.parse(ODD_CA.byteInputStream())
        assertTrue(ServerTrust.cannotCheck(odd.toTypedArray(), odd))
        assertFalse(ServerTrust.cannotCheck(arrayOf(cert("user")), odd))
        assertFalse(ServerTrust.cannotCheck(arrayOf(cert("user"), cert("user-ca")), listOf(cert("user-ca"))))
    }

    @Test fun otherFailuresAreNotBlamedOnTheCertificate() {
        assertNull(ServerTrust.explain(IOException("connection refused")))
        assertNotNull(ServerTrust.explain(IOException(CertificateException("x"))))
    }

    @Test fun namedErrorsReachTheLiveExchangeAndStatusSurfaces() {
        val s = server("user")
        trust(s, "unknown-ca")
        val c = Entity.open("GET", url(s), mapOf("Authorization" to "Bearer secret"), 5000, 5000, active(), MtlsConfig.generation())
        try {
            try {
                Entity.exchange(c, 5000, "probe") { it.responseCode }
                fail("a mismatched server certificate must fail")
            } catch (e: HermesException) {
                assertTrue("${e.message}", e.message!!.contains("does not match"))
                assertEquals(ServerTrust.Reason.NOT_TRUSTED, ServerTrust.reasonOf(e))
            }
        } finally { c.disconnect() }
        val voice = File("src/main/java/com/hermesvox/VoiceController.kt").readText()
        val probe = voice.substringAfter("fun probeConnection(").substringBefore("fun testConnectionAsync(")
        assertEquals("both probe legs map the named certificate error", 2,
            Regex("ServerTrust\\.explain\\(e\\)").findAll(probe).count())
        val stream = File("src/main/java/com/hermesvox/core/Stream.kt").readText()
        assertTrue("the live stream maps named certificate errors", stream.contains("ServerTrust.explain(e)"))
        assertTrue("the shared exchange maps named certificate errors",
            File("src/main/java/com/hermesvox/core/Entity.kt").readText().contains("ServerTrust.explain(e)"))
    }

    private companion object {
        val PASSWORD = "test-only".toCharArray()

        /** Self-signed CAs whose keys were thrown away: one signed with RIPEMD-160, one with an
         *  e-mail address in its name. */
        const val ODD_CA = """-----BEGIN CERTIFICATE-----
MIIC8jCCAd2gAwIBAgIUZoIa6/G7xBj/cHiL3S7LiJV9LaIwCgYGKyQDAwECBQAw
GzEZMBcGA1UEAwwQT2RkIFNpZ25hdHVyZSBDQTAgFw0yNjEyMjgxODA4MzRaGA8y
MTI2MTIwNDE4MDgzNFowGzEZMBcGA1UEAwwQT2RkIFNpZ25hdHVyZSBDQTCCASIw
DQYJKoZIhvcNAQEBBQADggEPADCCAQoCggEBAJIbU1y3vfs/X6dI5Nt5cQgDogN7
pQyfZfwRER66YuKDqKzYVNnipxWRAo2y2FVABXNMpn5ziBKWgOzbPXUxhD71JLB4
omq01vArDWE+1M5TPNi0XXjogNLN3YYppcKWgCy4I9MRfXMB952bFXJyBNlz/oAx
bLkQQSLQ8k4Nb2mcIsxsHNtbnzAodTMUKtcRoUOnyyNX/IG8XTgOeJL9V3JV/Gox
pQdA1nZCDqcODSSgV35On2LLIqSpoke1TndFTsW+AF1zQi5gELJL/5bzdcvKi+Ee
gk5JOxYM/dCf6N5iu8vXXcKcuZVX5OxRQAo6Tl8rV6M/31hmmwESqOleQ78CAwEA
AaMyMDAwHQYDVR0OBBYEFFaW2JLB4B0cr1CdpU+Jbut7uQiMMA8GA1UdEwEB/wQF
MAMBAf8wCgYGKyQDAwECBQADggEBAIax5lXw0HJJ9a2O+57u8qsv+hEJEmzhyy3+
wE0EEbb+e2SfRwGpoNq7C+euSsK09N8aJxW1wKIWBiVuQvUhFoJUGYVUzssc+uM2
TMkQ4EuuGSEBkolrEXlcy0Ydh/QBdQvrdvHP9B/A8oOQFxPI0eke7roGk9w9c4yA
GYLi+s83lklCxmUjwv7Q9ibvrsCbDBR0ZZxJ+goFuqke0WLbbPL7TBAECqSInt7U
TZLjEZymsJhOibl/QyPscs18W4B92arUtA2PgNLQ5plg3F43ncTHgRQ1RbkV6yct
tw4DLeaWSGxmpHKlZMoVssuA7nLw4LFiYZ61gShGC1PV09z1teQ=
-----END CERTIFICATE-----"""
        const val EMAIL_CA = """-----BEGIN CERTIFICATE-----
MIIBpTCCAUygAwIBAgIUG53RIbFPVfzn9OwjiFcHewlwUoYwCgYIKoZIzj0EAwIw
ODEWMBQGA1UEAwwNRW1haWwgVGVzdCBDQTEeMBwGCSqGSIb3DQEJARYPY2FAZXhh
bXBsZS50ZXN0MCAXDTI2MTIyODE4MDUwNVoYDzIxMjYxMjA0MTgwNTA1WjA4MRYw
FAYDVQQDDA1FbWFpbCBUZXN0IENBMR4wHAYJKoZIhvcNAQkBFg9jYUBleGFtcGxl
LnRlc3QwWTATBgcqhkjOPQIBBggqhkjOPQMBBwNCAAQI1tzORshWlADWFeeZx5WT
5R9fLZ+vvhIX1XpQM7uymaUh+2W3zK3iB8n80l5HEqKN5uiBWkSx0gdPM19CpR99
ozIwMDAdBgNVHQ4EFgQUNlA21emQctyknmECkRB1fleYx5UwDwYDVR0TAQH/BAUw
AwEB/zAKBggqhkjOPQQDAgNHADBEAiBqJvhXTb8R0MFpiKUXcCOrsLMoBrtsHxwV
Ks4hIyQNUgIgJdQOeDbIHTaeU/8a8kZrIdBU+JgNSOazkn5Te3QCB9A=
-----END CERTIFICATE-----"""
    }
}
