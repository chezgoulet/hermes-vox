package com.hermesvox.core

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting
import com.hermesvox.Profiles
import com.hermesvox.VoxLog
import java.net.IDN
import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory

/**
 * One immutable view of the TLS choice made for a request: which profile, which origin, the
 * explicit alias selected for `(profileId, origin)`, and the profile-switch generation it was
 * read under. A snapshot with an old generation is stale: [Entity.open] carries the
 * session's generation and fencing rejects a request opened under a superseded profile.
 */
data class ConnectionSnapshot(
    val profileId: String,
    val origin: MtlsConfig.Origin?,
    val alias: String?,
    val generation: Long,
)

/**
 * Per-origin mTLS client certificate configuration and SSLSocketFactory management.
 *
 * Scopes client certificates strictly by HTTPS origin (host + port).
 * Integrates directly with [HttpsURLConnection]. The server is verified by the platform's trust
 * manager, or by [ServerTrust] on an origin the owner approved a server certificate for.
 */
object MtlsConfig {
    /** Legacy device-wide key prefix: read only to migrate to the active profile once. */
    const val PREF_PREFIX = "mtls_alias_"

    /** Explicit per-profile binding: `(profileId, origin) -> alias`. */
    const val PROFILE_PREFIX = "mtls_profile_alias_"

    /**
     * A TLS origin: the normalised host (see [normaliseHost]) and the port.
     *
     * [host] is always the ASCII form, with IPv6 brackets stripped, so it can be
     * compared with the peer the socket reports. [key] puts the brackets back for an
     * IPv6 literal: as a preference key "::1:443" would be indistinguishable from a
     * host named "::1:443", and a key that can be misread is a key that can be written
     * to the wrong origin.
     */
    data class Origin(val host: String, val port: Int) {
        val key: String get() = if (host.contains(':')) "[$host]:$port" else "$host:$port"
    }

    /**
     * Why no client certificate was attached.
     *
     * Every failure used to look the same from the outside — "no certificate sent", a bare
     * 401 from the server — so "the app never sent one" and "the server rejected the one it
     * got" were indistinguishable. Each reason has one stable token: it is the `reason=` in
     * the log line and the text the settings row shows. [label] is the sentence for a
     * person; it never contains key material.
     */
    enum class Reason(val token: String, val label: String) {
        ORIGIN_UNPARSEABLE("origin-unparseable", "the address is not an HTTPS origin"),
        NO_CONTEXT("no-context", "the app could not read its settings"),
        NO_PROVIDER("no-provider", "the certificate store is not available"),
        NO_ALIAS("no-alias", "no certificate is chosen for this address"),
        CERT_UNAVAILABLE("cert-unavailable", "the chosen certificate is missing or revoked"),
        KEY_UNAVAILABLE("key-unavailable", "its private key is missing, locked or revoked"),
        ORIGIN_MISMATCH("origin-mismatch", "the connection went to a different host"),
        ORIGIN_UNVERIFIED("origin-unverified", "the connection's origin could not be verified"),
        PICKER_CANCELLED("picker-cancelled", "the certificate picker was dismissed"),
        PROFILE_SWITCHED("profile-switched", "profile-switched"),
    }

    /** The last named failure, with the origin key (`host:port`) it happened on. */
    data class Failure(val reason: Reason, val host: String)

    @Volatile private var appContext: Context? = null
    @Volatile private var appPrefs: SharedPreferences? = null
    @Volatile private var activeProvider: MtlsKeyProvider? = null
    @Volatile private var testPrefs: SharedPreferences? = null
    @Volatile private var lastFailure: Failure? = null
    /** The device sink for the one failure line. Installed by [init]; a JVM test installs
     *  its own (or none) so nothing here depends on android.util.Log. */
    @Volatile private var logSink: ((String) -> Unit)? = null
    private val socketFactoryCache = ConcurrentHashMap<String, SSLSocketFactory>()
    private val generationCounter = AtomicLong(0L)
    @Volatile private var latestSnapshot: ConnectionSnapshot? = null

