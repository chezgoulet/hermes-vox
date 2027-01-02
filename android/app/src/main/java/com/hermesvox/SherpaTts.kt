package com.hermesvox

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.k2fsa.sherpa.onnx.GeneratedAudio
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import java.io.File
import kotlin.concurrent.thread

/**
 * The on-device voices SherpaTts can run. All playback, streaming, fencing and speech-cursor
 * machinery is shared; a voice only decides how the engine is configured and how one phrase is
 * synthesized.
 *
 * Supertonic 3 is the default on-device voice (ten built-in voices, 44.1 kHz, experimental).
 * Piper voices are selectable alongside it and are the fallback when Supertonic is not installed.
 * sherpa-onnx 2.0.4 dropped espeak-ng, so Piper runs through its VITS path with espeak-ng
 * phonemes supplied by [PiperPhonemizer] (the side-by-side GPL-3.0 runtime).
 */
enum class SherpaVoice(
    val modelId: String,
    val displayName: String,
    val espeakVoice: String,
    /** C5: the language capability this voice declares (docs/LOCALISATION.md). */
    val languages: Set<String>,
) {
    PIPER("piper-lessac", "Piper", "en-us", setOf("en")),
    // The fr-FR voices (#477). Same VITS runtime as PIPER — only the downloaded model
    // differs — so they share one synthesis path and one set of speaker rules
    // ([VoiceSpeakers]); UPMC is the one with two built-in speakers.
    PIPER_SIWIS("piper-siwis", "Piper · fr-FR (Siwis)", "fr", setOf("fr")),
    PIPER_TOM("piper-tom", "Piper · fr-FR (Tom)", "fr", setOf("fr")),
    PIPER_UPMC("piper-upmc", "Piper · fr-FR (UPMC)", "fr", setOf("fr")),
    // Supertonic 3 supports 31 languages including the 0.11 supported set.
    SUPERTONIC("supertonic", "Supertonic", "en-us", setOf("en", "fr", "es")),
    ;

    val isSupertonic: Boolean get() = this == SUPERTONIC

    companion object {
        /** The engine behind a catalogue model id. */
        fun fromModelId(modelId: String): SherpaVoice? =
            entries.firstOrNull { it.modelId == modelId.trim().lowercase() }

        /** The engine behind a `tts` pref token. "piper" is the en-US LibriTTS-R voice
         *  (the historical token); "piper-lessac" is its model id, accepted so a stored
         *  model id and a stored token cannot disagree. Unknown tokens resolve to null —
         *  the caller decides what an unknown voice means, this never guesses. */
        fun fromEngineToken(token: String): SherpaVoice? {
            val t = token.trim().lowercase()
            if (t == "piper") return PIPER
            return fromModelId(t)
        }
    }
}

/**
 * SherpaTts — a REAL warm on-device voice: a sherpa-onnx engine ([SherpaVoice]) synthesizes the
 * reply into float PCM, streamed to an AudioTrack. Loads the model the app downloaded into
 * filesDir/models/<modelId>/. If the model is missing or the engine fails to load, it reports
 * isWarm=false and the pipeline uses system TTS (a seamless fallback — never a broken turn).
 * Fully offline, no cloud.
 */
class SherpaTts(private val context: Context, private val voice: SherpaVoice = SherpaVoice.SUPERTONIC) : VoxTts {
    companion object {
        /** Playback RMS that drives the presence motion to full amplitude (previewB). */
        const val RMS_FULL = 0.22f
        /** The pre-#59 shared speaker key. Selection is now per engine — see
         *  [VoiceSpeakers] (this is only the Supertonic migration source). */
        const val KEY_SPEAKER = VoiceSpeakers.LEGACY_KEY
    }
    private var tts: OfflineTts? = null
    private var streamTrack: AudioTrack? = null
    val playbackSession: Int get() = streamTrack?.audioSessionId ?: 0
    private var streamWritten = 0
    private var streamSR = 0
    // 0.5.0-previewA speech-locked transcript (L2): the display needs to know what the
    // engine has actually PLAYED, not what the SSE stream delivered. Two additive reads,
    // no new thread — the head is sampled on demand by the reveal loop.
    /** Samples the playback track has actually rendered; falls back to what has been
     *  written when there is no track (not started / torn down). Never throws. */
    fun playedSamples(): Int = try { streamTrack?.playbackHeadPosition ?: streamWritten } catch (_: Throwable) { streamWritten }

    /**
     * True while the persistent stream track still has written audio waiting to play.
     * Used by a tool-gap Presence line: the reply may be between chunks, but the pre-tool
     * chunk must finish playing before Presence takes the floor, and it must not start a
     * one-shot track on top of active reply audio.
     */
    fun streamAudible(): Boolean = synchronized(trackLock) {
        val t = streamTrack ?: return@synchronized false
        if (!streamFence.allowed) return@synchronized false
        try {
            val head = t.playbackHeadPosition.toLong() and 0xFFFFFFFFL
            head < streamWritten.toLong() && t.playState == AudioTrack.PLAYSTATE_PLAYING
        } catch (_: Throwable) { false }
    }

