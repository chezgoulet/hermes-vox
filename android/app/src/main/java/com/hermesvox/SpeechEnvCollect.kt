package com.hermesvox

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

/**
 * Android edge of [SpeechEnv]: reads the build/device header, the effective rate from the
 * settings, the current output route/volume and the Presence gate state. Nothing here is free
 * text from the user — tokens only.
 */
object SpeechEnvCollect {
    /** The version/build/device header is immutable for the process; read it once. */
    @Volatile private var cachedHeader: SpeechHeader? = null

    /** Presence model install is a file check; avoid repeating it per chunk while still
     *  noticing an install/removal made while the app stays open. */
    private const val PRESENCE_INSTALL_CACHE_MS = 30_000L
    @Volatile private var cachedPresenceInstalled: Boolean? = null
    @Volatile private var cachedPresenceInstalledAt = 0L

    fun header(context: Context): SpeechHeader {
        cachedHeader?.let { return it }
        synchronized(this) {
            cachedHeader?.let { return it }
            return buildHeader(context).also { cachedHeader = it }
        }
    }

    private fun buildHeader(context: Context): SpeechHeader {
        val pkg = try { context.packageManager.getPackageInfo(context.packageName, 0) } catch (_: Throwable) { null }
        val name = pkg?.versionName?.orEmpty().orEmpty().ifBlank { "unknown" }
        val code = try {
            if (pkg == null) Long.MIN_VALUE
            else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pkg.longVersionCode
            else @Suppress("DEPRECATION") pkg.versionCode.toLong()
        } catch (_: Throwable) { Long.MIN_VALUE }
        val build = if (code == Long.MIN_VALUE) name else "$name($code)"
        val device = PresenceDiagnostic.deviceLine(
            PresenceDiagnostic.Device(
                manufacturer = Build.MANUFACTURER.orEmpty(),
                model = Build.MODEL.orEmpty(),
                android = Build.VERSION.RELEASE.orEmpty(),
            )
        )
        return SpeechHeader(name, build, device)
    }

    private fun presenceInstalled(context: Context): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        val cached = cachedPresenceInstalled
        if (cached != null && now - cachedPresenceInstalledAt in 0 until PRESENCE_INSTALL_CACHE_MS) return cached
        val installed = ModelCatalog.isInstalled(context, "gemma-e2b")
        cachedPresenceInstalled = installed
        cachedPresenceInstalledAt = now
        return installed
    }

    fun capture(
        context: Context,
        profile: TtsProfile?,
        engine: String,
        voice: String,
        mood: VoiceMood = VoiceMood.WARM,
        speechRate: Float = currentSpeechRate(context),
        appliedRate: Float? = null,
        utteranceId: String = "",
        chunkIdx: Int = 0,
        chunkId: String = "",
    ): SpeechEnv {
        val prefs = context.getSharedPreferences("hv", Context.MODE_PRIVATE)
        val register = currentVoiceRegister(context)
        val moodApplies = engine == "supertonic" || voice.startsWith("supertonic")
        // Prefer the engine's cached applied rate so the evidence matches what synthesis used.
        val rate = appliedRate
            ?: SpeechSpeed.effectiveFor(engine, register, mood, speechRate, moodApplies)
        return SpeechEnv(
            header = header(context),
            profile = SpeechEnv.profileId(profile, voice, engine),
            engine = engine.ifBlank { "none" },
            voice = voice.ifBlank { "none" },
            effectiveRate = rate,
            route = outputRoute(context),
            volume = outputVolume(context),
            presenceGate = presenceGateState(context, prefs),
            utteranceId = utteranceId,
            chunkId = chunkId,
            chunkIdx = chunkIdx,
        )
    }

    /** The current output route as a closed token: speaker / earpiece / headset / bluetooth / other. */
    fun outputRoute(context: Context): String {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return "unknown"
        return try {
            val types = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }.toSet()
            when {
                types.any { it == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    it == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    it == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    it == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
                    it == AudioDeviceInfo.TYPE_BLE_BROADCAST } || am.isBluetoothScoOn -> "bluetooth"
                types.any { it == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    it == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    it == AudioDeviceInfo.TYPE_USB_HEADSET ||
                    it == AudioDeviceInfo.TYPE_USB_DEVICE } -> "headset"
                types.contains(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) -> "speaker"
                types.contains(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE) -> "earpiece"
                types.isNotEmpty() -> "other"
                else -> "unknown"
            }
        } catch (_: Throwable) { "unknown" }
    }

    /** Stream volume as `<index>/<max>` for the stream the playback uses. */
    fun outputVolume(context: Context): String {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return "unknown"
        return try {
            val prefs = context.getSharedPreferences("hv", Context.MODE_PRIVATE)
            val stream = if (prefs.getBoolean("tts_voice_usage", false)) AudioManager.STREAM_VOICE_CALL
            else AudioManager.STREAM_MUSIC
            val cur = am.getStreamVolume(stream)
            val max = am.getStreamMaxVolume(stream)
            if (max <= 0) "unknown" else "$cur/$max"
        } catch (_: Throwable) { "unknown" }
    }

    fun presenceGateState(context: Context, prefs: android.content.SharedPreferences): String {
        val state = PresenceGate.state(
            enabled = PresenceGate.enabled(prefs),
            installed = presenceInstalled(context),
            canStart = PresenceGate.modelCanStart,
        )
        return state.name.lowercase()
    }
}