    /**
     * Installs the process-wide runtime facts: the application context, the preference
     * store and the KeyChain provider.
     *
     * Called once, from `VoxApplication.onCreate`. It used to be called from two
     * activities' `onCreate`, which left every path that runs before an activity — a
     * service, a background probe, a cold turn — with `appContext == null`, and a null
     * context here means "no certificate sent", silently. Idempotent, so a second call
     * (a test harness, a future entry point) changes nothing.
     */
    fun init(context: Context, prefs: SharedPreferences? = null) {
        val app = context.applicationContext
        appContext = app
        if (prefs != null) appPrefs = prefs
        if (activeProvider == null) activeProvider = AndroidKeyChainProvider(app)
        if (logSink == null) logSink = { VoxLog.w(it) }
    }

    /** Overrides the [MtlsKeyProvider] for JVM unit testing. */
    @VisibleForTesting
    internal fun setProviderForTest(provider: MtlsKeyProvider?) {
        activeProvider = provider
        invalidateCache()
    }

    /** Overrides [SharedPreferences] for JVM unit testing. */
    @VisibleForTesting
    internal fun setPrefsForTest(prefs: SharedPreferences?) {
        testPrefs = prefs
        lastFailure = null
        invalidateCache()
    }

    /** Collects (or silences) the failure line in a JVM test. */
    @VisibleForTesting
    internal fun setLogSinkForTest(sink: ((String) -> Unit)?) {
        logSink = sink
    }

    /**
     * Records one named failure and logs it ONCE — on the transition, not on every
     * request — as `event=mtls state=unavailable reason=<token> host=<origin key>`.
     * Repeated failures of the same kind for the same origin are silent.
     */
    internal fun unavailable(reason: Reason, host: String?) {
        val failure = Failure(reason, host.orEmpty())
        synchronized(this) {
            if (lastFailure == failure) return
            lastFailure = failure
        }
        logSink?.invoke("event=mtls state=unavailable reason=${reason.token} host=${failure.host}")
    }

    /** The named failure recorded for [origin], if it is still the current one. */
    fun failureFor(origin: Origin): Reason? =
        lastFailure?.takeIf { it.host == origin.key }?.reason

    /** The most recent failure, whatever origin it was on — for the settings summary. */
    fun lastFailure(): Failure? = lastFailure

    /** A certificate landed on [origin]: the previous failure there no longer describes
     *  the app's state, so clear it (and let a later failure be logged again). */
    internal fun clearFailure(origin: Origin) {
        synchronized(this) {
            if (lastFailure?.host == origin.key) lastFailure = null
        }
    }

    /** Clears cached SSLSocketFactories. */
    fun invalidateCache() {
        socketFactoryCache.clear()
    }

    /** The current profile-switch generation (monotonic; bumped by [resetForProfileSwitch]). */
    fun generation(): Long = generationCounter.get()

    /** The snapshot taken by the most recent [applyIfConfigured] / [snapshotFor] call. */
    fun currentSnapshot(): ConnectionSnapshot? = latestSnapshot

    /**
     * The connection view for [profileId] + [url]: origin parsed from the URL, alias looked up
     * ONLY under `(profileId, origin)`, and the current generation. [prefs] defaults to the
     * process/environment preference store.
     */
    fun snapshotFor(
        profileId: String,
        url: String,
        prefs: SharedPreferences? = null,
        record: Boolean = true,
    ): ConnectionSnapshot {
        val store = prefs ?: testPrefs ?: appPrefs ?: appContext?.getSharedPreferences(PREF_STORE, Context.MODE_PRIVATE)
        val origin = originOf(url)
        val alias = if (store != null && origin != null && profileId.isNotBlank()) {
            getAlias(store, profileId, origin)
        } else null
        val snap = ConnectionSnapshot(profileId, origin, alias, generationCounter.get())
        if (record) latestSnapshot = snap
        return snap
    }

    /**
     * Reset connection/TLS state on a profile switch: bump the generation (so old snapshots
     * are stale), drop every cached socket factory and failure state, and record the new
     * profile the next request will bind to. Returns the new generation.
     */
    fun resetForProfileSwitch(profileId: String): Long {
        synchronized(this) {
            val g = generationCounter.incrementAndGet()
            socketFactoryCache.clear()
            lastFailure = null
            latestSnapshot = ConnectionSnapshot(profileId, null, null, g)
            return g
        }
    }

