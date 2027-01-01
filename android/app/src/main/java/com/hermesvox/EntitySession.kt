package com.hermesvox

import com.hermesvox.core.HermesSession
import com.hermesvox.core.MtlsConfig

/**
 * M6 (0.9.1 review): ONE way to build the session for the connected profile, so every
 * caller talks to the entity as the same declared identity.
 *
 * `connectFromPrefs` set the provider and the scope (`X-Hermes-Session-Key`) after
 * construction; the VOX.md first-call ask and the Settings resync built a bare
 * `HermesSession(url, key, model)` instead. That ask then ran unscoped on the gateway's
 * default provider, so for two profiles that share one URL and differ only by scope, the
 * document stored under profile B was authored outside B's scope.
 *
 * Pure (prefs are read through [pref]), so the rule is pinned off-device.
 */
object EntitySession {

    /** The prefs keys a session is declared from (besides the URL and the key). */
    const val PREF_MODEL = "model"
    const val PREF_PROVIDER = "provider"
    const val DEFAULT_MODEL = "hermes-agent"

    /** The model route the prefs name ([DEFAULT_MODEL] when blank). */
    fun model(pref: (String) -> String): String = pref(PREF_MODEL).ifBlank { DEFAULT_MODEL }

    /** The declared scope the prefs name, normalised ("" = undeclared). */
    fun scope(pref: (String) -> String): String = SessionScope.normalize(pref(SessionScope.PREF))

    /**
     * A session from explicit values — a snapshot taken while the profile was known to be
     * the active one. Use this off the UI thread: a lazy `pref` read after a switch would
     * declare the NEW profile's scope on the OLD profile's ask.
     *
     * [profileId] and [generation] pin the connection/TLS ownership of the session: its
     * requests select certificates only for that profile and are fenced if a profile switch
     * bumps the generation before they open their connection.
     */
    fun of(
        url: String,
        key: String,
        model: String,
        provider: String,
        scope: String,
        profileId: String,
        generation: Long,
    ): HermesSession =
        HermesSession(
            url, key, model.ifBlank { DEFAULT_MODEL },
            profileId, generation,
        ).apply {
            setProvider(provider)
            setSessionKey(SessionScope.normalize(scope))
        }

    /**
     * A session for [url] + [key] carrying the prefs' model, provider override and scope.
     * [model] overrides the prefs' model when the caller already resolved it. The connection
     * generation and active profile id are captured here, while the session is built, not
     * re-read at each request's open time. Generation is read first so a switch between the
     * reads is caught as stale instead of pairing the old id with the new generation.
     */
    fun build(
        url: String,
        key: String,
        pref: (String) -> String,
        model: String = model(pref),
        generation: Long = MtlsConfig.generation(),
        profileId: String = Profiles.activeId(pref),
    ): HermesSession =
        of(url, key, model, pref(PREF_PROVIDER), pref(SessionScope.PREF), profileId, generation)
}
