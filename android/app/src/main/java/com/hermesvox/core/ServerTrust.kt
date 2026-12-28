package com.hermesvox.core

import android.content.SharedPreferences
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import java.security.cert.CertificateExpiredException
import java.security.cert.CertificateFactory
import java.security.cert.CertificateNotYetValidException
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import javax.security.auth.x500.X500Principal

/**
 * The server certificate the owner trusts for ONE origin (issue #629).
 *
 * `network_security_config.xml` trusts the system store only, so a gateway whose certificate
 * comes from a private CA, or signs itself, is refused. This is the way in that keeps that
 * rule: the owner approves a certificate by its SHA-256 fingerprint, for one host and port.
 *
 *  * Approve a **CA** (root or intermediate) and any certificate it issued for that host name
 *    is accepted, so renewing the server certificate changes nothing on the phone.
 *  * Approve the **server's own certificate** and exactly that one is accepted: a pin.
 *
 * For an origin with an approved certificate, ONLY that certificate is an anchor: not the
 * system store, not CAs installed in Android. Host name verification is never touched. Every
 * other origin keeps the platform's rules. Anything that goes wrong refuses the connection;
 * nothing falls back to the platform store.
 */
object ServerTrust {
    const val PREF_PREFIX = "server_trust_"

    /** A certificate file is a few KB. The cap is for a mis-picked video, not for a bundle. */
    const val MAX_FILE_BYTES = 256 * 1024
    const val MAX_CERTIFICATES = 8

    /** Why a connection to an origin with an approved certificate was refused. */
    enum class Reason(val token: String, val label: String) {
        NOT_TRUSTED("server-cert-mismatch", "the server's certificate does not match it"),
        EXPIRED("server-cert-expired", "the server's certificate is expired or not valid yet"),
        CANNOT_CHECK("ca-signature-unsupported", "this phone cannot check signatures made by that CA"),
        STORE_UNREADABLE("trusted-cert-unreadable", "the stored certificate cannot be read"),
        ORIGIN_MISMATCH("origin-mismatch", "the connection went to a different host"),
    }

    /** The refusal, carried up as the cause of the platform's SSLHandshakeException. */
    class Refusal(val reason: Reason, val origin: String, cause: Throwable? = null) :
        CertificateException(sentence(reason, origin), cause)

    private fun sentence(reason: Reason, origin: String): String = when (reason) {
        Reason.NOT_TRUSTED -> "Server certificate does not match the one you trusted for $origin"
        Reason.EXPIRED -> "The server certificate for $origin is expired or not valid yet"
        Reason.CANNOT_CHECK -> "This phone cannot check signatures made by the CA you trusted for $origin. " +
            "Trust the intermediate that issued the server certificate instead (Fetch shows it)"
        Reason.STORE_UNREADABLE -> "The certificate you trusted for $origin cannot be read; choose it again"
        Reason.ORIGIN_MISMATCH -> "The connection left $origin, the only address its trusted certificate is for"
    }

    private data class Failure(val reason: Reason, val origin: String)

    @Volatile private var lastFailure: Failure? = null

    /** The device sink for the failure line; null (silent) on the JVM. */
    @Volatile internal var logSink: ((String) -> Unit)? = null
    private val factories = ConcurrentHashMap<String, SSLSocketFactory>()

    // ---- storage --------------------------------------------------------------------

    /**
     * The raw stored value for [origin], or null when none was ever approved.
     *
     * Raw on purpose: a value that is present but damaged must refuse the connection, and
     * answering "nothing stored" for it would hand the origin back to the system store.
     */
    fun stored(prefs: SharedPreferences, origin: MtlsConfig.Origin): String? =
        prefs.getString(PREF_PREFIX + origin.key, null)

    /** The approved certificates for [origin]; empty when there are none or they are damaged. */
    fun certificates(prefs: SharedPreferences, origin: MtlsConfig.Origin): List<X509Certificate> =
        decode(stored(prefs, origin).orEmpty())

    /** Approves [certs] for [origin], or with an empty list returns it to the system store. */
    fun save(prefs: SharedPreferences, origin: MtlsConfig.Origin, certs: List<X509Certificate>) {
        val edit = prefs.edit()
        if (certs.isEmpty()) edit.remove(PREF_PREFIX + origin.key)
        else edit.putString(PREF_PREFIX + origin.key, encode(certs))
        edit.apply()
        factories.clear()
        MtlsConfig.invalidateCache()
        clearFailure(origin)
    }

