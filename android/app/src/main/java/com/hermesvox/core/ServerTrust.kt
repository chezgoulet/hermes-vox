package com.hermesvox.core

import android.content.Context
import android.content.SharedPreferences
import com.hermesvox.R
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
 *
 * An approval is bound to the origin it was made for. Editing the gateway address never
 * carries it to the new origin and clears the old origin's approval too ([addressEdit]);
 * returning to an address means approving it again.
 */
object ServerTrust {
    const val PREF_PREFIX = "server_trust_"

    /** A certificate file is a few KB. The cap is for a mis-picked video, not for a bundle. */
    const val MAX_FILE_BYTES = 256 * 1024
    const val MAX_CERTIFICATES = 8

    /** Why a connection to an origin with an approved certificate was refused. */
    enum class Reason(val token: String) {
        NOT_TRUSTED("server-cert-mismatch"),
        EXPIRED("server-cert-expired"),
        CANNOT_CHECK("ca-signature-unsupported"),
        STORE_UNREADABLE("trusted-cert-unreadable"),
        ORIGIN_MISMATCH("origin-mismatch"),
    }

    /** The refusal, carried up as the cause of the platform's SSLHandshakeException. */
    class Refusal(val reason: Reason, val origin: String, cause: Throwable? = null) :
        CertificateException(reason.token, cause)

    private data class Failure(val reason: Reason, val origin: String)

    @Volatile private var lastFailure: Failure? = null
    @Volatile private var appContext: Context? = null

    /** The device sink for the failure line; null (silent) on the JVM. */
    @Volatile internal var logSink: ((String) -> Unit)? = null
    private val factories = ConcurrentHashMap<String, SSLSocketFactory>()

    /**
     * Origins whose stored approval is ignored on THIS thread only, for a probe that has not
     * yet earned the right to commit an address edit's clearing. The stored value is untouched
     * until the probe succeeds, but a stale approval cannot silently carry the probe either.
     */
    private val suppressedConnections = ThreadLocal<Set<String>?>()

    /** Installs the application context for localized refusal sentences (optional on the JVM). */
    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private fun text(id: Int, fallback: String, vararg args: Any): String {
        val ctx = appContext
        if (ctx != null) return try { ctx.getString(id, *args) } catch (_: Throwable) { fallback }
        return try { if (args.isEmpty()) fallback else String.format(fallback, *args) } catch (_: Throwable) { fallback }
    }

    // ---- storage --------------------------------------------------------------------

    /**
     * The raw stored value for [origin], or null when none was ever approved.
     *
     * Raw on purpose: a value that is present but damaged must refuse the connection, and
     * answering "nothing stored" for it would hand the origin back to the system store.
     */
    fun stored(prefs: SharedPreferences, origin: MtlsConfig.Origin): String? =
        prefs.getString(PREF_PREFIX + origin.key, null)

    /** The value a connection may use: [stored], minus any probe-scoped suppression. */
    internal fun storedForConnection(prefs: SharedPreferences, origin: MtlsConfig.Origin): String? =
        if (suppressedConnections.get()?.contains(origin.key) == true) null else stored(prefs, origin)

    /** Runs [block] while treating [origins] as unapproved for connections on this thread. */
    internal fun <T> withSuppressed(origins: List<MtlsConfig.Origin>, block: () -> T): T {
        if (origins.isEmpty()) return block()
        val previous = suppressedConnections.get()
        suppressedConnections.set(previous.orEmpty() + origins.map { it.key })
        return try {
            block()
        } finally {
            if (previous == null) suppressedConnections.remove() else suppressedConnections.set(previous)
        }
    }

    /** The approved certificates for [origin]; empty when there are none or they are damaged. */
    fun certificates(prefs: SharedPreferences, origin: MtlsConfig.Origin): List<X509Certificate> =
        decode(stored(prefs, origin).orEmpty())

    /** Approves [certs] for [origin], or with an empty list returns it to the system store. */
    fun save(prefs: SharedPreferences, origin: MtlsConfig.Origin, certs: List<X509Certificate>) {
        if (certs.isEmpty()) {
            prefs.edit().remove(PREF_PREFIX + origin.key).apply()
        } else {
            prefs.edit().putString(PREF_PREFIX + origin.key, encode(certs)).apply()
        }
        invalidate()
        clearFailure(origin)
    }

    /** What an address edit does to the stored approvals. */
    sealed class AddressEdit {
        object Leave : AddressEdit()
        data class Clear(val origins: List<MtlsConfig.Origin>) : AddressEdit()
    }

