package com.hermesvox

/**
 * MemoryBudget — the knobs this investigation exists to measure, and the ONE place their
 * defaults are written down. Pure JVM, so the policy is testable without a device.
 *
 * **The KV cache never changes by itself.** [kvTokens] returns the shipped 8192 unless a debug
 * pref names a smaller arm of the A/B, and [shouldUnload] is false unless it is switched on. The
 * one default that is a decision rather than a measurement is the idle release: **one minute
 * after hangup** (D27). Presence costs ~2.2 GB of MemAvailable while resident on a Pixel 7
 * (docs/BASELINE.md, "Memory") and returning it costs a 5.6–7.7 s reload; a minute is long
 * enough that a redial inside it stays warm, short enough that a phone left alone gets the RAM.
 *
 * Both knobs are read at ENGINE LOAD, not per render: `maxNumTokens` IS the KV cache, so a
 * new value needs a reload to exist at all. The release policy ([release]) is read at call
 * end instead, because it decides what happens *next*.
 */
object MemoryBudget {

    /** `hv` pref holding the KV-cache size in tokens. Absent = [KV_DEFAULT]. */
    const val PREF_KV_TOKENS = "presence_kv_tokens"

    /** `hv` pref: release the Engine when the call ends / Presence is switched off. */
    const val PREF_UNLOAD = "presence_unload"

    /** `hv` pref (minutes): release the Engine this long after the call ends. 0 = never. */
    const val PREF_UNLOAD_DELAY = "presence_unload_delay_min"

    /**
     * `hv` pref: bring the engine up WITH its audio encoder. **Shipped default true, because
     * that is what the brain does today** (`GemmaExpress.initEngine` tries the audio path
     * first and falls back to text-only only if it cannot start). The soul's ears are what
     * cost the `static_audio_encoder` + `audio_adapter` models and their XNNPack weight
     * caches; off, they are never built. Measured cost is in docs/PRESENCE-COST.md.
     */
    const val PREF_HEARS = "presence_hears"

    /**
     * `hv` pref: load the presence model at launch. **Shipped default true** — the engine is
     * resident from the first resume, which is today's behaviour. False is the deferred arm:
     * nothing loads until a call starts, so the app idles at ~170 MB and the call pays the
     * load (the call path already gates on `soulReady` and offers a skip after a wait).
     */
    const val PREF_LAZY_LOAD = "presence_lazy_load"

    /**
     * `hv` pref (minutes): release the engine after this long with **no live call while the
     * app stays open**. 0 = never, and **0 is shipped**: the existing [PREF_UNLOAD_DELAY] arm
     * only arms on hangup, so an app left open on the table keeps the ~2.7 GB forever
     * (docs/PRESENCE-COST.md, "at rest"). This is the arm that closes that hole; the reload it
     * charges is the same cold load a process death pays.
     */
    const val PREF_IDLE_OPEN_MIN = "presence_idle_open_min"

    /**
     * `hv` pref: **Keep presence warm while charging** (Settings → Presence). **Off by default.**
     * On, and with the phone charging and no call live, the engine loads and stays resident —
     * no idle release fires while the charger is in. Off the charger it follows the idle rules
     * above again. The measured price: a 2,588 MB model file, ~2,646 MB PSS while loaded, and a
     * cold load of 5.6 s median (13 s on a Pixel 9 under load) that a warm call no longer pays.
     */
    const val PREF_WARM_CHARGING = "presence_warm_charging"

    /** The resident cost the setting names, rounded the way a person reads it. */
    const val WARM_COST_LABEL = "≈2.6 GB"

    /** Whether the charging-warm setting is on. Absent pref = off (shipped). */
    fun warmWhileCharging(pref: Boolean?): Boolean = pref ?: false

    /**
     * What the charging-warm rule asks of the engine right now. One function so the three
     * inputs cannot be combined differently in two places:
     *  - [ChargeWarm.OFF]  — the setting is off, Presence is not running, or the phone is not
     *    charging: the existing idle rules apply;
     *  - [ChargeWarm.HOLD] — charging with a call live: keep what is resident (no release), but
     *    the call owns loading;
     *  - [ChargeWarm.LOAD_AND_HOLD] — charging, no call: load if needed and keep it resident.
     */
    enum class ChargeWarm { OFF, HOLD, LOAD_AND_HOLD }

