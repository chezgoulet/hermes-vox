package com.hermesvox

import android.content.Context
import android.content.SharedPreferences

/**
 * AlphaGate — #402/D29: the single gate for everything unfinished.
 *
 * One master switch, [KEY_MASTER], **off by default**, immediately above the alpha block at the
 * end of Settings. Behind it is the one feature set marked alpha ([FeatureSet]): **Presence**.
 * Continuous listening and turn-taking are part of Presence — they keep their own settings
 * entries in Hearing, but they have no alpha toggles of their own. A set runs only when the
 * master is on AND the set is selected ([allows]); with the master off every alpha surface is
 * dimmed and unreachable, and nothing alpha runs — the runtime readers ([PresenceGate.enabled],
 * the call's capture setup) ask this object, not the feature's own preference alone.
 *
 * A set's own preferences keep their meaning *inside* the gate: Presence's switch and the
 * continuous-listening and turn-taking settings (their switches and rates) apply only once
 * Presence is allowed. The one dependency the old panel had — continuous listening requires
 * Presence — is structural now: there is no separate continuous-listening selection to refuse.
 *
 * Upgrades keep what was running ([migrate]): an install that already had Presence running (the
 * layer chosen and its model downloaded) keeps it, with the master on and Presence selected. A
 * fresh install gets the master off and nothing selected.
 *
 * Pure JVM except the thin `SharedPreferences` adapters.
 */
object AlphaGate {

    const val KEY_MASTER = "alpha_features"
    const val DEFAULT_MASTER = false

    /**
     * The sets marked alpha, in the order the panel lists them — Presence only (D29, and the
     * owner's 2026-12-25 simplification). A new alpha feature joins here and inherits the gate.
     * A set is off until selected.
     */
    enum class FeatureSet(val key: String, val label: String, val blurb: String) {
        PRESENCE(
            "alpha_set_presence", "Presence",
            "The being on the phone: it speaks its own short lines while your agent works, in " +
                "your agent's voice. It may look at what the phone is doing; it does not act on " +
                "the phone. Continuous listening and turn-taking are its settings in Hearing; " +
                "continuous listening costs about 300 MB more memory during a call. Needs its " +
                "on-device model (about 2.6 GB) and a phone with 8 GB of memory. While a call is live it holds about 3 GB of memory. Unfinished, and honest about it.",
        ),
    }

    /** What the gate reads, narrow enough for an in-memory fake. */
    fun interface Reader {
        fun getBoolean(key: String, default: Boolean): Boolean
    }

    fun reader(prefs: SharedPreferences): Reader = Reader { k, d -> prefs.getBoolean(k, d) }

    fun masterOn(r: Reader): Boolean = r.getBoolean(KEY_MASTER, DEFAULT_MASTER)

    /** The same question asked of prefs directly, for callers that hold them and not a Reader. */
    fun masterOn(prefs: SharedPreferences): Boolean = masterOn(reader(prefs))

    fun selected(r: Reader, set: FeatureSet): Boolean = r.getBoolean(set.key, false)

    /**
     * The one question every alpha surface asks: may [set] run (and be reached) right now?
     * The set's selection is not enough without the master; the master alone is not enough
     * without the selection.
     */
    fun allows(r: Reader, set: FeatureSet): Boolean = masterOn(r) && selected(r, set)

    fun allows(prefs: SharedPreferences, set: FeatureSet): Boolean = allows(reader(prefs), set)

    fun allows(context: Context, set: FeatureSet): Boolean =
        allows(context.getSharedPreferences("hv", Context.MODE_PRIVATE), set)

    /** How many sets are selected — the summary line under the master switch. */
    fun selectedCount(r: Reader): Int = FeatureSet.entries.count { selected(r, it) }

    /** The migration's write surface. */
    interface Store : Reader {
        fun contains(key: String): Boolean
        fun getString(key: String): String?
        fun putBoolean(key: String, value: Boolean)
    }

    private class PrefsStore(private val prefs: SharedPreferences) : Store {
        override fun getBoolean(key: String, default: Boolean) = prefs.getBoolean(key, default)
        override fun contains(key: String) = prefs.contains(key)
        override fun getString(key: String): String? = prefs.getString(key, null)
        override fun putBoolean(key: String, value: Boolean) {
            prefs.edit().putBoolean(key, value).apply()
        }
    }

    /**
     * One-shot, idempotent: once [KEY_MASTER] exists, nothing is touched again. Must run BEFORE
     * [PresenceGate.migrate], because "the Presence key already exists" is how an upgrade is told
     * from a fresh install (that migration writes the key on every first start).
     *
     * [presenceModelInstalled] is whether Presence could actually have been running: a layer that
     * was chosen but had no model was not running, so it is not carried into Alpha.
     *
     * Continuous capture and turn-taking settings keep their stored preferences (the continuous
     * switch, the acknowledgement rate) but have no alpha selection of their own; they sit inside
     * Presence, so a continuous or turn-taking selection without Presence running is not promoted.
     */
    fun migrate(s: Store, presenceModelInstalled: Boolean) {
        if (s.contains(KEY_MASTER)) return
        val presenceWasOn = when {
            s.contains(PresenceGate.KEY_PRESENCE_ENABLED) ->
                s.getBoolean(PresenceGate.KEY_PRESENCE_ENABLED, PresenceGate.DEFAULT_ENABLED)
            s.contains(PresenceGate.LEGACY_KEY_VOICE_MODE) ->
                s.getString(PresenceGate.LEGACY_KEY_VOICE_MODE)?.trim()?.lowercase() == PresenceGate.LEGACY_ENHANCED
            else -> false   // a fresh install: nothing was running
        } && presenceModelInstalled
        if (presenceWasOn) s.putBoolean(FeatureSet.PRESENCE.key, true)
        s.putBoolean(KEY_MASTER, presenceWasOn)
    }

    fun migrate(prefs: SharedPreferences, presenceModelInstalled: Boolean) =
        migrate(PrefsStore(prefs), presenceModelInstalled)
}
