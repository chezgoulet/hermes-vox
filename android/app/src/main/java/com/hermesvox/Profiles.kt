package com.hermesvox

import com.hermesvox.core.JArr
import com.hermesvox.core.JObj
import com.hermesvox.core.JStr
import com.hermesvox.core.Json
import com.hermesvox.core.JsonException
import java.security.MessageDigest
import java.util.Locale

/**
 * Profiles — saved connections, one active at a time (#174).
 *
 * The list comes from the host (#371/#384): [ProfilesAsk] asks the agent in conversation on
 * connect and on an explicit refresh, proves every name with `/v1/models`, and [HostProfiles]
 * folds the proven list in — so the user never types the agent's name. The answer is cached:
 * opening the switcher reads it instantly. What
 * stays the user's is the connection itself — a Hermes profile is addressed by its base URL
 * (`https://host/p/<name>`) and needs its own key, so a profile here is the whole connection:
 * name, base URL, key, model, agent name, session scope and provider.
 *
 * The rest of the app keeps reading the one active connection from the ordinary prefs
 * (`url`, `key`, `model`, …). Switching writes the chosen profile into those keys, and the
 * session is rebuilt from them — so **a switch starts a new conversation**:
 * `previous_response_id` resolves inside the profile's own store and must never cross over.
 *
 * A profile is also *how the agent presents*: its model ([model]/[provider]) and, since the
 * per-profile pass, its own voice and look — held in [Profile.own] and applied by
 * [ProfileScope]. Those live in the same prefs the rest of the app reads, so a switch is one
 * write and the being, the next utterance and the next turn all follow.
 *
 * Keys are stored exactly as the single connection's key is: sealed by [SecureStore]
 * before they reach this list. Normally that is the marked `enc1:` ciphertext; when the
 * phone's Keystore refuses to encrypt, [SecureStore.seal] keeps the value in app-private
 * storage as plaintext and sets `degraded` so the save site shows [SecureStore.DEGRADED_LINE]
 * — never silently, and never in the log. Nothing here logs, shows or decrypts a key.
 *
 * Pure JVM, so the registry's rules are proven off-device.
 */
object Profiles {

    const val PREF_LIST = "profiles"
    const val PREF_ACTIVE = "profile_active"
    /** Set once the one-time per-profile inheritance has run ([ProfileScope.migrate]). */
    const val PREF_SCOPED = "profile_scoped"

    /**
     * Live copy of the active profile's stable id, written with the connection on a save or
     * switch and pinned by legacy-certificate migration before any profile record exists.
     *
     * [Profile.id] is the identity certificates bind to, not the user's display label and not
     * the address: a rename or an address edit keeps it. The active registry record is the
     * source of truth whenever [PREF_LIST] has the active entry; this pref is only the live
     * pre-seed copy (no saved list yet, or a legacy install whose first profile has not been
     * seeded). It exists so a host-name adoption between startup migration and first seeding
     * cannot derive a different id and orphan the migrated certificate record.
     */
    const val K_ID = "profile_id"

    /** The connection prefs a profile owns. Voice (including `speech_rate`) and look are
     *  per profile too — see [ProfileScope] and the record's [Profile.own]. The model and
     *  provider are here. */
    const val K_URL = "url"
    const val K_KEY = "key"
    const val K_MODEL = "model"
    const val K_AGENT = "agent_name"
    const val K_SCOPE = "session_scope"
    const val K_PROVIDER = "provider"

    /**
     * The stable fallback id for a profile that has none yet: deterministic from its label and
     * address, so an old record decodes to the same id on every read and the first seeded
     * profile matches the id the live prefs already used for its certificate. Once persisted,
     * later edits preserve the id rather than deriving a new one.
     */
    fun idFor(name: String, url: String): String {
        val key = name.trim().lowercase(Locale.ROOT) + "\n" +
            HostProfiles.address(url).lowercase(Locale.ROOT)
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        return "p_" + digest.take(8).joinToString("") { "%02x".format(it) }
    }

    /** [p] with a stable, non-blank id (an empty explicit id is repaired deterministically). */
    fun withId(p: Profile): Profile =
        if (p.id.isNotBlank()) p else p.copy(id = idFor(p.name, p.url))