    /** The live profile id derived from the given preference store (never a second stored id). */
    fun activeProfileId(prefs: SharedPreferences): String =
        Profiles.activeId { k -> prefs.getString(k, "").orEmpty() }

    /** Whether an explicit record exists for `(profileId, origin)` (even an explicit none). */
    fun hasRecord(prefs: SharedPreferences, profileId: String, origin: Origin): Boolean =
        profileId.isNotBlank() && prefs.contains(prefKey(profileId, origin))

    /** The legacy device-wide key, kept only for one-time migration. */
    internal fun legacyKey(origin: Origin): String = PREF_PREFIX + origin.key

    /** The explicit per-profile key. */
    fun prefKey(profileId: String, origin: Origin): String = PROFILE_PREFIX + profileId + "_" + origin.key

    /**
     * Move every legacy device-wide alias (`mtls_alias_<origin>`) onto [profileId]'s explicit
     * records, once, unless that profile already has a record for the origin. Legacy keys are
     * removed after migration, so no other profile can later receive them by accident.
     */
    fun migrateLegacy(prefs: SharedPreferences, profileId: String): Int {
        if (profileId.isBlank()) return 0
        // Legacy migration is granted to the active profile only and consumes the keys, so
        // no other profile can ever receive the device-wide alias by being handed its id.
        if (profileId != activeProfileId(prefs)) return 0
        val legacy = prefs.all.keys.filter { it.startsWith(PREF_PREFIX) && !it.startsWith(PROFILE_PREFIX) }
        if (legacy.isEmpty()) return 0
        val editor = prefs.edit()
        // Pin the id this migration used as the live copy: if no profile list/record exists
        // yet and a later probe adopts a host-derived name before first seeding, the first
        // profile must still converge on the id that owns the migrated certificate record.
        editor.putString(Profiles.K_ID, profileId)
        var moved = 0
        for (k in legacy) {
            val origin = originFromKey(k) ?: continue
            val value = prefs.getString(k, null)
            val target = prefKey(profileId, origin)
            if (!prefs.contains(target)) {
                editor.putString(target, value?.trim().orEmpty())
                moved++
            }
            editor.remove(k)
        }
        editor.apply()
        invalidateCache()
        return moved
    }

    /**
     * Seed the explicit record for [profileId] + [origin] when the profile has none yet, on
     * save. A legacy alias for the origin, if still present, is migrated here; otherwise
     * [alias] is written (or an explicit empty record when no certificate is configured).
     * Existing records are never overwritten.
     */
    fun seedOnSave(
        prefs: SharedPreferences,
        profileId: String,
        origin: Origin,
        alias: String?,
        allowLegacy: Boolean = true,
    ) {
        if (profileId.isBlank()) return
        val key = prefKey(profileId, origin)
        if (prefs.contains(key)) return
        // Legacy migration belongs to the active profile only: a non-active profile may get
        // its explicit record (or explicit none), but it never consumes the legacy alias.
        val canLegacy = allowLegacy && profileId == activeProfileId(prefs)
        val clean = alias?.trim()?.takeIf { it.isNotEmpty() }
            ?: if (canLegacy) prefs.getString(legacyKey(origin), null)?.trim()?.takeIf { it.isNotEmpty() } else null
        val editor = prefs.edit().putString(key, clean.orEmpty())
        if (canLegacy && prefs.contains(legacyKey(origin))) editor.remove(legacyKey(origin))
        editor.apply()
        invalidateCache()
        clearFailure(origin)
    }

    /** Parse `host:port` / `[v6]:port` from a legacy preference key. */
    private fun originFromKey(key: String): Origin? {
        val raw = key.removePrefix(PREF_PREFIX)
        if (raw.isEmpty()) return null
        val colon = raw.lastIndexOf(':')
        if (colon <= 0) return null
        val port = raw.substring(colon + 1).toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        var host = raw.substring(0, colon)
        if (host.startsWith("[") && host.endsWith("]") && host.length > 2) host = host.substring(1, host.length - 1)
        val normal = normaliseHost(host) ?: return null
        return Origin(normal, port)
    }