    /** Hex DER, one certificate per line. Hex because `java.util.Base64` needs API 26. */
    internal fun encode(certs: List<X509Certificate>): String = certs.joinToString("\n") { hex(it.encoded) }

    internal fun decode(stored: String): List<X509Certificate> = try {
        stored.lines().filter { it.isNotBlank() }.map { certificate(unhex(it.trim())) }
    } catch (_: Exception) { emptyList() }

    // ---- reading a file ---------------------------------------------------------------

    /**
     * The certificates in a PEM or DER file. A PEM bundle may hold several, and may hold other
     * blocks (a private key, a text dump): only the certificates are read, the rest is ignored
     * and never stored.
     *
     * @throws CertificateException with a sentence for the person who chose the file.
     */
    fun parse(input: InputStream): List<X509Certificate> {
        val bytes = readAtMost(input, MAX_FILE_BYTES)
            ?: throw CertificateException("That file is too large to be a certificate")
        val text = String(bytes, Charsets.ISO_8859_1)
        val certs = try {
            if (text.contains(PEM_BEGIN)) {
                PEM_RE.findAll(text).map { certificate(it.value.toByteArray(Charsets.ISO_8859_1)) }.toList()
            } else {
                listOf(certificate(bytes))
            }
        } catch (e: Exception) {
            throw CertificateException("That file is not a PEM or DER certificate", e)
        }
        if (certs.isEmpty()) throw CertificateException("That file is not a PEM or DER certificate")
        if (certs.size > MAX_CERTIFICATES) {
            throw CertificateException("That file holds ${certs.size} certificates; choose only your own CA")
        }
        return certs.distinct()
    }