    /** RMS of the ~20ms of audio the track is rendering RIGHT NOW, scaled to 0..1.
     *  0 when nothing is playing, when the head is outside the live buffer (the gap
     *  between phrases), or on any failure — silence reads as silence. Sampled on
     *  demand by the presence loop (~16Hz); no thread, no allocation per call. */
    fun speechLevel(): Float {
        val buf = liveBuf ?: return 0f
        val head = try { streamTrack?.playbackHeadPosition ?: return 0f } catch (_: Throwable) { return 0f }
        val i = head - liveBase
        if (i < 0 || i >= buf.size) return 0f
        val sr = if (streamSR > 0) streamSR else 22050
        val win = (sr / 50).coerceAtLeast(64)          // ~20ms: one syllable's envelope
        val end = minOf(buf.size, i + win)
        var acc = 0.0
        var n = 0
        var k = i
        while (k < end) { val v = buf[k].toDouble(); acc += v * v; n++; k++ }
        if (n == 0) return 0f
        val rms = Math.sqrt(acc / n).toFloat()
        // The engine emits float PCM in [-1,1]; conversational speech sits around 0.05-0.20
        // RMS, so RMS_FULL maps a normal speaking voice across the full 0..1 drive.
        return (rms / RMS_FULL).coerceIn(0f, 1f)
    }

    /** 0.9.1: raw RMS of the last [windowMs] of reply audio the track has played up to
     *  the head — the barge drain's echo reference ([EchoFloor]). Unscaled, unlike
     *  [speechLevel], and it reaches back into the previous phrase, whose tail is still
     *  in the track buffer when the next one is handed over (reading that as silence
     *  would drop the floor under a live echo). 0 when nothing is playing. */
    fun playbackRms(windowMs: Int = 64): Float {
        val t = streamTrack ?: return 0f
        val sr = streamSR
        if (sr <= 0) return 0f
        val head = try { t.playbackHeadPosition } catch (_: Throwable) { return 0f }
        return EchoFloor.windowRms(head, sr * windowMs / 1000, liveBuf, liveBase, prevBuf, prevBase)
    }

    /** The voice model's ACTUAL sample rate for the current stream (0 until the first chunk). */
    val streamSampleRate: Int get() = streamSR
    /** Per-phrase audio accounting: (text, samples) reported in the ORDER the audio is
     *  written to the track, just before its first write. VoiceController turns this into
     *  a SpeechCursor; nothing in the audio path depends on it. */
    @Volatile var onAudioSegment: ((text: String, samples: Int) -> Unit)? = null
    // 0.5.0-previewB presence motion: the REAL voice amplitude. The avatar's speaking
    // motion used to pulse on a hardcoded 0.6 — a placeholder that looked identical
    // whether the entity was mid-word or mid-pause. These two fields hold the buffer
    // currently on the track and the sample offset it starts at, so speechLevel() can
    // RMS a short window AT THE PLAYBACK HEAD: the being moves with the syllable.
    // Read-only accounting — nothing in the audio path depends on them.
    @Volatile private var liveBuf: FloatArray? = null
    @Volatile private var liveBase = 0
    // 0.9.1: the phrase before liveBuf, for playbackRms() (its tail is still buffered).
    @Volatile private var prevBuf: FloatArray? = null
    @Volatile private var prevBase = 0
    // #7: serialize stream-track writes vs teardown so release() never races a
    // WRITE_BLOCKING write (the SIGSEGV). The writer sets writing under the lock;
    // teardown never flushes/releases while writing==true.
    private val trackLock = Object()
    @Volatile private var writing = false
    // F1 pause-first silence: teardown (stop/flush/release) runs ONCE on a single
    // cleanup thread, never on the caller's thread — silence must not wait for the
    // very write it is killing. @Volatile-guarded single-flight (one at a time).
    @Volatile private var teardownActive = false
    // #D1 immediate-silence fence: a chunk may play ONLY while the stream is
    // started AND not stopped. stopStreaming() closes the fence BEFORE nulling
    // the track, so a synth worker that keeps iterating after a barge/hush/hangup
    // sees streamChunk() return false and CANNOT resurrect a playback track (the
    // null-track "first chunk" rebuild that kept the reply going up to 4s after
    // the cut). Pure + unit-tested (StreamFence) so the ordering is proven.
    private val streamFence = StreamFence()
    override val name: String get() = voice.displayName
    override val isWarm: Boolean get() = tts != null
    override val supportsStreaming: Boolean get() = isWarm
    override val profile: TtsProfile? get() = TtsProfiles.forVoice(voice)
    override val warmReason: String
        get() = if (tts != null) "" else "${voice.displayName} model not loaded"

    private val dir get() = File(context.filesDir, "models/${voice.modelId}")

    /** The caller's mood as the soul heard it (VoiceMood): steers speed and pause length on
     *  engines that expose them. WARM = the untouched delivery. Set per turn by the controller. */
    @Volatile var mood: VoiceMood = VoiceMood.WARM