    /**
     * The clear-on-address-edit rule, in one testable place.
     *
     * An approval is for the origin it was approved on. When the edited address names a
     * different origin:
     *  * the old origin loses its approval, so returning to it later requires approving again;
     *  * the new origin's old approval is cleared too unless the user explicitly approved that
     *    origin during this edit ([approvedFor]) — an address edit is not consent to reuse a
     *    prior approval for the replacement;
     *  * an approval explicitly given for a different origin during the edit is cleared if it
     *    was abandoned before Save.
     *  * a saved edit away from a valid origin to an http or invalid address clears the old
     *    origin too, and arriving at a valid origin from an http/invalid address clears that
     *    origin's stale approval unless it was approved during this edit.
     * An unchanged valid origin keeps its approval.
     */
    fun addressEdit(
        initial: MtlsConfig.Origin?,
        approvedFor: MtlsConfig.Origin?,
        final: MtlsConfig.Origin?,
    ): AddressEdit {
        val clear = LinkedHashSet<MtlsConfig.Origin>()
        if (initial != null && (final == null || initial != final)) clear += initial
        if (final != null && (initial == null || initial != final) && final != approvedFor) clear += final
        if (approvedFor != null && approvedFor != final) clear += approvedFor
        return if (clear.isEmpty()) AddressEdit.Leave else AddressEdit.Clear(clear.toList())
    }

    /**
     * Applies [addressEdit] to [prefs]. Returns the origins whose approvals were cleared.
     * An origin with no stored approval is harmless to include.
     */
    fun clearOnAddressEdit(
        prefs: SharedPreferences,
        initial: MtlsConfig.Origin?,
        approvedFor: MtlsConfig.Origin?,
        final: MtlsConfig.Origin?,
    ): List<MtlsConfig.Origin> {
        val edit = addressEdit(initial, approvedFor, final) as? AddressEdit.Clear ?: return emptyList()
        val editPrefs = prefs.edit()
        for (origin in edit.origins) editPrefs.remove(PREF_PREFIX + origin.key)
        editPrefs.apply()
        edit.origins.forEach { clearFailure(it) }
        invalidate()
        return edit.origins
    }

    private fun invalidate() {
        factories.clear()
        MtlsConfig.invalidateCache()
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
            ?: throw CertificateException(text(R.string.hv_server_cert_file_too_large, TOO_LARGE))
        val body = String(bytes, Charsets.ISO_8859_1)
        val certs = try {
            if (body.contains(PEM_BEGIN)) {
                PEM_RE.findAll(body).map { certificate(it.value.toByteArray(Charsets.ISO_8859_1)) }.toList()
            } else {
                listOf(certificate(bytes))
            }
        } catch (e: Exception) {
            throw CertificateException(text(R.string.hv_server_cert_file_not_cert, NOT_CERT), e)
        }
        if (certs.isEmpty()) throw CertificateException(text(R.string.hv_server_cert_file_not_cert, NOT_CERT))
        if (certs.size > MAX_CERTIFICATES) {
            throw CertificateException(text(R.string.hv_server_cert_file_too_many, TOO_MANY, certs.size))
        }
        return certs.distinct()
    }