    /** scheme://authority — the authority ends at the first path, query or fragment. */
    private val ORIGIN_RE = Regex("^([A-Za-z][A-Za-z0-9+.\\-]*)://([^/?#]*)")

    /** A DNS name / IPv4 literal / percent-escaped reg-name. No spaces, no colon. */
    private val HOST_RE = Regex("^[A-Za-z0-9._~%\\-]+$")

    /**
     * Extracts the canonical [Origin] from a URL string, or null when the string is not a
     * usable HTTPS origin.
     *
     * This is the key every certificate decision is stored and compared under, so it is
     * parsed here once, by hand, rather than through `URI`/`URL`:
     *
     *  * `URI.host` is **null** for a non-ASCII host, and `URL.host` is null for one on
     *    Android — either way an IDN gateway would silently end up with no certificate.
     *    The host is converted to its ASCII (punycode) form first, which is also what the
     *    TLS layer will connect to, so both sides agree on one spelling.
     *  * `URI.host` keeps an IPv6 literal's **brackets** (`[2001:db8::1]`) while a socket
     *    reports the bare address, so an IPv6 literal could never match and the
     *    certificate would never be sent. Brackets are stripped and the address is
     *    canonicalised (`2001:db8:0:0::1` and `2001:db8::1` are one origin).
     *
     * Everything else is rejected (plain http, a non-numeric port, a malformed authority)
     * so a caller can name the reason instead of pretending no certificate was configured.
     */
    fun originOf(urlString: String): Origin? {
        val trimmed = urlString.trim()
        if (trimmed.isEmpty()) return null
        val m = ORIGIN_RE.find(trimmed) ?: return null
        if (!m.groupValues[1].equals("https", ignoreCase = true)) return null
        // userinfo ends at the LAST '@': a password may contain one.
        val hostPort = m.groupValues[2].substringAfterLast('@')
        if (hostPort.isEmpty()) return null
        val split = splitHostPort(hostPort) ?: return null
        val host = normaliseHost(split.first) ?: return null
        val port = when {
            split.second.isNullOrEmpty() -> 443
            else -> split.second!!.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        }
        return Origin(host, port)
    }

    /** `host[:port]`, with an IPv6 literal in brackets as RFC 3986 requires. */
    private fun splitHostPort(hostPort: String): Pair<String, String?>? {
        if (hostPort.startsWith("[")) {
            val close = hostPort.indexOf(']')
            if (close <= 1) return null
            val host = hostPort.substring(0, close + 1)
            val rest = hostPort.substring(close + 1)
            if (rest.isEmpty()) return host to null
            if (!rest.startsWith(":")) return null
            return host to rest.substring(1)
        }
        // An IPv6 literal must be bracketed (RFC 3986). Unbracketed, "2001:db8::1:8642"
        // cannot say which of those groups is the port, and guessing is how one origin
        // gets filed under another — so it is refused, not interpreted.
        if (hostPort.contains(':')) {
            val colon = hostPort.lastIndexOf(':')
            if (hostPort.substring(0, colon).contains(':')) return null
        }
        val colon = hostPort.lastIndexOf(':')
        if (colon < 0) return hostPort to null
        val port = hostPort.substring(colon + 1)
        if (port.isEmpty()) return hostPort.substring(0, colon) to null
        if (!port.all { it.isDigit() }) return hostPort to null
        return hostPort.substring(0, colon) to port
    }

    /**
     * The one spelling of a host: ASCII, case-folded, no brackets, no trailing root dot,
     * IPv6 literals in canonical compressed form.
     *
     * Used for both sides of every comparison — the origin in preferences and the peer a
     * socket reports — so the two can never disagree about spelling (which is how an IPv6
     * or IDN gateway ended up sending no certificate, silently). Returns null for a host
     * that cannot be a TLS origin at all.
     */
    internal fun normaliseHost(raw: String): String? {
        var h = raw.trim()
        if (h.startsWith("[") && h.endsWith("]") && h.length > 2) h = h.substring(1, h.length - 1)
        if (h.isEmpty()) return null
        if (h.any { it.code >= 128 }) {
            h = try { IDN.toASCII(h, IDN.ALLOW_UNASSIGNED) } catch (_: Exception) { return null }
        }
        h = h.trimEnd('.')
        if (h.isEmpty()) return null
        if (h.contains(':')) {
            // An IPv6 literal: canonicalise through InetAddress, which never does DNS for
            // a literal (there is no name to resolve).
            return try { compressV6(InetAddress.getByName(h).hostAddress) } catch (_: Exception) { null }
        }
        if (!HOST_RE.matches(h)) return null
        return h.lowercase(Locale.ROOT)
    }