    /** #202/#635: speech evidence identity, set by the controller/host before each utterance. */
    @Volatile private var utteranceId: String = "u0"
    @Volatile private var chunkSeq: Int = 0
    override val speechEngine: String get() = if (voice.isSupertonic) "supertonic" else "piper"
    override val speechVoice: String get() = voice.modelId
    override fun setUtteranceId(id: String) { utteranceId = id.trim().ifBlank { "u0" } }
    private fun speechEnv(utt: String, idx: Int, chunk: String = ""): SpeechEnv =
        SpeechEnvCollect.capture(
            context = context, profile = profile, engine = speechEngine, voice = speechVoice,
            mood = mood, appliedRate = appliedRate, utteranceId = utt, chunkIdx = idx, chunkId = chunk,
        )

    /** Diagnostic evidence must never fail or drop an already-synthesized chunk. */
    private fun speechEnvSafe(utt: String, idx: Int, chunk: String = ""): SpeechEnv =
        try { speechEnv(utt, idx, chunk) } catch (_: Throwable) {
            SpeechEnv.fallback(speechEngine, speechVoice).withIds(utt, idx, chunk)
        }

    private fun speechLevelFields(samples: FloatArray, sr: Int): String =
        try { SpeechLevel.measure(samples, sr).fields() } catch (_: Throwable) { "" }

    private fun speechLog(build: () -> String) {
        try { VoxLog.d(build()) } catch (_: Throwable) {}
    }

    /** Which of the engine's built-in voices speaks. Stored per engine and clamped to
     *  the engine's real range on every read — see [VoiceSpeakers]. */
    private val speakers by lazy { AndroidSpeakerPrefs(context.getSharedPreferences("hv", Context.MODE_PRIVATE)) }

    private fun speakerFor(eng: OfflineTts): Int =
        VoiceSpeakers.resolve(speakers, voice, eng.numSpeakers())

    /** One phrase through the engine, with the voice's own controls. */
    private fun synth(eng: OfflineTts, text: String): GeneratedAudio {
        val storedRate = storedSpeechRate(context)
        val register = currentVoiceRegister(context)
        return when {
            voice.isSupertonic -> {
                val m = mood
                val p = profile ?: TtsProfiles.SUPERTONIC
                eng.generateWithConfig(text, GenerationConfig().apply {
                    sid = speakerFor(eng)
                    // #388: one axis (user speech_rate, with the legacy register fallback
                    // only when it is absent), then mood. The register is not a second
                    // speed multiplier; #651 keeps the profile's base silenceScale with
                    // VoiceMood's relative pause change.
                    speed = SpeechRate.supertonicSpeed(storedRate, register, m, p.speechRateBase)
                    silenceScale = p.silenceScale * (m.silenceScale / VoiceMood.WARM.silenceScale)
                })
            }
            // Every Piper voice — en-US and fr-FR alike — is a VITS model driven by
            // espeak-ng phoneme codepoints; 2.0.4 has no built-in text frontend.
            else -> {
                val codepoints = PiperPhonemizer.phonemize(text, voice.espeakVoice)
                    ?: throw IllegalStateException("piper phonemizer unavailable")
                eng.generateWithConfig(text, GenerationConfig().apply {
                    phonemeCodepoints = codepoints
                    sid = speakerFor(eng)
                    // #388: Piper composes the same one axis, with no mood or pitch term.
                    // There is no Piper TtsProfile yet, so piperSpeed uses its default base 1.0.
                    speed = SpeechRate.piperSpeed(storedRate, register)
                })
            }
        }
    }

    /** `tts_voice_usage` kill-switch (default false): route the playback AudioTracks
     *  through USAGE_VOICE_COMMUNICATION so the VOICE_COMMUNICATION capture's platform
     *  AEC has a proper echo reference for barge-in. false = the old USAGE_MEDIA
     *  attributes. This is a per-track USAGE attribute, NOT the MODE_IN_COMMUNICATION
     *  global toggle that the handoff lesson warned broke playback.
     *  Default OFF — field A/B 2026-09-06: OFF = loud volume AND working barge (single
     *  capture + double gate); ON = incall-quiet on Pixel. The toggle stays for leaky
     *  devices. */
    private fun voiceUsage(): Boolean =
        context.getSharedPreferences("hv", android.content.Context.MODE_PRIVATE).getBoolean("tts_voice_usage", false)