    fun chargeWarm(setting: Boolean, charging: Boolean, presenceActive: Boolean, callLive: Boolean): ChargeWarm = when {
        !setting || !charging || !presenceActive -> ChargeWarm.OFF
        callLive -> ChargeWarm.HOLD
        else -> ChargeWarm.LOAD_AND_HOLD
    }

    /** The row's subtitle: what it does and what it costs, in both states. */
    fun warmChargingLabel(on: Boolean, locale: String = AppLocale.FALLBACK): String =
        if (on) AppText.pick(locale,
            "On · holds $WARM_COST_LABEL of memory while charging, so a call starts warm",
            "Activé · conserve $WARM_COST_LABEL de mémoire pendant la charge, pour qu'un appel démarre à chaud",
            "Activado · conserva $WARM_COST_LABEL de memoria mientras carga, para que una llamada empiece en caliente")
        else AppText.pick(locale,
            "Off · a call loads presence when it starts (about 5–13 s); on holds $WARM_COST_LABEL while charging",
            "Désactivé · un appel charge la présence à son démarrage (environ 5–13 s) ; activé conserve $WARM_COST_LABEL pendant la charge",
            "Desactivado · una llamada carga la presencia al empezar (unos 5–13 s); activado conserva $WARM_COST_LABEL mientras carga")

    /**
     * Shipped idle-release delay: **one minute after hangup** (D27). Long enough that a redial
     * inside the window finds the engine warm — the measured reload is 5.6–7.7 s — and short
     * enough that a phone which is not being used gets ~1.75 GB back.
     */
    const val DELAY_DEFAULT = 1

    /** What the dev dialog offers, in minutes. 0 is the off switch; 2 is the arm the
     *  measurement run used — short enough to observe, long enough that a redial inside the
     *  window stays warm. */
    val DELAY_CHOICES = intArrayOf(0, 1, 2, 5, 10, 30)

    /** Past this it is not a delay, it is a typo (12 h). */
    const val MAX_DELAY_MINUTES = 720

    /** The delay a pref names, in minutes. Junk and negatives are [DELAY_DEFAULT] (the shipped
     *  minute), so a corrupt or hand-edited pref cannot remove the release or invent a schedule. */
    fun unloadDelayMinutes(pref: Int): Int =
        if (pref in 0..MAX_DELAY_MINUTES) pref else DELAY_DEFAULT

    /**
     * The "release while the app is open" delay, in minutes. **Absent, 0 and junk all mean
     * never**, which is the shipped behaviour: unlike [unloadDelayMinutes] there is no default
     * minute to fall back to, because this arm is not on until someone turns it on.
     */
    fun idleOpenMinutes(pref: Int?): Int =
        if (pref != null && pref in 1..MAX_DELAY_MINUTES) pref else 0

    /** The same value as a timer delay. 0 means "do not arm a timer". */
    fun idleOpenMs(pref: Int?): Long = idleOpenMinutes(pref) * 60_000L

    /** Whether the engine is built with its audio encoder. Absent pref = yes (shipped). */
    fun hears(pref: Boolean?): Boolean = pref ?: true

    /** Whether the engine loads at launch. Absent pref = yes (shipped). */
    fun lazyLoad(pref: Boolean?): Boolean = pref ?: false

    /** The same value as a timer delay. 0 means "do not arm a timer". */
    fun unloadDelayMs(pref: Int): Long = unloadDelayMinutes(pref) * 60_000L

    /**
     * What the call-end / presence-off hook should do, given both prefs. One function so the
     * precedence is a tested fact instead of an `if` buried in the activity: the delayed arm
     * wins over unload-on-every-hangup, because a delay exists precisely to stop charging the
     * 7.7 s reload to every redial. Both off is [Release.KEEP] — the shipped behaviour.
     */
    enum class Release { KEEP, ON_HANGUP, AFTER_DELAY }

    fun release(unloadPref: Boolean, delayPref: Int): Release = when {
        unloadDelayMinutes(delayPref) > 0 -> Release.AFTER_DELAY
        shouldUnload(unloadPref) -> Release.ON_HANGUP
        else -> Release.KEEP
    }

    /** The dev dialog's row labels live here so the label and the pref it writes cannot drift
     *  apart, and so a unit test can assert the three KV arms are actually offered. */
    fun kvLabel(tokens: Int, locale: String = AppLocale.FALLBACK): String =
        AppText.pick(locale,
            "$tokens tokens" + if (tokens == KV_DEFAULT) "  (shipped)" else "",
            "$tokens jetons" + if (tokens == KV_DEFAULT) "  (par défaut)" else "",
            "$tokens tokens" + if (tokens == KV_DEFAULT) "  (predeterminado)" else "")