    private fun certificate(bytes: ByteArray): X509Certificate =
        CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(bytes)) as? X509Certificate
            ?: throw CertificateException("invalid")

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

    /** True when [cert]'s SHA-256 fingerprint equals [expected] (case/separator agnostic). */
    fun fingerprintMatches(cert: X509Certificate, expected: String): Boolean {
        val want = expected.trim().replace(":", "").replace(" ", "").uppercase()
        val got = fingerprint(cert).replace(":", "")
        return want.isNotEmpty() && want == got
    }

    /** One line for a settings row. */
    fun summary(certs: List<X509Certificate>): String {
        val first = certs.firstOrNull() ?: return ""
        return if (certs.size > 1) {
            val more = " (+${certs.size - 1})"
            text(R.string.hv_server_cert_summary_more, "${nameOf(first.subjectX500Principal)}$more · expires ${MtlsConfig.dateOf(first.notAfter)}",
                nameOf(first.subjectX500Principal), certs.size - 1, MtlsConfig.dateOf(first.notAfter))
        } else {
            text(R.string.hv_server_cert_summary, "${nameOf(first.subjectX500Principal)} · expires ${MtlsConfig.dateOf(first.notAfter)}",
                nameOf(first.subjectX500Principal), MtlsConfig.dateOf(first.notAfter))
        }
    }

    /** Everything needed to check [cert] against the server, for the approval dialog. */
    fun details(cert: X509Certificate): String = buildString {
        append(
            if (isCa(cert)) text(R.string.hv_server_cert_detail_ca, "Certificate authority")
            else text(R.string.hv_server_cert_detail_pin, "Server certificate (pinned exactly)"),
        )
        append("\n").append(text(R.string.hv_server_cert_detail_subject, "Subject: ${nameOf(cert.subjectX500Principal)}",
            nameOf(cert.subjectX500Principal)))
        append("\n").append(text(R.string.hv_server_cert_detail_issuer, "Issuer: ${nameOf(cert.issuerX500Principal)}",
            nameOf(cert.issuerX500Principal)))
        names(cert).takeIf { it.isNotEmpty() }?.let {
            append("\n").append(text(R.string.hv_server_cert_detail_names, "For: ${it.joinToString(", ")}", it.joinToString(", ")))
        }
        append("\n").append(text(R.string.hv_server_cert_detail_expires, "Expires: ${MtlsConfig.dateOf(cert.notAfter)}",
            MtlsConfig.dateOf(cert.notAfter)))
        append("\n").append(text(R.string.hv_server_cert_detail_sha, "SHA-256: ${fingerprint(cert)}", fingerprint(cert)))
    }

    /** RFC 2253, with the e-mail address many private CAs carry as text: the plain form prints
     *  `1.2.840.113549.1.9.1=#1613…`, which nobody can check. */
    private fun nameOf(principal: X500Principal): String =
        principal.getName(X500Principal.RFC2253, mapOf("1.2.840.113549.1.9.1" to "emailAddress"))

    fun isCa(cert: X509Certificate): Boolean = cert.basicConstraints >= 0

    /** The certificate's own subject, as RFC 2253 spells it. */
    fun subject(cert: X509Certificate): String = nameOf(cert.subjectX500Principal)

    /** The certificate's own issuer, as RFC 2253 spells it. */
    fun issuer(cert: X509Certificate): String = nameOf(cert.issuerX500Principal)

    /** Expired or not valid yet: such a certificate is not offered for approval. */
    fun isCurrent(cert: X509Certificate): Boolean =
        try { cert.checkValidity(); true } catch (_: CertificateException) { false }

    /** The DNS names and addresses in the certificate's SAN. */
    internal fun names(cert: X509Certificate): List<String> = try {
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
            throw CertificateException("read")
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
        val stored = storedForConnection(prefs, origin) ?: return
        conn.sslSocketFactory = factories.computeIfAbsent("${origin.key}|$stored") {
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

        private val platform: X509ExtendedTrustManager? by lazy {
            if (anchors.isEmpty()) return@lazy null
            val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null, null)
                anchors.forEachIndexed { i, cert -> setCertificateEntry("trusted-$i", cert) }
            }
            TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
                .apply { init(store) }
                .trustManagers.filterIsInstance<X509ExtendedTrustManager>().firstOrNull()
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
            if (session == null) refuse(Reason.ORIGIN_MISMATCH, origin)
            val host = session.peerHost?.let { MtlsConfig.normaliseHost(it) }
            if (host != origin.host || session.peerPort != origin.port) refuse(Reason.ORIGIN_MISMATCH, origin)
            val tm = try { platform } catch (e: Exception) {
                refuse(Reason.STORE_UNREADABLE, origin, e)
            } ?: refuse(Reason.STORE_UNREADABLE, origin)
            if (anchors.none { isCurrent(it) } || expiredAnchorUsed(chain.orEmpty())) {
                refuse(Reason.EXPIRED, origin)
            }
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

        private fun expiredAnchorUsed(chain: Array<out X509Certificate>): Boolean = chain.any { cert ->
            anchors.any { anchor ->
                !isCurrent(anchor) && cert.issuerX500Principal == anchor.subjectX500Principal &&
                    try { cert.verify(anchor.publicKey); true } catch (_: Exception) { false }
            }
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

    private fun notAServer(): Nothing = throw CertificateException("not-server")

    // ---- saying what went wrong --------------------------------------------------------------

    /** The named reason if [error] (or its cause chain) came from an approved-server refusal. */
    fun reasonOf(error: Throwable): Reason? =
        causes(error).firstNotNullOfOrNull { (it as? Refusal)?.reason }

    /**
     * What a person can do about a failed connection when the server's certificate is the
     * cause, or null when it is not. "Could not reach the entity" sends someone to check a URL
     * and a key that were both right.
     */
    fun explain(error: Throwable): String? {
        val chain = causes(error)
        chain.firstNotNullOfOrNull { it as? Refusal }?.let { return refusalMessage(it.reason, it.origin) }
        val wrongName = chain.any {
            it is SSLPeerUnverifiedException ||
                it is CertificateException && NAME_MISMATCH.containsMatchIn(it.message.orEmpty())
        }
        return when {
            wrongName -> text(R.string.hv_server_cert_error_wrong_name,
                "The server's certificate is for a different host name. Use the name the certificate was issued for.")
            chain.any { it is CertificateException || it is CertPathValidatorException } ->
                text(R.string.hv_server_cert_error_untrusted,
                    "This phone does not trust the server's certificate. If it comes from your own CA, or signs itself, set it under Server certificate.")
            else -> null
        }
    }

    private fun refusalMessage(reason: Reason, origin: String): String {
        val generic = "Server certificate refused for $origin (${reason.token})"
        return when (reason) {
            Reason.NOT_TRUSTED -> text(R.string.hv_server_cert_error_mismatch,
                "Server certificate does not match the one you trusted for $origin", origin)
            Reason.EXPIRED -> text(R.string.hv_server_cert_error_expired, generic, origin, reason.token)
            Reason.CANNOT_CHECK -> text(R.string.hv_server_cert_error_cannot_check, generic, origin, reason.token)
            Reason.STORE_UNREADABLE -> text(R.string.hv_server_cert_error_unreadable, generic, origin, reason.token)
            Reason.ORIGIN_MISMATCH -> text(R.string.hv_server_cert_error_origin, generic, origin, reason.token)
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
    private const val TOO_LARGE = "That file is too large to be a certificate"
    private const val NOT_CERT = "That file is not a PEM or DER certificate"
    private const val TOO_MANY = "That file holds %1\$d certificates; choose only your own CA"
}