    private fun speechAttributes(): AudioAttributes = AudioAttributes.Builder()
        .setUsage(if (voiceUsage()) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    /** #202: the rate synth() applies to this engine, using the same policy as synthesis. */
    override val appliedRate: Float
        get() {
            val storedRate = storedSpeechRate(context)
            val register = currentVoiceRegister(context)
            return if (voice.isSupertonic) {
                val p = profile ?: TtsProfiles.SUPERTONIC
                SpeechRate.supertonicSpeed(storedRate, register, mood, p.speechRateBase)
            } else SpeechRate.piperSpeed(storedRate, register)
        }
    /** The TTS thread count (VoxThreads): the Settings override, else a modest 2.
     *  This shortens the synthesis gap between streamed sentences. Baked in at
     *  construction; applies on reload. */
    private val ttsThreads: Int = VoxThreads.tts(
        Runtime.getRuntime().availableProcessors(),
        context.getSharedPreferences("hv", Context.MODE_PRIVATE).getInt(VoxThreads.PREF, VoxThreads.AUTO),
    )

    override fun init(onReady: (Boolean) -> Unit) {
        if (voice == SherpaVoice.SUPERTONIC) { initSupertonic(onReady); return }
        thread {
            try {
                val model = File(dir, "model.onnx")
                val tokens = File(dir, "tokens.txt")
                val dataDir = File(dir, "espeak-ng-data")
                if (!model.exists() || !tokens.exists() || !dataDir.isDirectory) {
                    onReady(false); return@thread
                }
                // The model archive ships espeak-ng-data; initialise the side-by-side
                // GPL phonemizer before the VITS engine warms up.
                if (!PiperPhonemizer.init(dataDir.absolutePath)) {
                    VoxLog.e("SherpaTts init failed: piper phonemizer unavailable")
                    onReady(false); return@thread
                }
                val vits = OfflineTtsVitsModelConfig().apply {
                    this.model = model.absolutePath
                    this.tokens = tokens.absolutePath
                    // dataDir is ignored by sherpa-onnx >= 2.0; phonemes arrive through
                    // GenerationConfig.phonemeCodepoints.
                    this.noiseScale = 0.667f
                    this.noiseScaleW = 0.8f
                    this.lengthScale = 1.0f
                }
                val modelCfg = OfflineTtsModelConfig(vits = vits, numThreads = ttsThreads, provider = "cpu")
                val cfg = OfflineTtsConfig(modelCfg, "", "", 256, 1.0f)
                // IMPORTANT: sherpa requires assetManager=null when loading from
                // an absolute filesystem path (filesDir) — else it tries to read
                // the file as an asset and aborts (issue #2562).
                val eng = OfflineTts(null, cfg)
                val warmMs = warm(eng)
                tts = eng
                VoiceSpeakers.noteCount(speakers, voice, eng.numSpeakers())
                VoxLog.d("SherpaTts loaded: ${voice.modelId} speakers=${eng.numSpeakers()} threads=$ttsThreads cores=${Runtime.getRuntime().availableProcessors()} warmMs=$warmMs")
                onReady(true)
            } catch (e: Throwable) {
                VoxLog.e("SherpaTts init failed: ${e.message}")
                onReady(false)
            }
        }
    }

    /** READY MEANS WARM: one throwaway synthesis before the engine reports ready, so the first
     *  reply is not the cold ONNX pass. Nothing is played. Returns the warm-up time (ms). */
    private fun warm(eng: OfflineTts): Long {
        val t0 = System.currentTimeMillis()
        try { synth(eng, "Okay.") } catch (_: Throwable) {}
        return System.currentTimeMillis() - t0
    }

    private fun initSupertonic(onReady: (Boolean) -> Unit) {
        thread {
            try {
                fun f(name: String) = File(dir, name)
                val files = listOf("duration_predictor.int8.onnx", "text_encoder.int8.onnx", "vector_estimator.int8.onnx",
                    "vocoder.int8.onnx", "tts.json", "unicode_indexer.bin", "voice.bin")
                if (files.any { !f(it).exists() }) { onReady(false); return@thread }
                val st = OfflineTtsSupertonicModelConfig().apply {
                    durationPredictor = f("duration_predictor.int8.onnx").absolutePath
                    textEncoder = f("text_encoder.int8.onnx").absolutePath
                    vectorEstimator = f("vector_estimator.int8.onnx").absolutePath
                    vocoder = f("vocoder.int8.onnx").absolutePath
                    ttsJson = f("tts.json").absolutePath
                    unicodeIndexer = f("unicode_indexer.bin").absolutePath
                    voiceStyle = f("voice.bin").absolutePath
                }
                val modelCfg = OfflineTtsModelConfig(supertonic = st, numThreads = ttsThreads, provider = "cpu")
                val eng = OfflineTts(null, OfflineTtsConfig(modelCfg, "", "", 256, 1.0f))   // assetManager=null: absolute path (#2562)
                val warmMs = warm(eng)
                tts = eng
                VoiceSpeakers.noteCount(speakers, voice, eng.numSpeakers())
                VoxLog.d("SherpaTts loaded: supertonic speakers=${eng.numSpeakers()} threads=$ttsThreads warmMs=$warmMs")
                onReady(true)
            } catch (e: Throwable) {
                VoxLog.e("SherpaTts(supertonic) init failed: ${e.message}")
                onReady(false)
            }
        }
    }

    override fun speak(text: String, onDone: () -> Unit) = speakReporting(text) { onDone() }

    override fun speakReporting(text: String, onDone: (TtsOutcome) -> Unit) =
        speakReporting(text, {}, onDone)

    override fun speakReporting(text: String, onStart: () -> Unit, onDone: (TtsOutcome) -> Unit) {
        val t = tts ?: return onDone(TtsOutcome(TtsEnd.FAILED, "model not loaded"))
        thread {
            // 0.4.0.4: capture the cancel token BEFORE synthesis. generate() takes over
            // a second for a full reply (field log: 1.4s for 199 chars), and play() has
            // to OPEN the fence to write — so a stop that lands inside that window would
            // be undone by this very call. A changed token drops the utterance unplayed.
            val token = streamFence.stopEpoch
            try {
                val audio = synth(t, text)
                val samples = audio.samples ?: return@thread onDone(TtsOutcome(TtsEnd.FAILED, "no audio"))
                val sr = audio.sampleRate
                // #651: one-shot play uses the same lead/tail seam trim as streamed chunks
                // (no inter-chunk gap: it is one utterance).
                val prepared = AudioSeam.prepare(samples, sr, profile)
                if (audioIsSilent(prepared)) {
                    // A reply reached the engine and it produced nothing audible. That is a
                    // failure the lifecycle must see, not a "spoken" outcome.
                    VoxLog.w("event=tts-fail engine=${voice.modelId} reason=silent samples=${prepared.size}")
                    return@thread onDone(TtsOutcome(TtsEnd.FAILED, "silent audio"))
                }
                VoxLog.d("${voice.modelId} generated ${prepared.size} samples @ ${sr}Hz (text ${text.length} chars)")
                val utt = utteranceId
                speechLog {
                    "event=tts-speak engine=${voice.modelId} reason=one-shot chars=${text.length}" +
                        speechEnvSafe(utt, 1, "$utt-c1").fields() + " " +
                        speechLevelFields(prepared, sr)
                }
                val played = play(prepared, sr, token, text, onStart)
                // #373: a fence bump during play means the utterance was cut (barge, hush,
                // hang-up, or a newer utterance) — not that the engine failed.
                // #549: a play that never wrote a sample is a failure of the output path, not
                // a success. It carries its own code so the host can tell it from engine death.
                onDone(
                    when {
                        streamFence.stopEpoch != token -> TtsOutcome(TtsEnd.INTERRUPTED, "stopped")
                        !played -> TtsOutcome(TtsEnd.FAILED, "track-unavailable")
                        else -> TtsOutcome(TtsEnd.SPOKEN)
                    }
                )
            } catch (e: Throwable) {
                VoxLog.e("${voice.modelId} speak: ${e.message}")
                onDone(TtsOutcome(TtsEnd.FAILED, e.message ?: e::class.java.simpleName))
            }
        }
    }

    /** One-shot utterance playback (speak / speakBlocking), 0.4.0.4 fence-aware.
     *
     *  It used to build a BARE, private AudioTrack: not the stream track, not under
     *  trackLock, not behind the fence — so stop()/hush/call-end could not touch it
     *  (they fence + tear down the STREAM track only), and one WRITE_BLOCKING call
     *  wrote the entire reply. Field log: a whole 199-char reply kept speaking for
     *  11s through two hushes, a call-end and the destroyed foreground service.
     *
     *  It now runs the SAME discipline as streamChunk(): the track is installed as
     *  the current stream track under trackLock, the fence is opened for this
     *  utterance, the write is sliced into ~2s sub-writes with a fence check before
     *  each one (F2 — a stop lands within one slice, not one whole reply), and the
     *  tail drains through finishStreaming() so nothing is truncated. stopStreaming()
     *  therefore pauses it on the caller's thread in ms (pause-first, F1) and hands
     *  stop/flush/release to the single teardown thread (#7) — the same msSinceBarge
     *  budget the streaming path already meets.
     *
     *  [cancelToken] is StreamFence.stopEpoch captured before synthesis; -1 skips the
     *  check (no caller does today). [text] is the utterance being played, reported to
     *  onAudioSegment so the speech-locked transcript can pace one-shot replies with the
     *  SAME cursor as streamed ones (a single segment — no special case). */
    private fun play(samples: FloatArray, sr: Int, cancelToken: Long = -1L, text: String = "",
                     onStart: (() -> Unit)? = null): Boolean {
        var at = 0
        try {
            val t: AudioTrack
            synchronized(trackLock) {
                // A stop landed while we were synthesizing -> this utterance is dead.
                // Nothing is built and the fence is NOT re-opened.
                if (cancelToken >= 0L && streamFence.stopEpoch != cancelToken) {
                    VoxLog.d("event=tts-speak-drop reason=stopped-during-synth samples=${samples.size}")
                    return false
                }
                // #549: no track means nothing could be played. Say so and answer honestly —
                // returning normally here made "did not speak" indistinguishable from "spoke".
                val built = buildStreamTrack(sr) ?: run {
                    VoxLog.w("event=tts-fail reason=track-unavailable sr=$sr chunk=${samples.size}")
                    return false
                }
                streamFence.start()          // open the fence for THIS utterance
                streamTrack = built          // stop()/hush/call-end can now reach it
                streamWritten = 0
                streamSR = sr
                prevBuf = null
                liveBuf = samples; liveBase = 0   // previewB: RMS source for this utterance
                writing = true               // the async teardown waits for this to clear (#7)
                t = built
            }
            // L2: one segment for the whole utterance, registered before the first write
            // (the head starts advancing during it, so the cursor must already know it).
            try { onAudioSegment?.invoke(text, samples.size) } catch (_: Throwable) {}
            try {
                val twoSec = sr * 2                    // ~2s per sub-write, as streamChunk
                var started = false
                while (at < samples.size) {
                    if (!streamFence.allowed) {        // stop between sub-writes -> exit fast
                        VoxLog.d("event=tts-speak-cut at=$at of=${samples.size}")
                        return false
                    }
                    val n = minOf(twoSec, samples.size - at)
                    // D30: the first write is the first audible sample — the start witness.
                    if (!started) { started = true; try { onStart?.invoke() } catch (_: Throwable) {} }
                    t.write(samples, at, n, AudioTrack.WRITE_BLOCKING)
                    at += n
                    synchronized(trackLock) { streamWritten = at }
                }
            } finally { synchronized(trackLock) { writing = false; trackLock.notifyAll() } }
            // WAIT for the full audio to PLAY (stopping at the last write silences the
            // tail of every reply — the mid-synthesis truncation), then release. The
            // wait is the fence-aware one: a stop skips it and the track is already gone.
            finishStreaming()
            VoxLog.d("${voice.modelId} played $at samples")
            return true
        } catch (e: Throwable) {
            VoxLog.e("${voice.modelId} play: ${e.message}")
            return false
        }
    }

    /** Blocking synth + play on the calling thread (used by the streaming worker,
     *  which plays reply chunks sequentially so audio tracks the incoming text). */
    override fun speakBlocking(text: String): Boolean {
        val t = tts ?: return false
        val token = streamFence.stopEpoch   // 0.4.0.4: cancel a stop that lands mid-synth
        return try {
            val audio = synth(t, text)
            val rawSamples = audio.samples ?: return false
            val sr = audio.sampleRate
            val samples = AudioSeam.prepare(rawSamples, sr, profile)
            if (audioIsSilent(samples)) {
                VoxLog.w("event=tts-fail engine=${voice.modelId} reason=silent-blocking samples=${samples.size}")
                return false
            }
            VoxLog.d("${voice.modelId} gen ${samples.size} samples @${sr}Hz (${text.length} ch)")
            play(samples, sr, token, text)
        } catch (e: Throwable) { VoxLog.e("${voice.modelId} speakBlocking: ${e.message}"); false }
    }

    /** #25: arm reply-streaming TTS. The persistent playback track is built LAZILY on
     *  the first synthesized chunk at the voice model's ACTUAL sample rate — a hardcoded
     *  rate (22050Hz) played a different-rate voice pitch- and speed-shifted, silently.
     *  Do NOT build the track here; the real rate is only known once a chunk is generated. */
    fun startStreaming() {
        try {
            synchronized(trackLock) {
                streamFence.start()   // #D1: open the fence — chunks may play again
                streamTrack = null
                streamWritten = 0
                streamSR = 0
                chunkSeq = 0
                liveBuf = null; prevBuf = null   // a new track counts from 0: old offsets are lies
            }
        } catch (e: Throwable) { VoxLog.e("startStreaming: ${e.message}") }
    }

    /** Build + play a single persistent AudioTrack at the given rate (the actual one).
     *
     *  The capacity comes from the compiled [TtsProfile.audioTrackSeconds] (#651): Supertonic
     *  uses 17.0 s, sized from the worst-case measured/declared audio across Delivery × mood ×
     *  speech_rate with 1.5× headroom; Piper stays on the legacy 4 s until its own profile
     *  lands. [streamChunk] writes each chunk BLOCKING into this track, so the buffer must
     *  exceed the longest single write or it blocks the worker until playback drains — that is
     *  the inference of silence at every chunk boundary. Keep the profile max chunk and the
     *  track capacity together; [TtsProfileTest] pins the arithmetic. */
    private fun buildStreamTrack(sr: Int): AudioTrack? {
        return try {
            val minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
            val trackSecs = profile?.audioTrackSeconds?.takeIf { it > 0f } ?: STREAM_BUFFER_SECS.toFloat()
            val bufBytes = maxOf(minBuf, (sr * trackSecs).toInt() * 4)   // profile-sized PCM float buffer
            val t = AudioTrack.Builder()
                .setAudioAttributes(speechAttributes())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(sr).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(bufBytes).setTransferMode(AudioTrack.MODE_STREAM).build()
            // #538 (field log 2026-11-10): a streaming track waits for its start threshold —
            // by default the WHOLE buffer — before it renders a sample. With 4 s of capacity a
            // short reply never got there and sat silent until the 120 s drain ceiling. Start
            // after a quarter-second, as the 0.25 s track did. API 31+; older APIs rely on the
            // forced play-out in finishStreaming (StreamDrain).
            val startFrames = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                val capacity = try { t.bufferCapacityInFrames } catch (_: Throwable) { bufBytes / 4 }
                try { t.setStartThresholdInFrames(StreamDrain.startThresholdFrames(sr, minBuf / 4, capacity)) }
                catch (e: Throwable) { VoxLog.w("event=tts-track start-threshold-failed err=${e.message?.take(80)}"); -1 }
            } else -1
            VoxLog.d("event=tts-track sr=$sr capacityMs=${StreamDrain.audioMs((bufBytes / 4).toLong(), sr)} " +
                "startFrames=${if (startFrames >= 0) startFrames.toString() else "default"}")
            t.play()
            t
        } catch (e: Throwable) { VoxLog.e("buildStreamTrack: ${e.message}"); null }
    }