    /**
     * One spelling for an IPv6 literal (RFC 5952: lower case, no leading zeros, the
     * longest run of zero groups — two or more — written as `::`), because
     * `InetAddress.getHostAddress` expands every group. Equality is all the guard needs,
     * but the origin key is also what a log line and a preference carry, and
     * `[0:0:0:0:0:0:0:1]:8642` is unreadable next to `[::1]:8642`.
     */
    private fun compressV6(expanded: String): String {
        val groups = expanded.split(':')
        if (groups.size != 8) return expanded
        var bestStart = -1
        var bestLen = 0
        var i = 0
        while (i < groups.size) {
            if (groups[i] != "0") { i++; continue }
            var j = i
            while (j < groups.size && groups[j] == "0") j++
            if (j - i > bestLen) { bestLen = j - i; bestStart = i }
            i = j
        }
        if (bestLen < 2) return expanded
        val head = groups.subList(0, bestStart).joinToString(":")
        val tail = groups.subList(bestStart + bestLen, groups.size).joinToString(":")
        return "$head::$tail"
    }

    /**
     * What a Save may do with the alias for [finalOrigin].
     *
     * [Write] with a null alias means "remove whatever this origin held"; [Leave] means
     * "this origin is not the subject of the edit, do not touch its certificate".
     */
    sealed class SaveAlias {
        object Leave : SaveAlias()
        data class Write(val alias: String?) : SaveAlias()
    }

    /**
     * The origin-binding rule, in one testable place.
     *
     * A certificate belongs to the origin it was explicitly chosen on:
     *
     *  * the user chose it while the address field spelled [finalOrigin] → write it;
     *  * the address changed away from [initialOrigin] and was not chosen for again →
     *    write nothing and clear [finalOrigin]. An alias must never travel to a new host
     *    because the edit left it on screen: that would silently make the old host's
     *    client certificate the new host's credential, while the row still showed the old
     *    alias and read as confirmation;
     *  * otherwise (the address is unchanged) → leave the stored value alone, which keeps
     *    a certificate configured in an earlier session.
     */
    fun saveAlias(
        initialOrigin: Origin?,
        chosenFor: Origin?,
        alias: String?,
        finalOrigin: Origin,
    ): SaveAlias {
        val clean = alias?.trim()?.takeIf { it.isNotEmpty() }
        if (finalOrigin == chosenFor) return SaveAlias.Write(clean)
        if (finalOrigin != initialOrigin) return SaveAlias.Write(null)
        return SaveAlias.Leave
    }

    /**
     * Applies one Save of the certificate row: [saveAlias] decides Write/Leave, a Write is
     * stored for `(profileId, finalOrigin)`, and the resolved alias — the Write alias, or
     * null on Leave — is handed to [seedOnSave]. On Leave the raw on-screen alias is never
     * seeded: a certificate chosen for another origin can therefore never land on this one.
     */
    fun saveAndSeed(
        prefs: SharedPreferences,
        profileId: String,
        initialOrigin: Origin?,
        chosenFor: Origin?,
        alias: String?,
        finalOrigin: Origin,
    ): SaveAlias {
        val rule = saveAlias(initialOrigin, chosenFor, alias, finalOrigin)
        val resolved = when (rule) {
            is SaveAlias.Write -> {
                setAlias(prefs, profileId, finalOrigin, rule.alias)
                rule.alias
            }
            SaveAlias.Leave -> null
        }
        seedOnSave(prefs, profileId, finalOrigin, resolved, allowLegacy = finalOrigin == initialOrigin)
        return rule
    }