    /**
     * The longest saved host name. #384: the profile list comes from the host, whose names
     * follow Hermes' own `[a-z0-9][a-z0-9_-]{0,63}` — 64 characters. A smaller UI cap would
     * silently skip a name the host legitimately serves, so the registry's limit is the
     * host's own rule.
     */
    const val NAME_MAX = 64

    /** The longest display label a local rename may carry (a label is not a host id). */
    const val LABEL_MAX = 32

    /**
     * One saved connection. [keyEnc] is the stored (sealed) key, never the plain one in
     * normal operation; a Keystore refusal can leave the plaintext fallback here only after
     * [SecureStore.seal] marked it degraded and the save site told the user.
     *
     * [own] is this profile's own voice and look ([ProfileScope.KEYS]): the settings that used
     * to be device-wide. A key that is absent here is not "unset" — it means the device-wide
     * value applies, which is what every profile written before 0.9.1 relies on. The model is
     * [model]/[provider] above, per profile since #174.
     */
    data class Profile(
        val name: String,
        val url: String,
        val keyEnc: String,
        val model: String = "hermes-agent",
        val agentName: String = "",
        val scope: String = "",
        val provider: String = "",
        val own: Map<String, String> = emptyMap(),
        /** Stable identity across renames and address edits; never the display label. */
        val id: String = idFor(name, url),
    )

    /** The current single connection, as a profile named [name]. */
    fun fromPrefs(name: String, get: (String) -> String): Profile {
        val n = name.trim()
        val u = get(K_URL).trim()
        return Profile(
            name = n,
            url = u,
            keyEnc = get(K_KEY),
            model = get(K_MODEL).ifBlank { "hermes-agent" },
            agentName = get(K_AGENT),
            scope = get(K_SCOPE),
            provider = get(K_PROVIDER),
            // The live id is threaded through so a settings edit or switch-away sync never
            // mints a new identity for the same profile; a legacy install falls back to the
            // deterministic id the first seed will use.
            id = get(K_ID).trim().ifBlank { idFor(n, u) },
        )
    }

    /** The pref writes that make [p] the active connection. */
    fun toPrefs(p: Profile): Map<String, String> = linkedMapOf(
        K_URL to p.url, K_KEY to p.keyEnc, K_MODEL to p.model.ifBlank { "hermes-agent" },
        K_AGENT to p.agentName, K_SCOPE to p.scope, K_PROVIDER to p.provider,
        K_ID to withId(p).id,
    )

    /**
     * The active profile's stable id, read from the live prefs getter. The active registry
     * record always wins over the live copy; [K_ID] covers the pre-seed window before a
     * record exists (and is pinned by legacy migration), and with neither a legacy install
     * derives the deterministic id the first seeded profile will get.
     */
    fun activeId(get: (String) -> String): String {
        val active = activeName(get)
        find(decode(get(PREF_LIST)), active)?.let { return withId(it).id }
        get(K_ID).trim().takeIf { it.isNotEmpty() }?.let { return it }
        val seedName = active.ifBlank { get(K_AGENT).trim().ifBlank { "Default" } }.take(NAME_MAX)
        return idFor(seedName, get(K_URL).trim())
    }

    /**
     * The profile being left, with its live connection values and its own voice/look captured.
     * Its stable [Profile.id] is preserved from [record], so switching away never rebinds its
     * client certificate to a different profile id.
     */
    fun syncAway(record: Profile, live: Profile, own: Map<String, String>): Profile =
        live.copy(id = withId(record).id, name = record.name, own = own)

    /** Add [p], or replace the profile named [replacing] (default: the same name). */
    fun upsert(list: List<Profile>, p: Profile, replacing: String = p.name): List<Profile> {
        val i = list.indexOfFirst { it.name.equals(replacing, ignoreCase = true) }
        return if (i < 0) list + p else list.toMutableList().also { it[i] = p }
    }

    fun find(list: List<Profile>, name: String): Profile? =
        list.firstOrNull { it.name.equals(name, ignoreCase = true) }