    /** Synthesize a chunk + append it to the persistent track (built at the first chunk's
     *  actual rate). Writing each chunk into ONE track keeps the speech continuous. Each
     *  chunk is sliced into ~2s sub-writes with a fence check before every slice, so a
     *  stop that lands mid-chunk exits between sub-writes instead of draining the whole
     *  sentence's WRITE_BLOCKING write (F2: bounds the drain-wait to ~2s). */
    internal fun streamChunk(text: String): ChunkResult {
        // #D1: fence closed -> no synth, no rebuild. #538: a fence that was never opened is a
        // fresh engine (installed after the stream began), not a stop — the caller adopts it.
        if (!streamFence.allowed) return if (streamFence.opened) ChunkResult.CUT else ChunkResult.NOT_OPEN
        // #240: the chunk's token. A stop that lands while it synthesizes kills it for good,
        // even if the next turn re-opens the fence before the synthesis returns.
        val epoch = streamFence.stopEpoch
        val eng = tts ?: return ChunkResult.NO_ENGINE
        return try {
            val audio = synth(eng, text)
            val rawSamples = audio.samples ?: return ChunkResult.SILENT
            if (audioIsSilent(rawSamples)) {
                VoxLog.w("event=tts-fail engine=${voice.modelId} reason=silent-stream samples=${rawSamples.size}")
                return ChunkResult.SILENT
            }
            val sr = audio.sampleRate   // #25: the ACTUAL model rate, not a hardcoded one
            // #651 boundary sound: trim lead/tail silence to the profile's short margins and
            // prepend the seam gap on every chunk after the first. The gap is part of the
            // following chunk's sample count, matching onAudioSegment/speech-cursor accounting.
            val prof = profile
            val hadAudio = synchronized(trackLock) { streamWritten > 0 }
            val gapMs = if (prof != null && hadAudio) prof.seamGapMs else 0
            val samples = AudioSeam.prepare(rawSamples, sr, prof, gapMs)
            if (audioIsSilent(samples)) {
                VoxLog.w("event=tts-fail engine=${voice.modelId} reason=silent-stream samples=${samples.size}")
                return ChunkResult.SILENT
            }
            val t: AudioTrack
            synchronized(trackLock) {
                // #D1: re-check under the lock — a stop that landed while we were
                // synthesizing closed the fence, so a null track here must NOT be
                // treated as "first chunk" (that rebuild is the resurrection bug).
                if (!streamFence.allows(epoch)) {
                    if (streamFence.allowed) VoxLog.d("event=tts-drop reason=stale-epoch chars=${text.length}")
                    return ChunkResult.CUT
                }
                if (streamTrack == null) {
                    val built = buildStreamTrack(sr)
                    streamTrack = built; streamWritten = 0
                    // #538: #549's track failure, on the streaming path — named, not engine death.
                    t = built ?: run {
                        VoxLog.w("event=tts-fail engine=${voice.modelId} reason=track-unavailable source=stream sr=$sr chunk=${samples.size}")
                        return ChunkResult.TRACK_UNAVAILABLE
                    }
                } else {
                    t = streamTrack ?: return ChunkResult.CUT
                }
                streamSR = sr
                // previewB: this chunk starts where the track has been written to so far
                // (streamWritten only advances AFTER the whole chunk lands), so the head
                // maps straight into it.
                prevBuf = liveBuf; prevBase = liveBase
                liveBuf = samples; liveBase = streamWritten
                writing = true                    // the async teardown waits for this to clear (#7)
            }
            val idx = synchronized(trackLock) { ++chunkSeq }
            val utt = utteranceId
            val env = speechEnvSafe(utt, idx, "$utt-c$idx")
            speechLog {
                "${voice.modelId} chunk ${samples.size} smp @${sr}Hz (${text.length} ch)" +
                    env.fields() + " " + speechLevelFields(samples, sr)
            }
            // #373: one line per spoken utterance naming the engine, so the next field
            // report can say WHICH engine went quiet instead of "no TTS".
            speechLog {
                "event=tts-speak engine=${voice.modelId} reason=stream chars=${text.length}" +
                    env.fields()
            }
            // L2: this phrase is next on the track — register it BEFORE the first write so
            // the reveal can interpolate through it while the head is inside it.
            try { onAudioSegment?.invoke(text, samples.size) } catch (_: Throwable) {}
            try {
                val twoSec = sr * 2                    // ~2s of audio per sub-write (44100 @22050Hz)
                var at = 0
                while (at < samples.size) {
                    if (!streamFence.allows(epoch)) return ChunkResult.CUT   // F2: stop between sub-writes exits fast
                    val n = minOf(twoSec, samples.size - at)
                    t.write(samples, at, n, AudioTrack.WRITE_BLOCKING)
                    at += n
                }
                streamWritten += samples.size
                ChunkResult.WROTE
            } finally { synchronized(trackLock) { writing = false; trackLock.notifyAll() } }
        } catch (e: Throwable) {
            VoxLog.e("streamChunk: ${e.message}")
            VoxLog.w("event=tts-fail engine=${voice.modelId} reason=stream code=${e.message ?: e::class.java.simpleName}")
            ChunkResult.ERROR
        }
    }