    private fun certificate(bytes: ByteArray): X509Certificate =
        CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(bytes)) as? X509Certificate
            ?: throw CertificateException("no certificate")

    private fun readAtMost(input: InputStream, limit: Int): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = input.read(buf)
            if (n < 0) return out.toByteArray()
            out.write(buf, 0, n)
            if (out.size() > limit) return null
        }
    }

    // ---- what a person approves ---------------------------------------------------------

    /** `A9:3B:20:…`, the spelling `openssl x509 -fingerprint -sha256` prints. */
    fun fingerprint(cert: X509Certificate): String =
        MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString(":") { "%02X".format(it) }

    /** One line for a settings row. */
    fun summary(certs: List<X509Certificate>): String {
        val first = certs.firstOrNull() ?: return ""
        val more = if (certs.size > 1) " (+${certs.size - 1} more)" else ""
        return "${nameOf(first.subjectX500Principal)}$more · expires ${MtlsConfig.dateOf(first.notAfter)}"
    }

    /** Everything needed to check [cert] against the server, for the approval dialog. */
    fun details(cert: X509Certificate): String = buildString {
        append(if (isCa(cert)) "Certificate authority" else "Server certificate (pinned exactly)")
        append("\nSubject: ").append(nameOf(cert.subjectX500Principal))
        append("\nIssuer: ").append(nameOf(cert.issuerX500Principal))
        names(cert).takeIf { it.isNotEmpty() }?.let { append("\nFor: ").append(it.joinToString(", ")) }
        append("\nExpires: ").append(MtlsConfig.dateOf(cert.notAfter))
        append("\nSHA-256: ").append(fingerprint(cert))
    }

    /** RFC 2253, with the e-mail address many private CAs carry as text: the plain form prints
     *  `1.2.840.113549.1.9.1=#1613…`, which nobody can check. */
    private fun nameOf(principal: X500Principal): String =
        principal.getName(X500Principal.RFC2253, mapOf("1.2.840.113549.1.9.1" to "emailAddress"))

    fun isCa(cert: X509Certificate): Boolean = cert.basicConstraints >= 0

    /** Expired or not valid yet: such a certificate is not offered for approval. */
    fun isCurrent(cert: X509Certificate): Boolean =
        try { cert.checkValidity(); true } catch (_: CertificateException) { false }

    /** The DNS names and addresses in the certificate's SAN. */
    private fun names(cert: X509Certificate): List<String> = try {
        cert.subjectAlternativeNames.orEmpty()
            .filter { it.size >= 2 && (it[0] == SAN_DNS || it[0] == SAN_IP) }
            .map { it[1].toString() }
    } catch (_: Exception) { emptyList() }

    // ---- asking the server what it presents ----------------------------------------------

    /**
     * The certificates [origin] presents, server first, so the owner can compare a fingerprint
     * instead of moving a file. BLOCKING.
     *
     * The handshake is abandoned as soon as the chain is seen: no request, no key and no
     * client certificate is sent. What comes back is whatever the network answered with, so it
     * is evidence only once a person has compared the fingerprint.
     */
    fun fetch(origin: MtlsConfig.Origin, timeoutMs: Int = FETCH_TIMEOUT_MS): List<X509Certificate> {
        val seen = CapturingTrustManager()
        val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(seen), null) }
        Socket().use { raw ->
            raw.soTimeout = timeoutMs
            raw.connect(InetSocketAddress(origin.host, origin.port), timeoutMs)
            try {
                (ctx.socketFactory.createSocket(raw, origin.host, origin.port, true) as SSLSocket)
                    .use { it.startHandshake() }
            } catch (e: IOException) {
                if (seen.chain.isEmpty()) throw e
            }
        }
        return linked(seen.chain)
    }

    /** The leading run of [chain] in which each certificate really signed the one before. A
     *  stray certificate would be offered for approval and then never match anything. */
    internal fun linked(chain: List<X509Certificate>): List<X509Certificate> {
        val out = ArrayList<X509Certificate>()
        for (cert in chain) {
            val previous = out.lastOrNull()
            if (previous != null) {
                val signed = previous.issuerX500Principal == cert.subjectX500Principal &&
                    try { previous.verify(cert.publicKey); true } catch (_: Exception) { false }
                if (!signed) break
            }
            out += cert
        }
        return out
    }

    /** Records the presented chain, then always refuses: it can never complete a handshake. */
    private class CapturingTrustManager : X509ExtendedTrustManager() {
        @Volatile var chain: List<X509Certificate> = emptyList()

        private fun capture(presented: Array<out X509Certificate>?): Nothing {
            chain = presented?.toList().orEmpty()
            throw CertificateException("certificate read; connection not made")
        }

        override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?) = capture(c)
        override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?, s: Socket?) = capture(c)
        override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?, e: SSLEngine?) = capture(c)
        override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?) = notAServer()
        override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?, s: Socket?) = notAServer()
        override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?, e: SSLEngine?) = notAServer()
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    // ---- the connection --------------------------------------------------------------------

    /**
     * Makes [conn] accept only the certificate approved for [url]'s origin. An origin with
     * nothing approved is left exactly as it was, on the platform's rules.
     */
    fun applyIfConfigured(conn: HttpsURLConnection, url: String, prefs: SharedPreferences) {
        val origin = MtlsConfig.originOf(url) ?: return
        val stored = stored(prefs, origin) ?: return
        conn.sslSocketFactory = factories.computeIfAbsent("${origin.key}\n$stored") {
            SSLContext.getInstance("TLS")
                .apply { init(null, arrayOf(trustManager(origin, stored)), null) }
                .socketFactory
        }
    }

    /** The trust manager for [origin], for a caller building its own context (mTLS). */
    internal fun trustManager(origin: MtlsConfig.Origin, stored: String): TrustManager =
        OriginTrustManager(origin, decode(stored))

    /** The recorded refusal for [origin], while it is still the latest news about it. */
    fun failureFor(origin: MtlsConfig.Origin): Reason? = lastFailure?.takeIf { it.origin == origin.key }?.reason

    private fun refuse(reason: Reason, origin: MtlsConfig.Origin, cause: Throwable? = null): Nothing {
        val failure = Failure(reason, origin.key)
        // One line per change of state, not per request, like `event=mtls`.
        val news = synchronized(this) { (lastFailure != failure).also { lastFailure = failure } }
        if (news) logSink?.invoke("event=server-trust state=refused reason=${reason.token} host=${origin.key}")
        throw Refusal(reason, origin.key, cause)
    }

    private fun clearFailure(origin: MtlsConfig.Origin) {
        synchronized(this) { if (lastFailure?.origin == origin.key) lastFailure = null }
    }

    /**
     * Validates [origin]'s chain against [anchors] and nothing else.
     *
     * The socket factory travels with a redirect, so the peer is checked on every handshake: an
     * approval for one origin must not vouch for another. The chain itself is checked by the
     * platform's own validator, given these anchors; no path validation is written here.
     */
    private class OriginTrustManager(
        private val origin: MtlsConfig.Origin,
        private val anchors: List<X509Certificate>,
    ) : X509ExtendedTrustManager() {

        private val platform: X509ExtendedTrustManager? = if (anchors.isEmpty()) null else {
            val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null, null)
                anchors.forEachIndexed { i, cert -> setCertificateEntry("trusted-$i", cert) }
            }
            TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
                .apply { init(store) }
                .trustManagers.filterIsInstance<X509ExtendedTrustManager>().first()
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) =
            check(chain, authType, (socket as? SSLSocket)?.handshakeSession) {
                it.checkServerTrusted(chain, authType, socket)
            }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) =
            check(chain, authType, engine?.handshakeSession) {
                it.checkServerTrusted(chain, authType, engine)
            }

        /** No socket means no peer to compare with the origin, so there is nothing to approve. */
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) =
            refuse(Reason.ORIGIN_MISMATCH, origin)

        private fun check(
            chain: Array<out X509Certificate>?,
            authType: String?,
            session: SSLSession?,
            validate: (X509ExtendedTrustManager) -> Unit,
        ) {
            val host = session?.peerHost?.let { MtlsConfig.normaliseHost(it) }
            if (host != origin.host || session.peerPort != origin.port) refuse(Reason.ORIGIN_MISMATCH, origin)
            val tm = platform ?: refuse(Reason.STORE_UNREADABLE, origin)
            try {
                validate(tm)
            } catch (e: CertificateException) {
                if (causes(e).any { it is CertificateExpiredException || it is CertificateNotYetValidException }) {
                    refuse(Reason.EXPIRED, origin, e)
                }
                // The JDK also checks the host name in there (Android's client does it after the
                // handshake). A chain that is fine without the peer failed on the name alone,
                // and the platform's own message already says so.
                val nameOnly = try { tm.checkServerTrusted(chain, authType); true } catch (_: CertificateException) { false }
                if (nameOnly) throw e
                refuse(if (cannotCheck(chain.orEmpty(), anchors)) Reason.CANNOT_CHECK else Reason.NOT_TRUSTED, origin, e)
            }
            // A certificate that is itself an anchor is accepted without a date check.
            try { chain?.firstOrNull()?.checkValidity() } catch (e: CertificateException) {
                refuse(Reason.EXPIRED, origin, e)
            }
            clearFailure(origin)
        }

        override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?) = notAServer()
        override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?, s: Socket?) = notAServer()
        override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?, e: SSLEngine?) = notAServer()
        override fun getAcceptedIssuers(): Array<X509Certificate> = anchors.toTypedArray()
    }

    /**
     * Whether an approved CA signed something in [chain] with an algorithm this phone lacks.
     *
     * Android has no RSA with SHA-3, for one: a root that uses it is a fine CA everywhere else,
     * and "does not match" would be false. Still a refusal; only the advice differs.
     */
    internal fun cannotCheck(chain: Array<out X509Certificate>, anchors: List<X509Certificate>): Boolean =
        chain.any { cert ->
            anchors.any { ca ->
                cert.issuerX500Principal == ca.subjectX500Principal && try {
                    cert.verify(ca.publicKey)
                    false
                } catch (e: Exception) { e is NoSuchAlgorithmException || e is InvalidKeyException }
            }
        }

    private fun notAServer(): Nothing = throw CertificateException("not a TLS server")

    // ---- saying what went wrong --------------------------------------------------------------

    /**
     * What a person can do about a failed connection when the server's certificate is the
     * cause, or null when it is not. "Could not reach the entity" sends someone to check a URL
     * and a key that were both right.
     */
    fun explain(error: Throwable): String? {
        val chain = causes(error)
        chain.firstNotNullOfOrNull { it as? Refusal }?.let { return it.message }
        val wrongName = chain.any {
            it is SSLPeerUnverifiedException ||
                it is CertificateException && NAME_MISMATCH.containsMatchIn(it.message.orEmpty())
        }
        return when {
            wrongName -> "The server's certificate is for a different host name. Use the name the certificate was issued for."
            chain.any { it is CertificateException || it is CertPathValidatorException } ->
                "This phone does not trust the server's certificate. If it comes from your own CA, or signs itself, " +
                    "set it under Server certificate."
            else -> null
        }
    }

    private fun causes(error: Throwable): List<Throwable> =
        generateSequence(error) { it.cause }.take(MAX_CAUSES).toList()

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    private fun unhex(text: String): ByteArray {
        require(text.length % 2 == 0)
        return ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    private const val PEM_BEGIN = "-----BEGIN CERTIFICATE-----"
    private val PEM_RE = Regex("-----BEGIN CERTIFICATE-----[A-Za-z0-9+/=\\s]+-----END CERTIFICATE-----")
    private val NAME_MISMATCH = Regex("No (subject alternative|name matching)")
    private const val SAN_DNS = 2
    private const val SAN_IP = 7
    private const val MAX_CAUSES = 12
    private const val FETCH_TIMEOUT_MS = 8000
}