    fun unloadLabel(on: Boolean, locale: String = AppLocale.FALLBACK): String = AppText.pick(locale,
        "Unload on hangup: " + if (on) "on" else "off (shipped)",
        "Décharger à la fin de l'appel : " + if (on) "activé" else "désactivé (par défaut)",
        "Descargar al colgar: " + if (on) "activado" else "desactivado (predeterminado)")

    /** The hearing arm's row label. Off is the measurement arm: the engine is built text-only. */
    fun hearsLabel(on: Boolean, locale: String = AppLocale.FALLBACK): String = AppText.pick(locale,
        "Hearing (audio encoder): " + if (on) "on (shipped)" else "off — text only",
        "Audition (encodeur audio) : " + if (on) "activée (par défaut)" else "désactivée — texte seul",
        "Audición (codificador de audio): " + if (on) "activada (predeterminado)" else "desactivada — solo texto")

    /** The deferred-load arm's row label. Off is "load at launch", the shipped behaviour. */
    fun lazyLabel(on: Boolean, locale: String = AppLocale.FALLBACK): String = AppText.pick(locale,
        "Load at launch: " + if (on) "on (shipped)" else "off — load when a call starts",
        "Charger au démarrage : " + if (on) "activé (par défaut)" else "désactivé — charger au début d'un appel",
        "Cargar al iniciar: " + if (on) "activado (predeterminado)" else "desactivado — cargar al iniciar una llamada")

    /** The release-while-open row label. 0 is "never", the shipped behaviour. */
    fun idleOpenLabel(minutes: Int, locale: String = AppLocale.FALLBACK): String {
        val m = idleOpenMinutes(minutes)
        return if (m == 0) AppText.pick(locale,
            "Release while open: never (shipped)",
            "Libérer pendant l'ouverture : jamais (par défaut)",
            "Liberar mientras está abierta: nunca (predeterminado)")
        else AppText.pick(locale,
            "Release while open: $m min with no call",
            "Libérer pendant l'ouverture : $m min sans appel",
            "Liberar mientras está abierta: $m min sin llamada")
    }

    fun delayLabel(minutes: Int, locale: String = AppLocale.FALLBACK): String {
        val m = unloadDelayMinutes(minutes)
        return when {
            m == 0 -> AppText.pick(locale, "Idle release: never", "Libération au repos : jamais", "Liberación en reposo: nunca")
            m == DELAY_DEFAULT -> AppText.pick(locale,
                "Idle release: $m min after hangup  (shipped)",
                "Libération au repos : $m min après le raccrochage  (par défaut)",
                "Liberación en reposo: $m min tras colgar  (predeterminado)")
            else -> AppText.pick(locale,
                "Idle release: $m min after hangup",
                "Libération au repos : $m min après le raccrochage",
                "Liberación en reposo: $m min tras colgar")
        }
    }

    /**
     * The shipped cache (GemmaExpress's `EngineConfig.maxNumTokens`, mirrored by
     * `SoulBudget.MAX_TOKENS`) and the two arms the A/B compares it against.
     * 8k exists for a growing VOX.md (~600 tokens) plus a rolling conversation; 2k still
     * leaves the persona, a rotation window and a 256-token reply.
     */
    val KV_CHOICES = intArrayOf(2048, 4096, 8192)

    /** Shipped today. A phone with no pref set must behave exactly as 0.9.1 does. */
    const val KV_DEFAULT = 8192

    /** The cache to build the engine with. Anything unrecognised is the shipped value — a
     *  corrupt or hand-edited pref cannot silently halve the soul's memory mid-session. */
    fun kvTokens(pref: Int): Int = if (pref in KV_CHOICES) pref else KV_DEFAULT

    /** Phase 4: unload on call end / mode leave. Off unless explicitly enabled. */
    fun shouldUnload(pref: Boolean): Boolean = pref

    /**
     * Whether a conversation using [tokenCount] of a [maxTokens] cache must rotate now.
     * Delegates to [SoulBudget] so there is one rotation rule and it always matches the
     * cache the engine was actually built with — a 2048 cache with an 8192 rotation
     * threshold would run out of room and fail the render instead of rotating.
     */
    fun mustRotate(tokenCount: Int, maxTokens: Int): Boolean =
        SoulBudget.shouldRotate(tokenCount, maxTokens)
}