    /**
     * Retrieves the explicit certificate alias for `(profileId, origin)`, or null when this
     * profile has no certificate there. There is NO fallback to another profile or to a
     * device-wide alias: an absent record is a missing certificate. A legacy device-wide key
     * is migrated lazily to the active profile the first time it is consulted, and removed.
     */
    fun getAlias(prefs: SharedPreferences, profileId: String, origin: Origin): String? {
        if (profileId.isBlank()) return null
        val key = prefKey(profileId, origin)
        val stored = prefs.getString(key, null)
        if (stored != null) return stored.trim().takeIf { it.isNotEmpty() }
        // Legacy migration is granted to the active profile only, and consumes the key so
        // a different profile can never inherit it afterwards.
        if (profileId == activeProfileId(prefs)) {
            val legacy = prefs.getString(legacyKey(origin), null)
            if (legacy != null) {
                val clean = legacy.trim()
                prefs.edit().apply {
                    putString(key, clean)
                    remove(legacyKey(origin))
                }.apply()
                invalidateCache()
                clearFailure(origin)
                return clean.takeIf { it.isNotEmpty() }
            }
        }
        return null
    }

    /** Sets or removes the explicit certificate alias for `(profileId, origin)`. */
    fun setAlias(prefs: SharedPreferences, profileId: String, origin: Origin, alias: String?) {
        if (profileId.isBlank()) return
        val key = prefKey(profileId, origin)
        val editor = prefs.edit()
        // Clearing writes an explicit empty record (not a delete): absence could otherwise
        // let a legacy alias be migrated later and resurrect the certificate the user cleared.
        if (alias.isNullOrBlank()) {
            editor.putString(key, "")
        } else {
            editor.putString(key, alias.trim())
        }
        // An explicit choice on the active profile supersedes a lingering legacy alias for
        // this origin; remove it so it can never be migrated to another profile later.
        if (profileId == activeProfileId(prefs)) editor.remove(legacyKey(origin))
        editor.apply()
        invalidateCache()
        clearFailure(origin)
    }

    /**
     * Builds or returns a cached [SSLSocketFactory] containing an [MtlsKeyManager]
     * for [origin] with [alias]. [serverTrust] is [ServerTrust]'s stored value for the origin,
     * null when the owner approved no server certificate for it.
     */
    fun getSocketFactory(
        origin: Origin,
        alias: String,
        customProvider: MtlsKeyProvider? = null,
        serverTrust: String? = null,
        profileId: String = "",
    ): SSLSocketFactory? {
        val provider = customProvider ?: activeProvider ?: return null
        val cacheKey = "$profileId|${origin.key}:$alias\n${serverTrust.orEmpty()}"
        return socketFactoryCache.computeIfAbsent(cacheKey) {
            val km = MtlsKeyManager(origin.host, origin.port, alias, provider)
            val ctx = SSLContext.getInstance("TLS")
            // A null TrustManager is the platform's own verification: the case for every origin
            // the owner has not approved a server certificate for.
            val trust = serverTrust?.let { arrayOf(ServerTrust.trustManager(origin, it)) }
            ctx.init(arrayOf<KeyManager>(km), trust, null)
            ctx.socketFactory
        }
    }

