package com.hermesvox

/**
 * ProfileRefusals — the picker's in-memory memory of a saved profile whose key the host
 * refused (401/403), proven by a probe.
 *
 * A refusal is a fact about one saved connection: the profile, its address and the stored
 * key that was sent. It is deliberately **not** persisted in [Profiles.Profile] or in the
 * preferences:
 *
 *  * process death clears it (a new process has to prove the refusal again);
 *  * a refresh replaces the whole snapshot (so a fixed key or a changed host is not
 *    shadowed by a stale refusal);
 *  * a host switch invalidates it ([forHost]);
 *  * a sheet reopen on the same host keeps it (the switcher reads its cache, it does not
 *    silently forget what the last probe proved);
 *  * a saved-key change invalidates that row by construction: [Snapshot.isRefused] requires
 *    the stored `keyEnc` to match the key that was refused.
 *
 * Pure JVM so the state machine is proven off-device; the Android edge only stores one
 * [Snapshot] field and renders it.
 */
object ProfileRefusals {

    /** What caused the probe that produced a refusal. */
    enum class Origin(val token: String) {
        REFRESH("refresh"),
        CONNECT("connect"),
        REPROBE("reprobe"),
    }

    /** One refused saved profile: the row's identity and the probe's answer. */
    data class Entry(
        val name: String,
        val url: String,
        val keyEnc: String,
        val status: Int,
        val reason: String,
        val origin: Origin,
    )

    /**
     * The refusal snapshot for one host. [host] is the host base ([hostOf]); [entries] is
     * keyed by the normalised profile address so a rename does not orphan a refusal.
     */
    data class Snapshot(
        val host: String = "",
        val entries: Map<String, Entry> = emptyMap(),
    ) {
        /** True only when this exact saved connection's stored key was the one refused. */
        fun isRefused(p: Profiles.Profile): Boolean {
            val e = entries[key(p.url)] ?: return false
            return e.url == HostProfiles.address(p.url) && e.keyEnc == p.keyEnc
        }

        fun entryFor(p: Profiles.Profile): Entry? {
            val e = entries[key(p.url)] ?: return null
            return e.takeIf { it.url == HostProfiles.address(p.url) && it.keyEnc == p.keyEnc }
        }

        val refusedNames: List<String> get() = entries.values.map { it.name }
    }

    /** The host a snapshot belongs to: scheme, host and port, never the profile path. */
    fun hostOf(base: String): String = HostProfiles.rootBase(base).lowercase()

    /** The snapshot key for a profile address: normalised and case-insensitive. */
    fun key(url: String): String = HostProfiles.address(url).lowercase()

    fun empty(host: String = ""): Snapshot = Snapshot(host)

    /**
     * Keep [snapshot] only while [base] is still the same host; a host switch invalidates it.
     * Called on sheet open, so reopening the sheet on the same host preserves the proof.
     */
    fun forHost(snapshot: Snapshot, base: String): Snapshot {
        val host = hostOf(base)
        return if (snapshot.host == host) snapshot else Snapshot(host)
    }

    /** A new refresh starts with no refusal: only the probes of this refresh may set one. */
    fun invalidate(base: String): Snapshot = Snapshot(hostOf(base))

    /**
     * Fold one completed probe pass into a fresh snapshot for [host]. Only a saved profile
     * whose probe was a 401/403 becomes refused; a timeout or a 404 is not a key refusal.
     * [probes] lets a saved profile whose local label differs from the host's name match by
     * address rather than by name.
     */
    fun fromProbes(
        host: String,
        local: List<Profiles.Profile>,
        probed: Map<String, ProfilesAsk.Probed>,
        origin: Origin,
        probes: List<ProfilesAsk.Probe> = emptyList(),
    ): Snapshot {
        val entries = linkedMapOf<String, Entry>()
        for (p in local) {
            val outcome = outcomeFor(p, probed, probes) ?: continue
            if (outcome.reachable || !outcome.keyRefused) continue
            entries[key(p.url)] = Entry(
                name = p.name,
                url = HostProfiles.address(p.url),
                keyEnc = p.keyEnc,
                status = outcome.status,
                reason = outcome.reason,
                origin = origin,
            )
        }
        return Snapshot(host, entries)
    }

    /** Update just one row after a targeted re-probe (a new key, or "try again"). */
    fun withProbe(
        snapshot: Snapshot,
        host: String,
        profile: Profiles.Profile,
        outcome: ProfilesAsk.Probed,
        origin: Origin,
    ): Snapshot {
        val base = forHost(snapshot, host)
        val entries = base.entries.toMutableMap()
        val k = key(profile.url)
        if (!outcome.reachable && outcome.keyRefused) {
            entries[k] = Entry(
                name = profile.name,
                url = HostProfiles.address(profile.url),
                keyEnc = profile.keyEnc,
                status = outcome.status,
                reason = outcome.reason,
                origin = origin,
            )
        } else {
            entries.remove(k)
        }
        return base.copy(entries = entries)
    }

    /** Forget one row's refusal (e.g. its key was just replaced). */
    fun without(snapshot: Snapshot, profile: Profiles.Profile): Snapshot =
        snapshot.copy(entries = snapshot.entries - key(profile.url))

    private fun outcomeFor(
        p: Profiles.Profile,
        probed: Map<String, ProfilesAsk.Probed>,
        probes: List<ProfilesAsk.Probe>,
    ): ProfilesAsk.Probed? {
        probed[p.name]?.let { return it }
        probed.entries.firstOrNull { it.key.equals(p.name, ignoreCase = true) }?.let { return it.value }
        val addr = HostProfiles.address(p.url).lowercase()
        val probe = probes.firstOrNull { HostProfiles.address(it.url).lowercase() == addr }
            ?: return null
        return probed[probe.name]
            ?: probed.entries.firstOrNull { it.key.equals(probe.name, ignoreCase = true) }?.value
    }
}
