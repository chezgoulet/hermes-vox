package com.hermesvox.core

import com.hermesvox.EntitySession
import com.hermesvox.Profiles
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.InputStream
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory

/**
 * #514: two profiles on the SAME origin, each with its own client certificate.
 *
 * Through the production path (Entity.open -> MtlsConfig.applyIfConfigured -> socket factory
 * -> KeyManager), a profile switch swaps the presented certificate in both directions, and
 * `Connection: close` makes every request a fresh handshake: there is no keep-alive socket
 * from the profile just left that could be reused by the next one.
 */
class MtlsProfileHandshakeTest {
    private val prefs = FakeSharedPreferences()

    @Before
    fun setUp() {
        MtlsConfig.setPrefsForTest(prefs)
        MtlsConfig.setProviderForTest(TestKeyProvider())
        MtlsConfig.setLogSinkForTest { }
        MtlsConfig.invalidateCache()
    }

    @After
    fun tearDown() {
        MtlsConfig.setProviderForTest(null)
        MtlsConfig.setPrefsForTest(null)
        MtlsConfig.setLogSinkForTest(null)
    }

    private fun keyStore(resource: String = "/tls/client-identities.p12"): KeyStore =
        KeyStore.getInstance("PKCS12").apply {
            MtlsProfileHandshakeTest::class.java.getResourceAsStream(resource).use {
                load(requireNotNull(it), PASSWORD.toCharArray())
            }
        }