    /** Wait for the whole reply to play out, then release the persistent track.
     *
     *  #538: the wait is [StreamDrain]'s — bounded by the audio actually owed, and a head that
     *  never moves (a short reply below the track's start threshold) is played out with
     *  `stop()` instead of waited on for [timeoutMs]. One `event=tts-drain` line per reply. */
    fun finishStreaming(timeoutMs: Int = 120000) {
        if (!streamFence.allowed) return          // #D1: stopped — nothing left to play out or release
        val t = streamTrack ?: return
        val written = streamWritten.toLong()
        val sr = if (streamSR > 0) streamSR else try { t.sampleRate } catch (_: Throwable) { 0 }
        val start = android.os.SystemClock.uptimeMillis()
        var head = 0L
        var drain: StreamDrain? = null
        try {
            head = headOf(t)
            val d = StreamDrain(written, sr, start, head).also { drain = it }
            while (android.os.SystemClock.uptimeMillis() - start < timeoutMs) {
                head = headOf(t)
                val step = d.step(android.os.SystemClock.uptimeMillis(), head,
                    t.playState == AudioTrack.PLAYSTATE_PLAYING)
                if (step == StreamDrain.Step.DONE) break
                // Streaming stop(): "audio stops after the last buffer written has played" —
                // it forces a track still filling toward its threshold to render. Every write
                // of this reply has returned (the caller is the writer), so #7 holds.
                if (step == StreamDrain.Step.FORCE) try { t.stop() } catch (_: Throwable) {}
                Thread.sleep(8)
            }
        } catch (_: Throwable) {}
        val d = drain
        val result = d?.result?.label ?: "timeout"
        val utt = utteranceId
        val idx = synchronized(trackLock) { chunkSeq }
        val env = speechEnvSafe(utt, idx, if (idx > 0) "$utt-c$idx" else "")
        val line = "event=tts-drain result=$result forced=${d?.forced ?: false} " +
            "writtenMs=${StreamDrain.audioMs(written, sr)} headMs=${StreamDrain.audioMs(head, sr)} " +
            "waitedMs=${android.os.SystemClock.uptimeMillis() - start}" + env.fields()
        try {
            if (result == "played" || result == "not-playing") VoxLog.d(line) else VoxLog.w(line)
        } catch (_: Throwable) {}
        stopStreaming()
    }