    /**
     * Add [p], or replace the saved profile at [p]'s exact address. The address is the
     * identity: a same-named profile on another host is a different connection and is
     * never replaced by a repair meant for this one.
     */
    fun upsertByAddress(list: List<Profile>, p: Profile): List<Profile> {
        val addr = HostProfiles.address(p.url).lowercase()
        if (addr.isBlank()) return list
        val i = list.indexOfFirst { HostProfiles.address(it.url).lowercase() == addr }
        return if (i < 0) list + p else list.toMutableList().also { it[i] = p }
    }

    /** The saved profile at [url]'s address, whatever its label (never a same-named row elsewhere). */
    fun findByAddress(list: List<Profile>, url: String): Profile? {
        val addr = HostProfiles.address(url).lowercase()
        if (addr.isBlank()) return null
        return list.firstOrNull { HostProfiles.address(it.url).lowercase() == addr }
    }

    /** Whether [p] is the live connection: both the active label and the saved address match. */
    fun isActiveConnection(active: String, activeUrl: String, p: Profile): Boolean =
        p.name.equals(active.trim(), ignoreCase = true) &&
            HostProfiles.address(activeUrl).lowercase() == HostProfiles.address(p.url).lowercase()

    /** Why a [rename] did not happen; null means it did. */
    enum class RenameError { UNKNOWN, UNCHANGED, BLANK, TOO_LONG, BAD_CHARS, DUPLICATE }

    /**
     * The registry after renaming [from] to [to], plus the active name after the same edit.
     *
     * The name is the user's label, not the host's id: a display label may carry capitals and
     * spaces, is 1–32 characters of letters/digits/space/`-`/`_` with at least one
     * alphanumeric, and must be unique against the other entries case-insensitively. A
     * rename touches **only** the name; the connection ([Profile.url], [Profile.keyEnc],
     * model, agent name, scope, provider and own values) is copied byte for byte. Unknown
     * names, and a label identical to the current one, return the list unchanged with a
     * reason. Renaming the active profile moves [active] with it.
     */
    /** What removing a saved profile did, and why it refused. */
    enum class RemoveError { UNKNOWN, ACTIVE }

    data class Removed(val list: List<Profile>, val error: RemoveError? = null) {
        val removed: Boolean get() = error == null
    }