    /** Server certificate from the CA-issued fixture, trusting BOTH client identities. */
    private fun serverContext(): SSLContext {
        val src = keyStore("/tls/server-trust.p12")
        val keys = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry("server", src.getKey("system", PASSWORD.toCharArray()), PASSWORD.toCharArray(),
                src.getCertificateChain("system"))
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(keys, PASSWORD.toCharArray())

        val clients = keyStore("/tls/client-identities.p12")
        val trusted = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setCertificateEntry("client-first", clients.getCertificate("first"))
            setCertificateEntry("client-second", clients.getCertificate("second"))
        }
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(trusted)
        return SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, tmf.trustManagers, null) }
    }

    private fun readRequest(s: SSLSocket): String {
        s.soTimeout = 5000
        val ins: InputStream = s.inputStream
        val seen = StringBuilder()
        try {
            while (!seen.endsWith("\r\n\r\n") && seen.length < 8192) {
                val b = ins.read()
                if (b < 0) break
                seen.append(b.toChar())
            }
        } catch (_: SocketTimeoutException) { }
        return seen.toString()
    }

    @Test
    fun switchingProfilesOnOneOriginSendsEachCertificateAndHandshakesEveryTime() {
        val server = (serverContext().serverSocketFactory
            .createServerSocket(0, 5, InetAddress.getByName("localhost")) as SSLServerSocket)
            .apply { needClientAuth = true }
        val port = server.localPort
        val certs = CopyOnWriteArrayList<String>()
        val requests = CopyOnWriteArrayList<String>()
        val handshakes = CopyOnWriteArrayList<Long>()
        val done = CountDownLatch(3)

        Thread({
            for (i in 0 until 3) {
                try {
                    (server.accept() as SSLSocket).use { s ->
                        s.soTimeout = 5000
                        s.startHandshake()
                        val peer = s.session.peerCertificates.firstOrNull() as? X509Certificate
                        certs += peer?.subjectX500Principal?.name.orEmpty()
                        handshakes += System.nanoTime()
                        val req = readRequest(s)
                        requests += req
                        val body = "ok"
                        s.outputStream.write(
                            ("HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\n" +
                                "Connection: close\r\n\r\n$body").toByteArray()
                        )
                        s.outputStream.flush()
                    }
                } catch (e: Throwable) {
                    certs += "ERROR:${e.javaClass.simpleName}"
                } finally {
                    done.countDown()
                }
            }
        }, "mtls-profile-server").apply { isDaemon = true }.start()

        try {
            val url = "https://localhost:$port"
            val home = Profiles.Profile("home", url, "enc:h")
            val work = Profiles.Profile("work", "$url/p/work", "enc:w")
            // Same origin, different profile ids/records.
            assertEquals(MtlsConfig.originOf(url), MtlsConfig.originOf("$url/p/work"))
            prefs.edit()
                .putString(Profiles.PREF_LIST, Profiles.encode(listOf(home, work)))
                .putString(Profiles.PREF_ACTIVE, "home")
                .putString(Profiles.K_ID, home.id)
                .apply()
            MtlsConfig.setAlias(prefs, home.id, MtlsConfig.originOf(url)!!, "first")
            MtlsConfig.setAlias(prefs, work.id, MtlsConfig.originOf(url)!!, "second")
            MtlsConfig.resetForProfileSwitch(home.id)

            fun get(profile: Profiles.Profile): Int {
                val c = Entity.open("GET", "$url/v1/models", emptyMap(), 5000, 5000,
                    profile.id, MtlsConfig.generation())
                try {
                    return c.responseCode
                } finally { c.disconnect() }
            }
            fun switchTo(p: Profiles.Profile, generationBefore: Long) {
                prefs.edit().putString(Profiles.PREF_ACTIVE, p.name).putString(Profiles.K_ID, p.id).apply()
                val g = MtlsConfig.resetForProfileSwitch(p.id)
                assertTrue("a profile switch bumps the connection generation", g > generationBefore)
            }

            // Direction A -> B
            assertEquals(200, get(home))
            val g1 = MtlsConfig.generation()
            assertEquals("one handshake for A", 1, certs.size)
            assertEquals("CN=first-client", certs[0])
            switchTo(work, g1)
            assertEquals(200, get(work))
            val g2 = MtlsConfig.generation()
            assertEquals("a fresh handshake for B (no keep-alive reuse)", 2, certs.size)
            assertEquals("CN=second-client", certs[1])

            // Direction B -> A
            switchTo(home, g2)
            assertEquals(200, get(home))
            assertTrue(done.await(10, TimeUnit.SECONDS))
            assertEquals("three requests = three handshakes", 3, certs.size)
            assertEquals("switching back restores A's own certificate", "CN=first-client", certs[2])
            // Every gateway request carried Connection: close, which is what prevents reuse.
            for (req in requests) {
                assertTrue("missing Connection: close in: $req",
                    req.contains("Connection: close", ignoreCase = true) ||
                        req.contains("connection: close", ignoreCase = true))
            }
        } finally {
            server.close()
        }
    }

    @Test
    fun aRequestStartedUnderAIsFencedAfterSwitchToBAndAnOpenConnectionKeepsAsCertificate() {
        val server = (serverContext().serverSocketFactory
            .createServerSocket(0, 5, InetAddress.getByName("localhost")) as SSLServerSocket)
            .apply { needClientAuth = true; soTimeout = 5000 }
        val port = server.localPort
        val certs = CopyOnWriteArrayList<String>()
        val requests = CopyOnWriteArrayList<String>()
        val done = CountDownLatch(2)

        Thread({
            for (i in 0 until 2) {
                try {
                    (server.accept() as SSLSocket).use { s ->
                        s.soTimeout = 5000
                        s.startHandshake()
                        val peer = s.session.peerCertificates.firstOrNull() as? X509Certificate
                        certs += peer?.subjectX500Principal?.name.orEmpty()
                        requests += readRequest(s)
                        val body = "ok"
                        s.outputStream.write(
                            ("HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\n" +
                                "Connection: close\r\n\r\n$body").toByteArray()
                        )
                        s.outputStream.flush()
                    }
                } catch (e: Throwable) {
                    certs += "ERROR:${e.javaClass.simpleName}"
                } finally {
                    done.countDown()
                }
            }
        }, "mtls-switch-midflight-server").apply { isDaemon = true }.start()

        try {
            val url = "https://localhost:$port"
            val home = Profiles.Profile("home", url, "enc:h")
            val work = Profiles.Profile("work", "$url/p/work", "enc:w")
            val origin = MtlsConfig.originOf(url)!!
            prefs.edit()
                .putString(Profiles.PREF_LIST, Profiles.encode(listOf(home, work)))
                .putString(Profiles.PREF_ACTIVE, "home")
                .putString(Profiles.K_ID, home.id)
                .apply()
            MtlsConfig.setAlias(prefs, home.id, origin, "first")
            MtlsConfig.setAlias(prefs, work.id, origin, "second")
            val genA = MtlsConfig.resetForProfileSwitch(home.id)
            val sessionA = EntitySession.of(url, "k", "m", "", "", home.id, genA)
            // The connection's TLS choice is made now, under A.
            val connA = Entity.open("GET", "$url/v1/models", emptyMap(), 5000, 5000, home.id, genA)

            // Switch to B on the same origin before connA's handshake completes.
            prefs.edit().putString(Profiles.PREF_ACTIVE, "work").putString(Profiles.K_ID, work.id).apply()
            val genB = MtlsConfig.resetForProfileSwitch(work.id)
            assertTrue(genB > genA)
            try {
                assertEquals(200, connA.responseCode)
            } finally { connA.disconnect() }
            assertEquals("the connection opened under A keeps A's certificate across the switch",
                listOf("CN=first-client"), certs.toList())

            // A request from the old session that opens after the switch is fenced: it does
            // not present B's certificate with A's URL/key (or open a connection at all).
            val e = try { sessionA.ping(); null } catch (t: Throwable) { t }
            assertTrue("old-profile request must be fenced, got $e", e is HermesException)
            assertEquals("the fenced request never reached the gateway", 1, requests.size)

            // The new session/current generation still works and presents B's certificate.
            val sessionB = EntitySession.of(url, "k", "m", "", "", work.id, genB)
            assertEquals("ok", sessionB.ping())
            assertTrue(done.await(10, TimeUnit.SECONDS))
            assertEquals(listOf("CN=first-client", "CN=second-client"), certs.toList())
        } finally {
            server.close()
        }
    }

    private companion object {
        const val PASSWORD = "test-only"
    }
}