    /** The playback head in frames, read as the unsigned 32-bit value it is. */
    private fun headOf(t: AudioTrack): Long = t.playbackHeadPosition.toLong() and 0xFFFFFFFFL

    /** Pause-first stop (0.3.32.4): cut the AUDIBLE audio immediately, then hand the
     *  teardown to a single cleanup thread. Closing the fence + pause() run on the
     *  caller's thread and return in ms — the old stop waited SYNCHRONOUSLY on main
     *  for the in-flight WRITE_BLOCKING write to drain (up to ~6s of the very audio
     *  being silenced). pause() is safe concurrent with a write (it is stop/release
     *  that must never race the writer — #7). */
    fun stopStreaming() {
        val t: AudioTrack?
        synchronized(trackLock) {
            streamFence.stop()                   // #D1: close the fence BEFORE nulling the track —
            t = streamTrack                      // no chunk may start (or rebuild) after this point
            streamTrack = null                   // fence: no new write may start
            liveBuf = null                       // previewB: silence reports level 0, not the last RMS
            prevBuf = null
            // F1: no wait for writing here — that belongs to the async teardown.
        }
        try { t?.pause() } catch (_: Throwable) {}   // the user-audible silence, NOW
        if (t != null) teardownTrackAsync(t)         // stop/flush/release off the caller's thread
    }