    /**
     * Forget one saved profile on this phone. The host is untouched — this deletes what Vox
     * remembers (address, key, model, scope), which is the only way to clear a row for a
     * profile the host has stopped serving or that was a test.
     *
     * The active profile is refused: removing the connection under a live session would leave
     * the app pointing at an address it no longer has. Switch first, then remove. That keeps
     * the one-write rule simple, and the sheet says so in words instead of failing silently.
     */
    fun remove(list: List<Profile>, name: String, active: String): Removed {
        val target = list.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }
            ?: return Removed(list, RemoveError.UNKNOWN)
        if (target.name.equals(active.trim(), ignoreCase = true)) return Removed(list, RemoveError.ACTIVE)
        return Removed(list.filterNot { it === target })
    }

    fun rename(list: List<Profile>, from: String, to: String, active: String = ""): Rename {
        val i = list.indexOfFirst { it.name.equals(from.trim(), ignoreCase = true) }
        if (i < 0) return Rename(list, active, error = RenameError.UNKNOWN)
        val current = list[i]
        val name = to.trim()
        if (name == current.name) return Rename(list, active, error = RenameError.UNCHANGED)
        if (name.isEmpty()) return Rename(list, active, error = RenameError.BLANK)
        if (name.length > LABEL_MAX) return Rename(list, active, error = RenameError.TOO_LONG)
        fun labelChar(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' ||
            c == ' ' || c == '-' || c == '_'
        if (name.any { !labelChar(it) } || name.none { labelChar(it) && it != ' ' && it != '-' && it != '_' })
            return Rename(list, active, error = RenameError.BAD_CHARS)
        if (list.indices.any { k -> k != i && list[k].name.equals(name, ignoreCase = true) })
            return Rename(list, active, error = RenameError.DUPLICATE)
        val out = list.toMutableList()
        out[i] = current.copy(name = name)
        val newActive = if (active.equals(current.name, ignoreCase = true)) name else active
        return Rename(out, newActive, changed = true)
    }

    /** The outcome of [rename]: the list and active name to save, or why nothing changed. */
    data class Rename(
        val list: List<Profile>,
        val active: String,
        val changed: Boolean = false,
        val error: RenameError? = null,
    )

    /**
     * A pre-filled label for a changed address: its `/p/<name>` segment when it has one,
     * otherwise the host's first label, normalised to the display-label rules. Never blank.
     */
    fun suggestName(url: String): String {
        val address = HostProfiles.address(url)
        val segment = Regex("/p/([^/]+)$").find(address)?.groupValues?.get(1)
        val raw = segment ?: address.substringAfter("://", address)
            .substringBefore('/').substringBefore(':').substringBefore('.')
        val cleaned = raw.lowercase().map {
            if (it.isLetterOrDigit() || it == '-' || it == '_') it else ' '
        }.joinToString("").trim().replace(Regex("\\s+"), " ").take(LABEL_MAX).trim()
        return if (cleaned.any { it.isLetterOrDigit() }) cleaned else "profile"
    }

    /**
     * The label to offer after an address change, or null when the current label already
     * matches what the new address names. The decision is pure so the prompt can neither fire
     * on a label that is already honest nor stay silent on one that is not — comparing the
     * registry's *stored address* to the new one answered the wrong question.
     */
    fun suggestedLabel(url: String, current: String): String? {
        val s = suggestName(url)
        return if (s.equals(current.trim(), ignoreCase = true)) null else s
    }

    /**
     * The registry after [name] takes [live]'s connection as well as its label.
     *
     * A rename that follows an address change is not only a label edit: the entry would
     * otherwise keep the address it had before the edit, and the next discovery merge would
     * take the name-match branch and never repoint it. The connection fields come from the
     * live prefs (the values just saved); [live]'s own voice/look are carried by the caller.
     */
    fun adoptConnection(list: List<Profile>, name: String, live: Profile): List<Profile> =
        upsert(list, live.copy(name = name), name)

    /** The active profile's name, read from the store. Blank when nothing is active yet. */
    fun activeName(get: (String) -> String): String = get(PREF_ACTIVE).trim()

    /** The header label: the connection's name, once. The words live in [Header] so the
     *  title, the call screen and this one spelling cannot drift apart. */
    fun headerLabel(agent: String, active: String): String =
        Header.title(Header.connection(agent, active))

    fun encode(list: List<Profile>): String = Json.encode(list.map {
        val p = withId(it)
        linkedMapOf("id" to p.id, "name" to p.name, "url" to p.url, "key" to p.keyEnc, "model" to p.model,
            "agent" to p.agentName, "scope" to p.scope, "provider" to p.provider,
            // This profile's own voice and look. Absent (or empty) on a record written before
            // 0.9.1, which is what makes the device-wide fallback work for it.
            "own" to p.own)
    })

    /** Decode the saved list; anything unreadable is dropped rather than crashing the app. */
    fun decode(json: String): List<Profile> {
        if (json.isBlank()) return emptyList()
        val arr = try { Json.parse(json) as? JArr } catch (_: JsonException) { null } ?: return emptyList()
        return arr.items.mapNotNull { n ->
            val o = n as? JObj ?: return@mapNotNull null
            fun s(k: String) = (o[k] as? JStr)?.value.orEmpty()
            val name = s("name"); val url = s("url")
            if (name.isBlank() || url.isBlank()) null
            else Profile(name, url, s("key"), s("model").ifBlank { "hermes-agent" }, s("agent"), s("scope"), s("provider"),
                own = ownOf(o), id = s("id").trim().ifBlank { idFor(name, url) })
        }
    }

    /** The profile's own scoped values; a malformed or absent `own` reads as none. */
    private fun ownOf(o: JObj): Map<String, String> {
        val obj = o["own"] as? JObj ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        for ((k, v) in obj.fields) (v as? JStr)?.let { out[k] = it.value }
        return out
    }
}