    /**
     * Applies the owner's TLS choices for [url]'s origin to [conn]: the server certificate they
     * approved ([ServerTrust]) and the client certificate they chose.
     *
     * Returns null when a client certificate was attached, otherwise the [Reason] it was not —
     * recorded and logged once by [unavailable] on the way out, so a caller that only
     * wants the connection (every request path) can keep ignoring the result.
     */
    fun applyIfConfigured(
        conn: HttpsURLConnection,
        url: String,
        explicitPrefs: SharedPreferences? = null,
        profileId: String,
        expectedGeneration: Long? = null,
    ): Reason? {
        // 0.11 connection policy: no keep-alive reuse across requests/profile switches. Every
        // gateway request opens a fresh TLS handshake for the profile that owns it.
        conn.setRequestProperty("Connection", "close")
        val origin = originOf(url)
        if (origin == null) {
            unavailable(Reason.ORIGIN_UNPARSEABLE, authorityOf(url))
            return Reason.ORIGIN_UNPARSEABLE
        }
        // Fence BEFORE any lookup/migration/snapshot: a stale request must have no side
        // effects, not even consuming a legacy alias or stamping latestSnapshot.
        if (expectedGeneration != null && expectedGeneration != generationCounter.get()) {
            unavailable(Reason.PROFILE_SWITCHED, origin.key)
            return Reason.PROFILE_SWITCHED
        }
        val prefs = explicitPrefs
            ?: testPrefs
            ?: appPrefs
            ?: appContext?.getSharedPreferences(PREF_STORE, Context.MODE_PRIVATE)
        if (prefs == null) {
            unavailable(Reason.NO_CONTEXT, origin.key)
            return Reason.NO_CONTEXT
        }
        val snap = snapshotFor(profileId, url, prefs, record = true)
        val pid = profileId
        // The approved server certificate first, and on its own: every way out below that attaches
        // no client certificate must still verify the server by it.
        ServerTrust.applyIfConfigured(conn, url, prefs)
        val alias = if (pid.isBlank()) null else getAlias(prefs, pid, origin)
        if (alias == null) {
            unavailable(Reason.NO_ALIAS, origin.key)
            return Reason.NO_ALIAS
        }
        val factory = getSocketFactory(
            origin, alias,
            serverTrust = ServerTrust.storedForConnection(prefs, origin),
            profileId = pid,
        )
        if (factory == null) {
            unavailable(Reason.NO_PROVIDER, origin.key)
            return Reason.NO_PROVIDER
        }
        // Record the actual selection, not just the pre-read snapshot (legacy migration may
        // have supplied the alias), with the generation it was made under.
        latestSnapshot = snap.copy(alias = alias)
        conn.sslSocketFactory = factory
        clearFailure(origin)
        return null
    }

    /** A certificate was chosen for [origin] (not yet saved): the picker's own "dismissed"
     *  reason no longer describes the row. */
    fun notePicked(origin: Origin) = clearFailure(origin)

    /** The certificate picker came back empty. Settings calls this so a dismissal is a
     *  named reason too, not a row that quietly says "None". */
    fun notePickerCancelled(origin: Origin) = unavailable(Reason.PICKER_CANCELLED, origin.key)

    /**
     * The certificate behind [alias] as a person can check it:
     * `CN=gateway-client · expires 2027-04-01`.
     *
     * The row used to show the KeyChain alias, which is an opaque store key: approving
     * "mtls-3f2a" is not consent to anything a person can verify. The subject and expiry
     * are read from the certificate itself.
     *
     * Reads the provider — on a device that is a blocking KeyChain IPC — so callers must
     * be off the UI thread. Returns null (and names the reason) when the store no longer
     * has the certificate.
     */
    fun describe(origin: Origin, alias: String): String? {
        val chain = try { activeProvider?.getCertificateChain(alias) } catch (_: Throwable) { null }
        val leaf = chain?.firstOrNull()
        if (leaf == null) {
            unavailable(Reason.CERT_UNAVAILABLE, origin.key)
            return null
        }
        return "${subjectOf(leaf)} · expires ${dateOf(leaf.notAfter)}"
    }

    /**
     * The certificate's own subject, as RFC 2253 spells it (`CN=gateway-client,O=…`).
     *
     * The whole Name, not a hand-picked CN: parsing a DN to find one component is a
     * quoting problem (escaped commas, quoted values) with no upside here, and the full
     * subject is what the certificate actually says. `javax.naming` is not on Android, so
     * this is also the only spelling that works on the platform and in the JVM tests.
     */
    internal fun subjectOf(cert: java.security.cert.X509Certificate): String =
        cert.subjectX500Principal.name

    /** UTC, so the date is the certificate's, not the phone's timezone guess. */
    internal fun dateOf(date: java.util.Date): String =
        java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US)
            .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
            .format(date)

    /** The authority of [url] for a failure line, when it cannot even be parsed. */
    private fun authorityOf(url: String): String? =
        ORIGIN_RE.find(url.trim())?.groupValues?.get(2)
            ?.substringAfterLast('@')
            ?.takeIf { it.isNotEmpty() }

    private const val PREF_STORE = "hv"
}