    /** F1: single-flight async teardown (@Volatile-guarded; a stop while one cleanup is
     *  already running is a no-op). t.stop() first — it unblocks a pending WRITE_BLOCKING
     *  write on-device — then a bounded poll for writing==false, then flush() + release().
     *  NEVER release while writing==true (#7 SIGSEGV invariant preserved exactly). */
    private fun teardownTrackAsync(t: AudioTrack) {
        synchronized(trackLock) {
            if (teardownActive) return
            teardownActive = true
        }
        thread(name = "tts-teardown") {
            try {
                try { t.stop() } catch (_: Throwable) {}   // unblocks a blocked WRITE_BLOCKING write
                var waited = 0
                while (writing && waited < 2000) {         // bounded poll for the writer to clear
                    Thread.sleep(20); waited += 20
                }
                if (writing) {
                    // Pathological backstop only: t.stop() above has already unblocked the
                    // writer, so this means a newer track is writing. Never flush/release
                    // over a live write — leak the track rather than crash (#7).
                    VoxLog.e("event=tts-teardown result=timeout writing=true ms=$waited")
                    return@thread
                }
                try { t.flush() } catch (_: Throwable) {}
                try { t.release() } catch (_: Throwable) {} // never concurrent with a WRITE -> no SIGSEGV #7
                // streamWritten reset stays after release (safe). Guard on the current track
                // so an already-started successor stream is not clobbered.
                synchronized(trackLock) { if (streamTrack == null) streamWritten = 0 }
                VoxLog.d("event=tts-teardown ms=$waited")
            } finally {
                synchronized(trackLock) { teardownActive = false }
            }
        }
    }

    override fun stop() { stopStreaming() }
    @Synchronized
    override fun shutdown() { tts = null }
}

private const val STREAM_BUFFER_SECS = 4
