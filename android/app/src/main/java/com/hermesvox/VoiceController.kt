package com.hermesvox

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.hermesvox.core.ApprovalAnswer
import com.hermesvox.core.ApprovalArm
import com.hermesvox.core.ApprovalGate
import com.hermesvox.core.ApprovalLock
import com.hermesvox.core.ApprovalRequest
import com.hermesvox.core.ApprovalNudge
import com.hermesvox.core.ApprovalVoice
import com.hermesvox.core.Entity
import com.hermesvox.core.HermesSession
import com.hermesvox.core.JsonException
import com.hermesvox.core.ProfileReach
import com.hermesvox.core.StreamRoute
import com.hermesvox.core.TurnAbandon
import com.hermesvox.core.TurnApprovalHold
import com.hermesvox.core.TurnBudget
import com.hermesvox.core.TurnRoute
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ExecutorService

/**
 * VoiceController is the phone-side "front of house" for a warm voice turn:
 * listen (on-device STT, guarded) -> the entity via a REAL STREAMED turn
 * (HermesSession.startStream/pollStreamJSON/cancelStream — the SSE events as
 * they arrive) -> speak (a VoxTts, warm when configured+present, else system),
 * with an AudioRecord-RMS barge-in that cancels the streamed turn and re-listens.
 *
 * It drives the UI through a [Listener] so the app renders the entity's work
 * live: state changes, incremental text, tool-progress lines, final reply.
 */
class VoiceController(private val context: Context, private val session: HermesSession,
                      /** 0.8/M2.1: construct ONLY for a gateway probe (dialGateway) — no
                       *  speech pipeline is built. See the init guard. */
                      private val probeOnly: Boolean = false) {

    /** UI render callbacks — all dispatched on the main thread. */
    interface Listener {
        fun onState(state: String)      // idle | listening | thinking | speaking
        fun onDelta(text: String)       // incremental assistant text (live)
        fun onLog(line: String)         // stream-console line (events, tool progress)
        fun onReply(finalText: String)  // assembled final reply (for TTS + settle)
        fun onError(msg: String)
        /** The exact text a voice turn is about to send Hermes — "what it heard".
         *  Shown briefly so a mishearing is noticed (and barged over) before the
         *  reply lands. Display only: hosts must not persist it unless the user
         *  opted into `log_transcripts`. */
        fun onHeard(text: String) {}
        /** #281: a tool step started — the stream's `function_call` name and raw arguments. */
        fun onTool(name: String, arguments: String) {}
        /** #223: the voiced reply was cut; [heard] is what the caller actually heard ("" =
         *  nothing). Not called when the reply was never meant to be heard (speech off). */
        fun onReplyCut(heard: String) {}
        /** #281: a tool step's result arrived — the `function_call_output` text. */
        fun onToolOutput(output: String) {}
        /** #223: a line the Presence layer voiced on its own — the soul's answer, a beat,
         *  a working aside, a filler or the greeting. These never pass through [onReply]
         *  (only the mind's reply does), which is why a transcript that listened only to
         *  [onReply] was empty in Presence. [source] names the path, so a host can tell
         *  the turn's answer from an aside. Display only, like [onHeard]. */
        fun onPresenceSpoke(text: String, source: String) {}
        /** #282: the run stopped for an approval. [prompt.choices] is exactly what the
         *  gateway offered; answer with [answerApproval]. */
        fun onApproval(prompt: ApprovalPrompt) {}
        /** 0.11: the answer was refused because the phone is locked. [message] is the
         *  localised reason; the request is still pending and answerable after unlock. */
        fun onApprovalLocked(prompt: ApprovalPrompt, message: String) {}
        /** #282: the request was answered (touch/voice) or timed out. The host keeps the
         *  request visible in the transcript; [timedOut] means the automatic deny won. */
        fun onApprovalResolved(prompt: ApprovalPrompt, choice: String, timedOut: Boolean) {}
        /** #282: the run ended while the request was still up, so it can no longer be
         *  answered. Never a decision — the gateway withdrew it. */
        fun onApprovalClosed(prompt: ApprovalPrompt, reason: String) {}
        /** The silent ceiling was reached: ask the caller, on the approval card surface,
         *  whether to keep waiting or stop. Not an approval — [WaitPromptCard] carries no
         *  id and authorises nothing. */
        fun onWaitPrompt(card: WaitPromptCard) {}
        /** The wait card is gone: answered ([WaitPrompt.Outcome.KEEP]/`STOP`), its window
         *  closed (`NO_ANSWER`), the extension ended (`EXTENDED`), or the stream resumed
         *  and made it irrelevant (`DISMISSED`). */
        fun onWaitPromptResolved(card: WaitPromptCard, outcome: WaitPrompt.Outcome) {}
        /** #373: the spoken-replies leg changed. [line] is the reason to show ("" when the
         *  leg is healthy again, so the screen can put the call's own state back);
         *  [degraded] means spoken replies are OFF. Both directions arrive here — a
         *  fallback that recovers must clear the line it set. */
        fun onSpokenReplies(line: String, degraded: Boolean) {}
    }

    private var recognizer: SpeechRecognizer? = null
    /** #373: owns the voice-output engine — acquire, replace after a failure, release at
     *  hang-up. Null only for a probe-only controller (no pipeline is built). */
    @Volatile private var ttsHost: TtsEngineHost? = null
    /** The engine that would speak right now (null before the pipeline exists, after a
     *  release, or while a replacement is being installed). */
    private val tts: VoxTts? get() = ttsHost?.engine
    @Volatile private var stt: VoxStt? = null
    // Set while the `remote` backend is selected with a saved http(s) URL. When
    // RemoteStt's availability probe fails the leg is swapped for the on-device
    // chain (else platform) so the loop never transcribes against a dead leg.
    @Volatile private var remoteLeg: RemoteStt? = null
    private var vad: SileroVadGate? = null
    private var record: AudioRecord? = null
    private var ns: android.media.audiofx.NoiseSuppressor? = null
    private val exec: ExecutorService = Executors.newCachedThreadPool()
    @Volatile private var commitRequested = false
    @Volatile private var stopped = false
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var turnDone = java.util.concurrent.CountDownLatch(1)
    @Volatile private var turnGen = 0L
    /** 0.5.0.1: submit to the executor OR return false if the controller is stopping
     *  / the executor is shut down. Catches RejectedExecutionException (the race where
     *  a shutdown lands between the isShutdown() check and execute()) so a turn-start
     *  or worker hand-off racing teardown bails cleanly instead of crashing.
     *  H3 (0.5.3): the guard logic lives in the pure, unit-tested ExecGuard; this is the
     *  thin per-controller binding of `exec` + the live `stopped` flag. EVERY submit site
     *  (capture loop, partial-STT worker, streamed turn, streaming-TTS worker) routes
     *  through here — two of them had no guard at all before H3. */
    private fun execSubmit(block: () -> Unit): Boolean = ExecGuard.submit(exec, stopped, block)
    @Volatile private var speaking = false
    /** #373: which utterance owns the speaker. A completion from an utterance that a newer
     *  speak() replaced must not clear the newer one's state (or its mic gate). */
    private val speakSeq = java.util.concurrent.atomic.AtomicLong()
    @Volatile private var currentStream: String? = null
    @Volatile private var turnInFlight = false
    @Volatile private var loopActive = false
    // B1 SINGLE-CAPTURE barge-in: while the turn gate is closed the main recorder r
    // KEEPS running and is drained by the capture loop for a barge decision — when
    // `speaking` (playback mode, platform AEC/NS on r is the echo reference) or when
    // `turnInFlight && !speaking` (generation mode: thinking / tool-calls / first-token
    // latency). No second recorders, no AcousticEchoCanceler-on-a-playback-session.
    // The decision is a sustained-RMS (+ VAD when available) double gate (BargeGate),
    // with leaky (duty-cycle) sustain accumulators since 0.4.0.3.
    // Set when a barge-in lands before startStream returned (currentStream was
    // still null), so the stream loop breaks instead of settling a ghost reply.
    @Volatile private var genCancelled = false
    // #240: the cancel lifecycle per reply id. genCancelled is one flag, reset by the next
    // turn, so it cannot say whether audio belongs to a reply that was cut once the next turn
    // runs; the ledger can. replyGen is the turn whose reply is streaming now (an ER hold's
    // suppressed turn does not replace it).
    private val replies = ReplyLedger()
    @Volatile private var replyGen = -1L
    // #D1: wall-clock of the LAST barge decision (the event=barge-in line), so
    // silenceAll() can log msSinceBarge — the gate-release latency after the
    // decision (the field 878ms lag was main-thread queueing behind TTS callbacks).
    @Volatile private var bargeDecisionAt = 0L
    // The half-duplex listen loop never self-stops: after a turn (and its speech)
    // it keeps listening, hands-free, until stop() — the single realtime loop shape.
    // SPEAK GATE (WS4a): voice a reply only when a call / voice channel is open.
    // Set by the host: MainActivity -> == callLive; RealtimeActivity -> true.
    // Default false = a reply with no open voice channel is TEXT-ONLY (fixes the
    // slash-command-speaks-with-no-call bug).
    @Volatile private var voiceChannelOpen = false
    // C3 audio-focus pause (owner: MainActivity — see acquireVoiceFocus()). A focus
    // LOSS silences the in-flight turn (silenceAll, the ONE cancel path) and sets
    // this flag so the capture loop holds the mic CLOSED (loop stays armed) until
    // the host clears it on AUDIOFOCUS_GAIN. It is NOT stop(): the fg service + the
    // call stay live so the user can re-accept with one tap.
    @Volatile private var focusPause = false
    private var warmTries = 0
    @Volatile private var listening = false
    /** One cold-start retry per listen session: the audio route can come up a beat after the
     *  call starts, and the platform recogniser reports ERROR_CLIENT/ERROR_AUDIO for that. */
    private var listenRetry = 0
    /** The cold-start timestamps the bench (`scripts/cold-start-stt.sh`) reads from logcat:
     *  recogniser ready, eye shown, mic recording, first audio, first partial, first speech. */
    private val coldMarks = ColdStartMarks()
    /** When the eye may say listening: warm recogniser + recording + samples delivered. The
     *  bench measured the eye arriving ~0.2 s before the microphone did, so the state is held
     *  until the leg can actually hear (see ListenReadiness). */
    private val readiness = ListenReadiness()
    private var listener: Listener? = null
    private var bargeInEnabled = true
    @Volatile private var ttsReady = false
    /** Why spoken replies are off, when they are. Empty when TTS is ready.
     *  TTS is an OUTPUT leg: its failure must never stop a call from starting. */
    @Volatile private var ttsIssue: String = ""
    /** #373: spoken replies work, but not in the requested voice (e.g. the voice model is
     *  not installed, so the system voice speaks). Empty when the leg is clean. */
    @Volatile private var ttsNote: String = ""
    @Volatile private var sttReady = false
    @Volatile private var partialRunning = false
    @Volatile private var partialEnabled = false
    // C4 K1: two per-turn latches. firstTextLatch arms the first-TEXT-delta push;
    // firstAudioPushed arms the first-REAL-AUDIO push (see the streamChunk seam in
    // the streaming worker). Both reset at the top of every runStreamedTurn.
    @Volatile private var firstTextLatch = false     // #40/C4: one first-text push per turn
    // TurnWait (naturalness, 2026-11-05): the tools the mind opened and closed this turn — a
    // running tool explains a silent stream, and a started one makes a give-up uncertain — and
    // the last time the caller's voice was heard, so a wait line never talks over them.
    @Volatile private var turnToolCalls = 0
    @Volatile private var turnToolOutputs = 0
    @Volatile private var callerVoiceAt = 0L
    /** The source of the glue playing now (SOURCE_WAIT lines hold the barge check, see the drain). */
    @Volatile private var glueSource = ""
    /** A wait line's echo tail: the barge drain holds until this uptime. */
    @Volatile private var waitLineTailUntil = 0L
    // When that first text landed, for the working lane's `late` witness (milliseconds since).
    // 0 until it lands; reset with the latch at every turn.
    @Volatile private var firstTextAtMs = 0L
    /** The current working window's first-text witness: resets at every tool gap so a line for
        the new window is late only after post-tool reply text lands. */
    private val workingAnchor = WorkingRender.TextAnchor()
    /** A tool wait inside a streamed turn is its own Presence window (pure state). */
    private val toolGap = ToolGap()
    /** Who owns the streaming reply's track across a glue one-shot (pure state). */
    private val replyFloor = ReplyFloor()
    /** True while the streaming worker holds/dequeues a chunk; a tool-gap cue waits for it. */
    @Volatile private var streamWorkerBusy = false
    @Volatile private var firstAudioPushed = false  // C4: one first-audio push per turn (real audio)
    @Volatile private var firstSoundPushed = false  // one speech-end → first-sound push per turn
    // C4: wall-clock launch (t0) of the current streamed turn — the streaming worker
    // reads this so time-to-first-AUDIO is measured from the same origin as stt/Byte/Text.
    @Volatile private var turnStartedAt = 0L
    // Phase 1 (#209 gap 1): WHERE THE CALLER STOPPED TALKING. The capture path knows the
    // last VAD-speech sample of the segment (speechEndAt), so that instant — not the
    // segment's open, and not the turn's launch — is the origin the conversational fields
    // are measured from. pendingSpeechEndAt is handed over once, to the turn this segment
    // starts; a typed turn has no anchor and logs "-" for the speech-end fields.
    @Volatile private var pendingSpeechEndAt = 0L
    /** #217: the last turn boundary (the caller's speech end), kept — not consumed. */
    @Volatile private var lastSpeechEndAt = 0L

    /** #217/D18: ms since the caller last stopped speaking (-1 = no turn yet this call). The
     *  presence report reads it on every render: an aside rendering inside the reply's latency
     *  budget spends the thing it exists to fill. */
    fun msSinceSpeechEnd(): Long =
        lastSpeechEndAt.let { if (it == 0L) -1L else android.os.SystemClock.uptimeMillis() - it }
    @Volatile private var pendingSttDecodeMs = -1L
    /** Per-turn copy of the anchor, so the streaming worker can close the timeline at
     *  "render done" without racing the next segment. */
    @Volatile private var turnSpeechEndAt = 0L
    // T2: wall-clock of the LAST genuine turn activity (an SSE delta/event, a TTS
    // chunk handed to the engine, or a drain mic read). Reset at every gate close and
    // touched from the stream worker + the streaming-TTS worker + the drain loop, so
    // the gate-timeout warn can tell a LONG-but-alive turn (43s stall + 44s tail) from
    // a genuinely stalled gate. Activity only — no behavior.
    @Volatile private var lastActivityAt = 0L
    // T3: the gate EPOCH whose event=turn summary was last emitted. Each real turn arms
    // its own epoch (voiceState.arm()), so a second settle for the SAME epoch — the
    // stop() -> voiceState.reset() race that let the stream abort's reply-error settle
    // re-emit after an outcome=stop turn — is caught here and never double-counts
    // session_turns. Keyed on epoch, NOT gen: gen is reused by text sends (sendText
    // passes the live turnGen), so a gen guard would drop a legitimate second turn's
    // summary. Log-honesty only — no gate behavior.
    @Volatile private var lastTurnLoggedEpoch = -1L
    // The early-start pause: the pref may raise it, never below EarlyStartRule's floor.
    private val voiceState = VoiceLoopState(micInt("vad_early_silence_ms", EarlyStartRule.MIN_EARLY_SILENCE_MS.toInt()).toLong())
    // Fix 1 (early start never truncates): the newest partial hypothesis of the
    // CURRENT segment, with the sample span it was decoded from — reusable as the
    // turn text only when EarlyStartRule.mayReusePartial says it covered the whole
    // utterance. segCounter ids the segment so a late worker never leaks a stale
    // partial into the next one; earlyCommitSeg marks a partial-triggered commit.
    private class PartialHyp(val segId: Long, val text: String, val start: Int, val end: Int)
    private val latestPartial = java.util.concurrent.atomic.AtomicReference<PartialHyp?>(null)
    @Volatile private var segCounter = 0L
    @Volatile private var earlyCommitSeg = -1L
    // #12 (the vanish): the interrupting utterance, captured by the barge drain from
    // its speech onset (with pre-roll) and carried into the next segment. Owned by
    // the capture thread. See BargeCarry.
    private val bargeCarry = BargeCarry(16000)
    // Guards idempotent pipeline re-init on start() so overlapping starts don't double-init.
    @Volatile private var initializing = false
    // Bounded wait on the turn-gate so a stuck reply can't wedge the listen loop forever.
    private val TURN_GATE_TIMEOUT_MS = 60000L
    // 0.6.8: consecutive stream-poll errors before the turn aborts (the field
    // poll-storm fix — 46,712 spins on a dead stream is a CPU burner). 200
    // errors × 100ms waitStream ≈ 20s of hard failure = clearly dead.
    private val POLL_ERROR_MAX = 200
    // T2: the gate-timeout W fires only when the gate is past its ceiling AND nothing
    // (delta/chunk/read) has happened for this long — the genuinely-stalled case.
    private val GATE_STALL_IDLE_MS = 30000L
    // T1 probe thresholds (dd-only near-miss / mic-gap / skip telemetry — zero behavior).
    // ER Phase 4: the presence loop — lives only while Presence runs (host-set gate).
    // It feeds speakGlue (the P3 path) only; never speaks over the mind's reply.
    // The filler cap and the mid-run aside cadence follow the "Presence while working"
    // register (read live per tick).
    // 0.6.7: the narration register (silent/sounds/spoken) + the clip Context.
    val erPresence = ErPresence(
        { glue, source -> if (erPresenceOn) speakGlue(glue, source = source) },
        { presenceDensity().fillerCap },
        { presenceDensity() },
        { presenceMaySpeak() },
    ).also { p ->
        p.clipContext = context
        p.voiceMode = prefString("er_presence_voice", "sounds")
        p.onWorkingSlot = { slot -> requestWorkingLine(slot) }
    }
    /** The "Presence while working" register, migrating the old filler-cap slider when unset. */
    private fun presenceDensity(): PresenceCadence.Density {
        val sp = context.getSharedPreferences("hv", Context.MODE_PRIVATE)
        val legacy = if (sp.contains(PresenceCadence.LEGACY_PREF)) sp.getInt(PresenceCadence.LEGACY_PREF, 2) else null
        return PresenceCadence.resolve(sp.getString(PresenceCadence.PREF, null), legacy)
    }
    /** 0.8/M3c: the soul's decision path, wired by the host (it owns the express layer).
     *  Given the caller's utterance and what the mind is doing, it returns the line the soul
     *  should say — or null, meaning escalate or nothing, in which case the mind's answer is
     *  the voice. Runs off-main; the callback lands on the caller's thread. */
    @Volatile var soulDecide: ((kind: String, text: String, toolContext: String?, audio: FloatArray?, cb: (ErSoulTurn.Outcome, VoiceMood?) -> Unit) -> Unit)? = null
    /** The committed voice turn's audio (16 kHz), for the soul's ears. Set with turnUtterance. */
    @Volatile private var turnAudio: FloatArray? = null

    /**
     * 0.8/M3c: open the call with the soul's own greeting — ER only, and only once the pipeline
     * (including the express layer, which the init gate waits for) is up. One render, before any
     * turn exists: the soul speaks first, so there is no race to lose and turn one is the soul's
     * by construction. Logged like every other soul decision.
     */
    fun soulGreet() {
        val decide = soulDecide ?: return
        decide(ErSoulTurn.KIND_GREETING, "", null, null) { o, _ ->
            // A greeting is spoken whole; a greeting that escalates or opens a beat says nothing.
            val line = (o as? ErSoulTurn.Outcome.Spoken)?.text
            if (line.isNullOrBlank()) return@decide
            main.post {
                if (soulGreeted || speaking) {
                    VoxLog.er("event=er-soul-drop reason=greeting-${if (soulGreeted) "already-said" else "reply-live"}")
                    return@post
                }
                soulGreeted = true
                speakGlue(line, source = "soul-greeting")
            }
        }
    }
    /** The caller's words that started the current mind run, what the mind is using right now
     *  (the latest tool call), and the mid-run asides said this run — the working directive's input. */
    @Volatile private var workingAsk: String? = null
    @Volatile private var mindTool: String? = null
    private val workingSaid = ArrayList<String>()
    /** The run's mid-run aside, rendered early by [prewarmWorkingLine]; one attempt per turn. */
    @Volatile private var workingWarm: WorkingRender? = null

    /**
     * #218: seconds the caller has been waiting on the current run — measured from the same t0
     * ([turnStartedAt]) the latency stats use, so "how long it has been" means the same thing in
     * the stats and in the aside. Null before a turn has started: there is nothing to vouch for,
     * and the guard then keeps refusing every number.
     */
    private fun waitedSeconds(): Long? {
        val t0 = turnStartedAt
        return if (t0 <= 0L) null
        else ((android.os.SystemClock.uptimeMillis() - t0) / 1000L).coerceAtLeast(0L)
    }

    /**
     * A mid-run aside slot opened ([PresenceCadence], on the presence tick): speak the line the
     * run already rendered ([prewarmWorkingLine]) so it lands the instant the slot opens, or —
     * when that render never happened — ask the soul for one now, as before. The line plays as
     * glue (as a beat does) and is refused if the run ended while it rendered: the reply landed,
     * a barge, or the call ended.
     */
    private fun requestWorkingLine(slot: ErPresence.Slot) {
        val decide = soulDecide
        if (decide == null || !erPresenceOn || !erMindLive || glueBlocked() || !presenceMaySpeak()) {
            erPresence.noteWorkingSkip(slot, if (decide == null) "no-soul" else "blocked")
            return
        }
        val gen = turnGen
        val said = synchronized(workingSaid) { workingSaid.toList() }
        // A render started while the run was still working is already in hand, so speaking it
        // leaves no window for the mind's first text to land in (docs/PRESENCE-LATE-DIAGNOSIS.md).
        val warm = workingWarm?.takeIf { it.gen == gen && it.usable() }
        if (warm != null) {
            workingWarm = null   // one warm line per run; a later slot renders for itself
            val rendered = warm.take()
            if (rendered != null) {
                // The line was composed against the directive at render time, so the guard must
                // vouch for THAT directive's numbers — recomposing would refuse an honest line.
                deliverWorkingLine(slot, gen, rendered, said, warm.vouched)
                return
            }
        }
        // No usable warm line (the run was short, or the render rails dropped it): render now.
        val waited = waitedSeconds()
        val directive = ErSoulTurn.workingDirective(workingAsk.orEmpty(), mindTool, said, waited)
        decide(ErSoulTurn.KIND_WORKING, directive, null, null) { o, _ ->
            deliverWorkingLine(slot, gen, o, said, ErSoulTurn.vouchedNumbers(directive))
        }
    }

    /**
     * Render the run's mid-run aside while the mind is still working, instead of when the
     * cadence's slot comes due — that ordering is what let a ~2.5 s render sit between "due"
     * and "delivered", so the mind's first text could land inside it and the line died `late`.
     *
     * [ErFillers.LAG_AFTER_MS] is the earliest admissible point: no working aside can be spoken
     * before it, the turn's own render has finished by then, and the render spacing floor has
     * passed, so the narration is neither dropped nor blanked. One render per run; a render that
     * never lands simply leaves the slot to render on demand.
     */
    private fun prewarmWorkingLine(gen: Long) {
        if (gen != turnGen || !turnInFlight || !erMindLive) return
        val decide = soulDecide ?: return
        if (workingWarm?.gen == gen) return          // already attempted this run
        val said = synchronized(workingSaid) { workingSaid.toList() }
        val waited = waitedSeconds()
        val directive = ErSoulTurn.workingDirective(workingAsk.orEmpty(), mindTool, said, waited)
        val warm = WorkingRender(gen, android.os.SystemClock.uptimeMillis(), ErSoulTurn.vouchedNumbers(directive))
        workingWarm = warm
        decide(ErSoulTurn.KIND_WORKING, directive, null, null) { o, _ ->
            warm.settle(o, android.os.SystemClock.uptimeMillis())
        }
    }

    /** Speak a working aside, or record why the slot passed in silence. [vouched] is the set of
     *  numbers the render's directive carried — since D29/#406 an observation for #256 (a spoken
     *  number outside it is logged, never refused). */
    private fun deliverWorkingLine(
        slot: ErPresence.Slot,
        gen: Long,
        outcome: ErSoulTurn.Outcome,
        said: List<String>,
        vouched: Set<String>,
    ) {
        val line = ErSoulTurn.workingLine(outcome, said)
        main.post {
            val now = android.os.SystemClock.uptimeMillis()
            val skip = when {
                line == null -> "silent"
                // Unchanged rule: a line that lands once the mind's first text is in is late.
                // The timestamp is the same edge the latch marked; it also gives the witness.
                gen != turnGen || workingAnchor.late(now) ||
                    !erPresence.cadenceLive(slot.runId) -> "late"
                glueSpeaking -> "glue-playing"   // one line at a time, never two at once
                !canDeliverSoulLine(line) -> "undeliverable"
                else -> null
            }
            if (skip != null) {
                // Diagnostics: `reason=silent` cannot tell "the soul chose silence" from "the
                // guard refused a good line". The owner asked to see what was thrown away, so
                // the refusal records its cause and the text (hidden unless transcripts are on,
                // exactly as the er-glue lines do). `deltaMs` is the late witness: how far past
                // the mind's first text the line came back (-1 = there was no first text).
                val why = ErSoulTurn.workingReject(outcome, said)
                val raw = (outcome as? ErSoulTurn.Outcome.Spoken)?.text
                val delta = if (skip == "late") {
                    // -1: the skip was not the first-text rule (a new turn, or a dead cadence),
                    // so "milliseconds since the first text" has no meaning.
                    val since = if (gen == turnGen && workingAnchor.textAtMs() > 0L) (now - workingAnchor.textAtMs()).toString() else "-1"
                    " deltaMs=$since"
                } else ""
                VoxLog.er(
                    "event=er-presence detail line=${slot.line} why=${why ?: "-"} " +
                        "text=${if (logTranscripts()) (raw ?: "-").replace("\n", " ").take(90) else "<hidden>"}" +
                        delta
                )
                erPresence.noteWorkingSkip(slot, skip); return@post
            }
            // D20: a line that survived shape repair is SPOKEN, and the log says what was changed
            // (`reason=cut / markup / fence / title / courtesy`). A refused line logs the detail
            // above instead, so the field can tell "shortened" from "silenced".
            val repairs = ErSoulTurn.workingRepairs(outcome, said)
            if (repairs.isNotEmpty()) erPresence.noteWorkingRepair(slot, repairs.joinToString(","))
            // #256 observation (D29/#406): a number the client did not supply is spoken, and
            // counted here so the measurement can see what the unrestricted model does.
            val invented = ErSoulTurn.unvouchedNumbers(line!!, vouched)
            if (invented.isNotEmpty()) {
                VoxLog.er("event=er-presence observe line=${slot.line} numbers-unvouched=${invented.size}")
            }
            synchronized(workingSaid) { workingSaid.add(line!!) }
            erPresence.noteWorkingLine(slot, "soul", line!!)
            speakGlue(line!!, source = SOURCE_WORKING)
        }
    }

    /** One greeting per call. Reset in [stop] so the next call opens the same way. */
    @Volatile private var soulGreeted = false
    @Volatile private var soulSpokeThisTurn = false

    /** One turn's soul state; guarded by its own monitor. D30: the soul no longer gates the mind,
     *  so this is bookkeeping for the receipt and the field log only. */
    private class SoulTurnState {
        var mood: VoiceMood? = null
        /** The soul's own decision, in the log vocabulary ([ErSoulTurn.decisionName]). */
        var decision: String = "-"
        /** D30: the beat was AUDIBLE — set from the TTS start callback, never on render. */
        var played = false
    }

    // ---- ErHandoff: one receipt per turn, never two ----
    // The turn paths race (a cancel, a submit failure and the finally can all reach the same
    // gen), so the log line is latched by gen rather than trusted to one caller.
    private val handoffLock = Any()
    private var handoffNotedGen = -1L

    /**
     * The handoff receipt: did the mind receive this turn? Exactly one line per gen — first
     * writer wins, so a bail path and the turn's own `finally` cannot both report.
     */
    private fun noteHandoff(gen: Long, ok: Boolean, reason: String, soul: String, askChars: Int) {
        synchronized(handoffLock) {
            if (handoffNotedGen == gen) return
            handoffNotedGen = gen
        }
        VoxLog.er(ErHandoff.receipt(gen, ok, reason, soul, askChars))
    }

    /** Would a working aside be heard right now? The same gates [speakGlue] applies — voice
     *  off, a reply still playing, the claim guard, the same-text guard — checked first so the
     *  slot records why it passed in silence instead of handing a doomed line to the glue. */
    private fun canDeliverSoulLine(text: String): Boolean {
        if (!erPresenceOn || glueBlocked()) return false
        if (ErSoulTurn.claimsResult(text)) return false
        val now = android.os.SystemClock.uptimeMillis()
        return synchronized(recentGlue) { !ErSoulTurn.isRepeat(text, recentGlue.filter { now - it.second <= ErSoulTurn.REPEAT_WINDOW_MS }, now) }
    }
    /** 0.8/M3c: the same-text guard's ring — (line, spokenAtMs), pruned on use. */
    private val recentGlue = ArrayList<Pair<String, Long>>()

    private fun prefsGetInt(k: String, d: Int) =
        context.getSharedPreferences("hv", Context.MODE_PRIVATE).getInt(k, d)
    @Volatile private var erActive = false
    /** #222/D16: the host sets this from [PresenceGate] — the user asked for Presence AND
     *  its model is downloaded AND able to start. When false the app is normal operation:
     *  no presence loop, no asides, and no presence context on the voice turn. (A spoken turn
     *  still carries the call register and the voice reasoning effort — see runStreamedTurn.) */
    @Volatile var presenceActive: Boolean =
        PresenceGate.enabled(context) && ModelCatalog.isInstalled(context, "gemma-e2b")
    // ER Phase 5: a live mind turn while Presence runs (the semantic barge scope
    // applies only then). Set true per voice turn, cleared with the window.
    @Volatile private var erMindLive = false
    // ER Phase 5: the utterance that STARTED the current mind turn — bookkeeping
    // only (the classify input is the INTERRUPTING speech, captured in erBargeSeg).
    @Volatile private var turnUtterance: String? = null
    // 0.6.2 HOLD-drop fix: the gen whose gate was released by an er-barge-hold.
    // A HOLD keeps the mind streaming but reopens the mic (the gate must release),
    // so when the mind's reply lands, `voiceState.released()` would read as a
    // CANCELLED turn and ReplySettleRule would DROP the reply (silent text on the
    // non-streaming TTS leg — the streaming leg was never affected; `streamed`
    // stays open through a hold and retires normally). This witness says: the
    // release was a HOLD, the turn is ALIVE — settle it like an ordinary turn.
    @Volatile private var erHoldReleasedGen = -1L
    /** F3: a retry is already scheduled for the queued turn (never two pending flush posts). */
    @Volatile private var pendingFlushScheduled = false
    // F3 (2026-11-04 review): the caller's words that arrived while a turn was in flight — a
    // hold with content, or a turn suppressed by `turnInFlight`. One slot, newest wins; it is
    // submitted when the current turn settles ([runPendingTurn]), never discarded.
    private val pendingTurn = PendingTurn()
    // B1 (#421): the last line the PHONE said, and which lane said it. The mind never hears the
    // soul, so this is what its instructions report as `soul=` / `last_line=`.
    @Volatile private var lastHeardLine = ""
    @Volatile private var lastHeardSource = ""
    // 0.6.2 user-facing gates (Settings ER section): semantic barge scope +
    // soul presence. Read per turn (the Settings write is immediate).
    @Volatile private var erSemanticBarge = true
    @Volatile private var erPresenceOn = true
    private fun prefsGetBoolean(k: String, d: Boolean) =
        context.getSharedPreferences("hv", Context.MODE_PRIVATE).getBoolean(k, d)
    // ER Phase 5: interrupting-speech capture — frames gathered by the barge
    // drain while the mind is generating (no playback running). Transcribed
    // post-barge to classify cancel-vs-hold (the fire-and-hold read).
    private val erBargeSeg = ArrayList<Float>(16000 * 4)
    // 0.6.2 echo guard (user-facing slider, "er_echo_skip_ms", default 700): after
    // a soul filler ENDS, skip erBargeSeg capture for this long — the speaker-leak
    // tail outlives glueSpeaking by a beat. 0 = off (capture everything).
    @Volatile private var erEchoSkipMs = 700L
    @Volatile private var erEchoSkipSinceMs = 0L
    private val BARGE_READ_GAP_MS = 500L      // a drain r.read() return gap this big -> the mic loop is starved
    private val BARGE_NEARMISS_WINDOW_MS = 2000L  // at most one event=barge-nearmiss per this window
    private val BARGE_SKIP_STATE_MS = 3000L   // the !spk && !turnInFlight skip state held this long -> deaf window

    // ---- #282: approvals -----------------------------------------------------
    // The once-only gate owns the safety properties (never auto-approve, timeout is a
    // deny, a duplicate answer is a local no-op). This class owns the Android edges:
    // the card callback, the scheduler, and the existing microphone path.
    private val approvalGate = ApprovalGate()
    /**
     * #376: the run the debug-only arm placed. It belongs to no turn, so a turn ending must
     * not withdraw its request (see [closeApprovals]); "" when no arm is watching.
     */
    @Volatile private var armRunId = ""
    /**
     * Runs whose approval outlived the stream loop that raised it. A dropped socket is
     * not a dead run: keeping the request here is what stops a later turn's
     * `closeApprovals` from withdrawing a card the user can still answer. Removed when
     * the run is re-read and found terminal (or on hangup).
     */
    private val heldApprovalRuns = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
    /**
     * The approval keys THIS turn's stream raised. The budget pauses only for a card
     * whose run belongs to the current turn; a held or debug-arm card from earlier is
     * not the agent's time to wait on.
     */
    private val turnApprovalKeys = LinkedHashSet<String>()
    /** The request whose card is on screen; "" when none. */
    @Volatile private var approvalShownKey = ""
    /** 0.9.1 soak: "say approve or no", at most once per card. */
    private val approvalNudge = ApprovalNudge()
    /** The request whose timeout is scheduled; "" when none. */
    @Volatile private var approvalTimeoutKey = ""
    private val approvalTimeout = Runnable {
        val key = approvalTimeoutKey
        if (key.isEmpty()) return@Runnable
        // A late timeout loses to a human answer: the gate returns null once answered.
        approvalGate.timeout(key)?.let { submitApproval(it) }
    }
    // Voice capture while a request is up, inside the SAME single-capture drain that
    // already listens for a barge. No second recorder and no second recogniser.
    private val approvalSeg = ArrayList<Float>(16000 * 4)
    private val approvalPre = FloatRing(16000 / 4)
    private var approvalInSpeech = false
    private var approvalSilentMs = 0L
    @Volatile private var approvalDecoding = false
    private val APPROVAL_PAUSE_MS = 600L

    // ---- The wait prompt (the silent ceiling asks instead of abandoning) -----
    // This is NOT an approval: it never enters approvalGate, carries no id, and cannot be
    // answered through submitApproval. It rides the same card surface only.
    private val waitRun = WaitPromptRun()
    @Volatile private var waitCardUp = false
    /** Optional host-stated remaining allowance for the run; null = the app's 120 s default. */
    @Volatile private var waitHostRemainingMs: Long? = null
    /** The budget got its one "keep waiting" extension for this turn. */
    @Volatile private var waitBudgetExtended = false
    // G0.3 sampler lifecycle: only a line whose listening loop actually started can
    // contribute a sample. MainActivity owns the call boundary and passes its explicit
    // ENDED-vs-REPLACED signal to stop(); a route-rebuild replacement inherits the prior
    // line's snapshot via carriedSample until it starts listening or the call ends. The
    // constructor never touches this state, so a probe/test controller cannot adopt it.
    private var sampleLine = SampleStore.Line<PendingSample>()
    // Same-track sample offset for the audible segment clock (guarded by cursorLock).
    private var segmentSamplesOnTrack = 0

    init {
        // 0.8/M2.1: a PROBE-ONLY controller exists to ping the gateway and nothing
        // else. It must NOT build the speech pipeline. The dial path used to
        // construct a full VoiceController (TTS + Whisper + Silero load as
        // constructor side effects) and then drop the reference — so every app open
        // loaded the whole pipeline TWICE, ~10s apart, with the first copy discarded
        // (the 09-10 field log shows both load rounds plus `warm-wait retry=1`). The
        // dial path's own documented intent is "opening the app should not fire a
        // real model turn just to colour a pill"; that applies to LOADING too.
        if (!probeOnly) initPipeline()
    }

    /** Build the snapshot stamped into a call's sample (turns/outcome at stop time). */
    private fun sampleSnapshot(): PendingSample {
        val app = context.applicationContext ?: context
        val prefs = app.getSharedPreferences("hv", Context.MODE_PRIVATE)
        return PendingSample(
            context = app,
            build = PresenceDiagnosticCollect.versionName(app),
            gate = if (AlphaGate.masterOn(prefs)) "on" else "off",
            turns = LatencyStats.sessionTurns(),
            outcome = LatencyStats.sessionOutcome().ifBlank { "none" },
        )
    }

    /** Resolve the sampler at stop. The pure transition ([SampleStore.Line.stop]) decides
     *  whether this stop writes a sample, carries it to a route-rebuild replacement, or
     *  writes nothing (never-started line, already recorded). A genuine end writes
     *  synchronously here, so a process death after hang-up cannot lose it. */
    private fun resolveSampleOnStop(signal: SampleStore.StopSignal) {
        try {
            val toWrite = synchronized(sampleLock) {
                val line = sampleLine.copy(carried = carriedSample)
                val (next, write) = line.stop(signal) { sampleSnapshot() }
                sampleLine = next
                carriedSample = if (signal == SampleStore.StopSignal.REPLACED) next.carried else null
                write
            }
            if (toWrite != null) writeSample(toWrite)
        } catch (t: Throwable) { VoxLog.w("event=sample-failed reason=${t.javaClass.simpleName}") }
    }

    /** The speech pipeline: TTS + STT + VAD, each loading its own on-device model.
     *  Built by [init] unless this controller exists only to probe the gateway. */
    private fun initPipeline() {
        // A fresh pipeline load is the cold-start boundary the bench measures: every marker
        // may fire again from here, and nowhere else (a second call on a warm pipeline is
        // not a cold start, so it does not re-stamp ready/eye/first-audio).
        coldMarks.reset()
        // #373: the voice-output leg is owned by TtsEngineHost from here on. It applies
        // TtsPolicy (requested engine when its model is installed, else the system voice
        // WITH the reason kept), replaces an engine that dies, and is the only thing that
        // ever releases one.
        // Blessed default: auto-use the best installed on-device voice — Supertonic
        // consistent one in the field), else Supertonic — and System only when neither is present. An explicit
        // user choice in Settings always wins.
        val requestedVoice = prefString("tts", ModelCatalog.defaultTts(context))
        VoiceCapability.warning(requestedVoice, AppLocale.current(context))?.let { VoxLog.w(it) }
        val host = TtsEngineHost(
            requested = { prefString("tts", ModelCatalog.defaultTts(context)) },
            installed = { id -> ModelCatalog.isInstalled(context, id) },
            factory = { token -> ttsEngineFor(context, token) },
            onChange = { st -> onTtsState(st) },
            warn = { VoxLog.w(it) },
            debug = { VoxLog.d(it) },
            environment = { _token, engineImpl ->
                SpeechEnvCollect.capture(
                    context = context,
                    profile = engineImpl.profile,
                    engine = engineImpl.speechEngine,
                    voice = engineImpl.speechVoice,
                    mood = (engineImpl as? SherpaTts)?.mood ?: VoiceMood.WARM,
                    appliedRate = engineImpl.appliedRate,
                )
            },
        )
        ttsHost = host
        host.ensure()
        VoxLog.d("pipeline: tts=${host.state.engine} (voice=${host.state.requested}) ttsReady=$ttsReady")
        // STT backend/model from Settings: on-device Whisper (selected model), a
        // user-supplied OpenAI-compatible `remote` endpoint, or platform
        // (SpeechRecognizer fallback).
        stt = buildStt()
        stt?.init { onSttReady(it) }
        if (ModelCatalog.isInstalled(context, "silero-vad")) {
            vad = SileroVadGate(context, micFloat("vad_threshold", 0.5f)); vad?.init {}
        }
        VoxLog.d("pipeline: stt=${stt?.name} sttReady=$sttReady vad=${vad?.isAvailable}")
        // #209: the per-release baseline is taken "gate off, on a fresh install", and until now
        // nothing wrote that state down — a row labelled gate-off was a claim about a switch no
        // one could read back out of the log. One line, at assembly, says what the gate was on
        // this call: the master, and each set with the dependency rule already applied.
        val gatePrefs = context.getSharedPreferences("hv", Context.MODE_PRIVATE)
        VoxLog.d("event=alpha-gate state=${if (AlphaGate.masterOn(gatePrefs)) "on" else "off"} " +
            AlphaGate.FeatureSet.entries.joinToString(" ") {
                "${it.name.lowercase()}=${AlphaGate.allows(gatePrefs, it)}"
            })
    }

    /**
     * #373: the voice leg's state changed — engine installed, ready, fell back, failed, or
     * was released. Everything the rest of the controller and the screen see is derived
     * here, from the host's state, so "down" and "up" travel the same path (a fallback that
     * recovers must clear the degraded line, not just set it once).
     */
    private fun onTtsState(st: TtsEngineHost.State) {
        ttsReady = st.speaking
        ttsIssue = if (st.speaking) "" else st.issue
        ttsNote = if (st.speaking) st.note else ""
        // The speech-locked transcript needs the phrase seam on whichever engine is live;
        // a replacement engine must be wired exactly like the first one.
        (tts as? SherpaTts)?.onAudioSegment = { text, samples -> recordAudioSegment(text, samples) }
        // Nothing to announce while an engine is merely still loading, or after the call
        // has released it.
        if (st.released) return
        if (!st.speaking && st.issue.isBlank()) return
        val line = when {
            !st.speaking -> st.issue
            st.note.isNotBlank() -> st.note
            else -> ""   // recovered: the screen puts the call's own line back
        }
        main.post { listener?.onSpokenReplies(line, !st.speaking) }
    }

    /** Set when the streaming STT arm failed to load in this controller; the shipped model
     *  is used for the rest of its life (a new session tries the streaming arm again). */
    @Volatile private var streamInitFailed = false

    /** The on-device model to load (pickOnDeviceStt): the streaming arm when selected and
     *  usable, else the selected shipped model when installed, else none (platform). */
    private fun onDevicePick(): OnDeviceSttPick {
        val model = prefString(ModelCatalog.KEY_STT_MODEL, ModelCatalog.DEFAULT_STT_MODEL)
        val stream = prefString(ModelCatalog.KEY_STT_STREAM_MODEL, "")
        val status = when {
            !ModelCatalog.isStreamingStt(stream) -> StreamSttStatus.ABSENT
            streamInitFailed -> StreamSttStatus.INIT_FAILED
            ModelCatalog.isInstalled(context, stream) -> StreamSttStatus.READY
            ModelCatalog.blessed.firstOrNull { it.id == stream }?.let { ModelDownloads.state(context, it) }
                .let { it is ModelDownloads.State.Queued || it is ModelDownloads.State.Running } -> StreamSttStatus.DOWNLOADING
            else -> StreamSttStatus.ABSENT
        }
        return pickOnDeviceStt(stream, status, model, ModelCatalog.isInstalled(context, model))
    }

    private fun logFallback(pick: OnDeviceSttPick) {
        val reason = pick.fallbackReason ?: return
        VoxLog.w("event=stt-fallback reason=$reason from=${prefString(ModelCatalog.KEY_STT_STREAM_MODEL, "")} to=${pick.modelId ?: "platform"}")
    }

    /** The on-device leg (streaming arm or the selected shipped model), else platform (null). */
    private fun onDeviceStt(): VoxStt? {
        val pick = onDevicePick()
        logFallback(pick)
        return pick.modelId?.let { onDeviceSttFor(context, it) }
    }

    private fun buildStt(): VoxStt? {
        val backend = prefString(ModelCatalog.KEY_STT_BACKEND, ModelCatalog.BACKEND_ONDEVICE)
        val pick = onDevicePick()
        val leg = resolveSttLeg(backend, prefString(KEY_STT_REMOTE_URL, ""), pick.modelId != null)
        // An explicit Platform or a working Remote never consults the on-device pick.
        if (leg != ModelCatalog.BACKEND_REMOTE && backend != ModelCatalog.BACKEND_PLATFORM) logFallback(pick)
        return when (leg) {
            ModelCatalog.BACKEND_REMOTE -> RemoteStt(context).also { remoteLeg = it }
            ModelCatalog.BACKEND_ONDEVICE -> pick.modelId?.let { onDeviceSttFor(context, it) }
            else -> null   // platform SpeechRecognizer (Settings -> Platform)
        }
    }

    /** STT init result. When the `remote` leg was configured but its availability
     *  probe failed, fall back at runtime to the on-device chain (else platform)
     *  and log `event=stt-fallback` once, so the degraded mode is visible. The
     *  final-transcribe already nulls a failed call — this just swaps in a live
     *  leg so the loop keeps hearing the user instead of a dead RemoteStt. */
    private fun onSttReady(ok: Boolean) {
        sttReady = ok
        readiness.recognizer(ok)
        // The moment the recogniser answers — the other side of the bench's eye-vs-ready gap.
        coldMarks.first("ready", "stage=ready ok=$ok name=${stt?.name}")
        if (ok) return
        // The streaming arm would not load (memory, a damaged file): swap in the selected
        // shipped model — the existing path — and say so (event=stt-fallback reason=init-failed).
        val failed = stt
        if (failed is OnlineNemotronStt && !streamInitFailed) {
            streamInitFailed = true
            failed.shutdown()
            val fallback = onDeviceStt()
            stt = fallback
            if (fallback != null) fallback.init { onSttReady(it) }
            return
        }
        if (remoteLeg == null) return
        remoteLeg = null
        val fallback = onDeviceStt()
        VoxLog.w("event=stt-fallback from=remote to=${if (fallback != null) "on-device" else "platform"}")
        stt = fallback
        if (fallback != null) fallback.init { onSttReady(it) }
    }

    /** True once the offline STT (+ VAD) is loaded/warm and the voice leg has DECIDED
     *  (it need not have succeeded: a refused leg still lets the call gate answer). TTS
     *  readiness is deliberately not part of warmth — a broken output leg must not keep
     *  the call from starting (#330). Use [ttsStatus]/[callGate] to report it separately. */
    fun isWarm() = sttReady && (vad?.isAvailable != false) && (ttsHost?.state?.settled != false)

    /** The readiness gate's hearing leg: the recogniser answered ready (`sttReady=true`) and
     *  the VAD, when one is installed, is up. Observed state only. */
    fun hearingReady(): Boolean = sttReady && (vad?.isAvailable != false)

    /** The readiness gate's voice leg: an engine is warm (`event=tts-ready`), not merely
     *  selected. */
    fun voiceWarm(): Boolean = ttsHost?.state?.speaking == true

    /** The voice leg's refusal in TtsPolicy's own words, or null while it is not refused. */
    fun voiceRefusal(): String? = callGate().takeIf { !it.starts }?.line

    /** Non-empty when spoken replies are unavailable, with the reason to show the user. */
    fun ttsStatus(): String = if (ttsReady) "" else ttsIssue.ifBlank { "text-to-speech unavailable" }

    /** #373: non-empty when spoken replies work but not in the requested voice (the system
     *  voice is standing in). The call is fine; the setting is not being honoured, and the
     *  screen says so instead of the app silently substituting an engine. */
    fun ttsFallbackNote(): String = if (ttsReady) ttsNote else ""

    /** The call-start decision for the voice leg. When it refuses, [TtsPolicy.CallGate.line]
     *  names what is missing and where to get it; when it starts on a stand-in voice, the
     *  line says which voice speaks. Never both silent and unexplained. */
    internal fun callGate(): TtsPolicy.CallGate {
        val st = ttsHost?.state ?: return TtsPolicy.CallGate(starts = true, line = "")
        return TtsPolicy.callGate(st.settled, st.speaking, st.issue, st.note)
    }

    /** True when the listen loop is actually running (capturing). NOT a sticky flag:
     *  the Activity gates re-open on this, so it can restart after a stop/background/
     *  turn instead of being locked out forever. */
    fun isListening() = listening && loopActive

    /** Warm-up breakdown for diagnostics: which leg is not yet ready. */
    fun warmDiagnostics(): String =
        "sttReady=$sttReady ttsReady=$ttsReady ttsIssue=${ttsIssue.ifBlank { "-" }} vadAvailable=${vad?.isAvailable != false} vadPresent=${vad != null} ${ttsHost?.diagnostics() ?: "ttsEngine=-"}"

    /** Set/replace the render callbacks (works for text turns too — the send path). */
    fun attachListeners(l: Listener) { listener = l }

    /** Begins the listening loop. Returns true when STT is actually running. */
    fun start(l: Listener, enabled: Boolean): Boolean {
        listener = l; bargeInEnabled = enabled
        listenRetry = 0   // a new call gets its own cold-start retry
        // Re-initialize any pipeline leg that stopped warming (e.g. after stop() reset the
        // ready flags) so a fresh start doesn't listen against a dead TTS/STT/VAD.
        ensureWarm()
        // Don't open the mic until the models are fully warm (maintainer: the delayed
        // first turn + the double-fire both came from listening before the pipeline loaded).
        if (!isWarm()) {
            listener?.onState("warming")
            if (warmTries++ < 30) { main.postDelayed({ if (listener === l) start(l, enabled) }, 500); return true }
            warmTries = 0
        }
        warmTries = 0
        val started = if (stt != null) listenOffline() else postListen()   // on-device Whisper, else platform STT
        if (started) {
            // This line actually opened listening: it now owns the call's single terminal
            // sample. A snapshot carried from a line a route rebuild replaced is superseded.
            synchronized(sampleLock) {
                sampleLine = sampleLine.startListening()
                carriedSample = null
            }
        }
        return started
    }

    // --- On-device Whisper loop: capture mic -> VAD/silence -> transcribe -> turn ---
    // Platform SpeechRecognizer must run on the MAIN thread; post it.
    private fun postListen(): Boolean {
        main.post { listen() }
        return true
    }

    /** The loudest sample in a raw read, in PCM units — the bench's proof that the recorder is
     *  delivering signal (an all-zero peak is a digitally silent, i.e. deaf, microphone). */
    private fun micPeak(buf: ShortArray, n: Int): Int {
        var peak = 0
        for (i in 0 until n) {
            val a = kotlin.math.abs(buf[i].toInt())
            if (a > peak) peak = a
        }
        return peak
    }

    private fun listenOffline(): Boolean {
        if (loopActive) return false
        // The eye is NOT claimed here. It means "the leg is hearing", and at this point
        // neither the recorder nor the recogniser has said anything: the bench measured this
        // line landing ~30–90 ms before the recorder was recording and ~170–220 ms before the
        // first samples existed, so an utterance begun on it lost its opening. It is announced
        // from the loop, on the first read that returns samples.
        listening = true
        // A cold recogniser cannot hear either. start()'s warm gate normally prevents this;
        // this is the last line of defence for its forced path (warm retry cap reached), which
        // used to open a mic against a leg whose every decode returns null — silently.
        if (stt != null && !sttReady) {
            VoxLog.w("event=listen-hold reason=stt-not-ready")
            listening = false
            listener?.onState("warming")
            return false
        }
        val sr = 16000
        val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return listen()
        return try {
            // Hardware noise suppression + echo cancel on the capture side (many devices
            // enable real AEC/NS from VOICE_COMMUNICATION). Default on; the mic settings
            // let the user switch back to raw MIC.
            val source = if (micBool("mic_aec", true)) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.MIC
            val r = AudioRecord(source, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf)
            if (r.state != AudioRecord.STATE_INITIALIZED) return listen()
            record = r
            // #40/#81: push an extra platform NS on the record's session for the
            // loud-environment case, on top of VOICE_COMMUNICATION AEC/NS. Optional
            // (ns_extra) — disable if a device double-processes the speech.
            try {
                if (micBool("ns_extra", true) && android.media.audiofx.NoiseSuppressor.isAvailable()) {
                    ns?.release(); ns = null
                    ns = android.media.audiofx.NoiseSuppressor.create(r.audioSessionId)?.also { it.enabled = true }
                    VoxLog.d("mic: extra NoiseSuppressor attached (session ${r.audioSessionId}) enabled=${ns?.enabled}")
                }
            } catch (_: Throwable) {}
            val shortBuf = ShortArray(1024)
            // Mic settings (user-changeable, logged so their impact is visible).
            val silenceMs = micInt("vad_silence_ms", 800)      // "the pause" that ends your turn
            val maxMs = micInt("vad_max_ms", 15000)
            // B2 (revised): absolute ceiling is an OPT-IN crash-guard for noisy
            // environments where the VAD never releases; 0 = disabled (default)
            // so a user talks until their natural pause ends the turn.
            val hardMs = micInt("vad_max_hard_ms", EndpointRule.DEFAULT_HARD_MS).toLong()
            val minSpeechMs = micInt("vad_min_speech_ms", 300)
            val sourceName = if (source == MediaRecorder.AudioSource.VOICE_COMMUNICATION) "VOICE_COMMUNICATION(AEC/NS)" else "MIC"
            VoxLog.d("mic: source=$sourceName threshold=${VoxLog.num(micFloat("vad_threshold", 0.5f))} silence=${silenceMs}ms minSpeech=${minSpeechMs}ms max=${maxMs}ms hard=${hardMs}ms")
            // #228: one AudioRecord for the call, logged with its logical session so a field
            // log can prove continuous capture did not stop/restart it between turns.
            val micSession = MicSession(r.audioSessionId)
            VoxLog.d("event=capture-mic action=open session=${micSession.sessionId} source=$sourceName")
            fun stopRecorder(reason: String) {
                // The loop-end also runs after a legacy turn-end stop: only a stop that
                // actually stopped a recording recorder is a stop in the session summary.
                if (r.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    VoxLog.d("event=capture-mic action=stop-skip reason=$reason ${micSession.summary()}")
                    return
                }
                val stopped = try { r.stop(); true } catch (_: Throwable) { false }
                if (stopped) micSession.onStop(reason)
                VoxLog.d("event=capture-mic action=stop reason=$reason stopped=$stopped ${micSession.summary()}")
            }
            // 0.5.0.1 / H3: route the capture-loop submit through the guard. It re-checks
            // stopped/isShutdown AND catches the RejectedExecutionException from the check-
            // then-act race, so a start() racing teardown bails to `false` (don't open the
            // mic) instead of throwing into the platform-STT fallback below.
            if (!execSubmit {
                val seg = ArrayList<Float>(sr)
                // Cold-start mic level (the bench's evidence about a capture window that is
                // open but near-silent): one line per 500 ms for the first 4 s of the call.
                var loopStartedAt = 0L
                var lastLevelAt = 0L
                // #12: the interrupting utterance carried out of the last barge drain;
                // non-null means the next segment STARTS with it (already in speech).
                var seed: FloatArray? = null
                // EchoTailRule: when the previous reply's audio ended + its plausible tail. 0 = no
                // reply just played (first segment, or after a barge-seeded turn).
                var echoGuardUntil = 0L
                // 0.9.1: the playback barge floor, measured from the reply's own echo. It
                // spans turns (the echo belongs to this line, not to one reply) and a
                // rebuilt line relearns. See EchoFloor and docs/BARGE-WHY-0.7-WORKED.md.
                val echoFloor = EchoFloor()
                // #228 — continuous capture, read ONCE per call: the recorder stays open and
                // the live stream is fed every 100 ms instead of every 900 ms. It is Presence's
                // listening setting: its switch defaults on, but nothing runs unless Presence is
                // allowed.
                val liveStt = stt as? LiveStt
                val listeningAlpha = AlphaGate.allows(context, AlphaGate.FeatureSet.PRESENCE)
                val continuousOn = listeningAlpha && micBool(ContinuousCapture.KEY, ContinuousCapture.DEFAULT_ON)
                val continuous = ContinuousCapture.active(continuousOn, liveStt != null)
                // #229 — semantic endpointing, its own switch, and it engages only on fresh
                // partials: its thresholds are fitted to 100 ms frames, so without continuous
                // capture a "stable" partial is a quarter-second-old fact.
                val semanticOn = listeningAlpha && micBool(SemanticEndpoint.KEY, SemanticEndpoint.DEFAULT_ON)
                val semantic = if (ContinuousCapture.semanticReady(semanticOn, continuous))
                    EndpointWatch(SemanticEndpoint.Eagerness.of(
                        prefString(SemanticEndpoint.KEY_EAGERNESS, SemanticEndpoint.Eagerness.BALANCED.key)),
                        AppLocale.current(context))
                else null
                // #229 A′: internal segId -> provisional snapshot. PROVISIONAL starts a tail
                // decode on a copy; resumed speech discards it; only FINAL/ceiling commits.
                val provisional = ProvisionalEndpoint()
                if (continuousOn && liveStt == null)
                    VoxLog.w("event=capture-continuous skip reason=no-live-stream")
                if (semanticOn && semantic == null)
                    VoxLog.w("event=endpoint-semantic skip reason=no-continuous-capture")
                VoxLog.d("event=capture-continuous on=$continuous partialMs=${ContinuousCapture.cadenceMs(continuous)} semantic=${semantic?.eagerness?.key ?: "off"} session=${micSession.sessionId}")
                // #245 — acknowledgements while the caller talks. A Presence setting, and only
                // on continuous capture: a pause inside an utterance is not observable at 900 ms.
                val turnTaking = AlphaGate.allows(context, AlphaGate.FeatureSet.PRESENCE)
                val ackRate = if (turnTaking && continuous) Backchannel.Rate.of(prefString(Backchannel.KEY_RATE, Backchannel.DEFAULT.key))
                    else Backchannel.Rate.OFF
                val ackLedger = Backchannel.Ledger()
                if (turnTaking && !continuous) VoxLog.w("event=backchannel skip reason=no-continuous-capture")
                var ackRotate = 0
                // The partial cadence, call-scoped: the legacy 900 ms clock runs from the mic
                // opening (unchanged), and continuous capture restarts it at each segment's
                // first sample (there is nothing to decode before a segment exists).
                val cadence = PartialCadence(ContinuousCapture.cadenceMs(continuous), android.os.SystemClock.uptimeMillis())
                // ONE owning loop. Half-duplex: it listens OR speaks, never both — so it
                // can NEVER hear its own reply (the self-trigger/echo). The hard speak-gate
                // (turnDone.await through speech-complete) enforces that.
                while (listening) {
                    loopActive = true
                    commitRequested = false
                    // C3 focus-loss pause: hold the mic closed (but keep the loop
                    // armed) until the host clears the flag on AUDIOFOCUS_GAIN — the
                    // controller is never stopped here (the call stays one tap away).
                    while (listening && focusPause) android.os.SystemClock.sleep(200L)
                    if (!listening) break
                    // #228: with continuous capture the recorder is opened once for the call
                    // and left recording across turns — no stop/start seam, no re-negotiated
                    // AEC/NS session between turns. Without it, unchanged: start per turn.
                    val startReason = micSession.startReason(
                        continuous, r.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                    if (startReason != null) {
                        try { r.startRecording() } catch (_: Throwable) { break }
                        micSession.onStart(startReason)
                        if (micSession.starts == 1)
                            coldMarks.first("mic", "stage=mic-recording state=${r.recordingState}")
                        VoxLog.d("event=capture-mic action=start reason=$startReason ${micSession.summary()}")
                    }
                    // The eye goes up on this segment's FIRST SAMPLES, not here: a freshly
                    // started recorder is not audible yet, and the caller speaks on the eye.
                    // Every frame read before the announce is fed below like any other, so the
                    // utterance's opening is decoded and queued into the segment — never dropped.
                    readiness.rearm()
                    var eyeShown = false
                    var inSpeech = false; var silentMs = 0
                    var extendedLogged = false   // B2: one endpoint-extended log per utterance
                    // #18: ~250ms pre-roll ring (sr/4 samples @16kHz) so the VAD's
                    // start-detection delay doesn't clip the first word(s) the user says.
                    // O(1) append/overwrite — the old ArrayList<Float> did removeAt(0)
                    // per sample (an O(n) arraycopy + a box per sample, every read).
                    val preBuf = FloatRing(sr / 4)
                    seg.clear()
                    val segId = ++segCounter
                    latestPartial.set(null)
                    // TranscriptValidator inputs: the frames the VAD called speech.
                    var speechSamples = 0
                    // EarlyStartRule.mayReusePartial: seg index just past the last speech frame.
                    var lastSpeechEnd = 0
                    val seeded = seed
                    seed = null
                    // EndpointRule.utteranceMs: when this segment's SPEECH began (0 = not yet).
                    var speechStartAt = 0L
                    var provisionalBudgetLogged = false
                    if (seeded != null) {
                        // #12: the barge's words open this segment — in speech, with their
                        // onset pre-roll, so the utterance is transcribed whole as the turn.
                        for (f in seeded) seg.add(f)
                        inSpeech = true
                        speechSamples = seeded.size
                        lastSpeechEnd = seg.size
                    }
                    val segStart = android.os.SystemClock.uptimeMillis() - seg.size * 1000L / sr
                    if (seeded != null) speechStartAt = segStart   // the carry opens in speech
                    // VAD-driven segmentation: gather one utterance; close it on a pause.
                    val partialEnabled = micBool("partial_stt", true)
                    // #235: the streaming arm keeps ONE stream for this utterance; the partial
                    // worker feeds it only seg[liveFed, …) — the audio it has not decoded yet —
                    // and the turn's text finishes that stream instead of re-decoding the clip.
                    val live = liveStt
                    var liveFed = 0
                    // #228: the cadence IS the switch — one partial per 100 ms with continuous
                    // capture, per 900 ms without it. #229's stability clock runs on these ticks,
                    // which is why the endpointer needs this one on first.
                    if (continuous) cadence.reset(segStart)
                    // #179's in-situ instrument: the time spent inside the recogniser for this
                    // segment, against the segment's audio, is the RTF a live call actually pays.
                    val liveFeedDecodeMs = java.util.concurrent.atomic.AtomicLong()
                    val liveFeeds = java.util.concurrent.atomic.AtomicInteger()
                    semantic?.reset()
                    while (listening && !commitRequested && !focusPause) {
                        val n = r.read(shortBuf, 0, shortBuf.size)
                        if (n <= 0) {
                            // Nothing came back: the recorder is open but deaf. This is the
                            // bench's witness for "the eye is up and the mic is not".
                            coldMarks.first("read-fail", "stage=read-fail n=$n")
                            continue
                        }
                        // The first samples the microphone actually hands over — the moment the
                        // capture leg can hear, whatever the recogniser is doing.
                        coldMarks.first("audio", "stage=first-audio n=$n peak=${micPeak(shortBuf, n)}")
                        // The eye is earned here: warm recogniser + recording + real samples.
                        if (!eyeShown && readiness.capture(r.recordingState == AudioRecord.RECORDSTATE_RECORDING, n)) {
                            eyeShown = true
                            coldMarks.first("eye", "stage=eye path=on-device")
                            // #28: listener callbacks must land on the main thread (the
                            // documented contract) — the capture loop runs on the executor.
                            main.post { listener?.onState("listening") }
                            main.post { listener?.onLog("// hear → listening") }
                        }
                        if (loopStartedAt == 0L) loopStartedAt = android.os.SystemClock.uptimeMillis()
                        val levelAt = android.os.SystemClock.uptimeMillis()
                        if (levelAt - loopStartedAt <= 4_000L && levelAt - lastLevelAt >= 500L) {
                            lastLevelAt = levelAt
                            coldMarks.first("level${levelAt - loopStartedAt}",
                                "stage=level t=${levelAt - loopStartedAt} peak=${micPeak(shortBuf, n)}")
                        }
                        val frames = FloatArray(n)
                        for (i in 0 until n) frames[i] = shortBuf[i] / 32768f
                        // 0.9.1 FIELD (Pixel 9, speaker at 22/25): the ER soul opens the call
                        // with its own greeting, which plays BEFORE any turn exists — so the
                        // half-duplex gate (turnDone, awaited between turns) has not closed
                        // yet, this loop is live, and it transcribed the being's own greeting
                        // as the caller's first utterance (12:22:28 greet -> 12:22:33 turn).
                        // Glue is presence, not speech from the caller: drop it here, before
                        // the VAD sees it, and keep the tail quiet for the same window the
                        // barge drain already uses (erEchoSkipMs). A caller who talks over
                        // the greeting is ignored for its length — that is the same
                        // half-duplex contract the reply already has, and the greeting is
                        // the being opening the call.
                        if (glueWindow.inWindow(glueSpeaking, android.os.SystemClock.uptimeMillis(), erEchoSkipMs)) {
                            inSpeech = false; silentMs = 0; speechStartAt = 0L
                            preBuf.clear()
                            continue
                        }
                        val spoke = (vad?.isAvailable == true) && vad!!.feed(frames)
                        if (spoke) coldMarks.first("speech", "stage=first-speech")
                        // Pre-roll ONLY the frames BEFORE the VAD fires. If we add the
                        // speech-detected batch here AND again in the seg-accumulator below,
                        // the utterance START is double-counted -> a short word like "Hello"
                        // repeats at the front and whisper-base hallucinates "Hello Hello ... 16x".
                        if (!inSpeech && !spoke) {
                            // roll a pre-roll (recent ~250ms) so we don't clip the utterance start
                            preBuf.add(frames)
                        }
                        // #17: time-slice silence from the ACTUAL frame duration (n / sr),
                        // not a fixed 64ms. A short read (a partial buffer) would make
                        // silence accrue faster than wall-clock and cut the user off
                        // mid-sentence when the pause threshold fired early.
                        // #245: for a beat after an acknowledgement its own sound (and echo) is not
                        // the caller — it may not reset the pause, or the clip would push the
                        // endpoint back. The frames are still kept below.
                        val ackMuted = spoke && Backchannel.vadMuted(android.os.SystemClock.uptimeMillis(), ackLedger)
                        if (spoke && !ackMuted) { inSpeech = true; silentMs = 0; callerVoiceAt = android.os.SystemClock.uptimeMillis() } else if (inSpeech) silentMs += n * 1000 / sr
                        if (inSpeech && speechStartAt == 0L) speechStartAt = android.os.SystemClock.uptimeMillis()
                        // #229 A′: ANY VAD-speech frame after a PROVISIONAL snapshot discards it
                        // (including inside a backchannel mute window: snapshot validity is about
                        // audio content, not the silence clock). The segment stays open and the
                        // final text must cover the full utterance.
                        if (semantic != null && provisional.onSpeechFrame(spoke, segId))
                            VoxLog.d("event=endpoint-provisional action=discard reason=resumed-speech seg=$segId")
                        if (inSpeech) {
                            if (seg.isEmpty() && preBuf.size > 0) preBuf.drainInto(seg)
                            for (f in frames) seg.add(f)
                            if (spoke) { speechSamples += n; lastSpeechEnd = seg.size }
                        }
                        // #229: with the semantic endpointer engaged the end of the turn is a
                        // judgement — a probability from the pause, the words and how long the
                        // hypothesis has held still — plus its ceiling. Only FINAL commits.
                        // It replaces the fixed pause, never the max/hard ceiling below.
                        if (semantic != null) {
                            if (inSpeech) semantic.onSpeech(android.os.SystemClock.uptimeMillis())
                            if (inSpeech && !turnInFlight) {
                                val at = android.os.SystemClock.uptimeMillis()
                                when (semantic.verdict(silentMs.toLong(), at)) {
                                    SemanticEndpoint.Verdict.FINAL -> {
                                        VoxLog.d("event=endpoint-semantic verdict=final eagerness=${semantic.eagerness.key} " +
                                            "ceiling=${silentMs >= semantic.eagerness.ceilingMs} " +
                                            "silenceMs=$silentMs stableMs=${semantic.stableMs(at)} " +
                                            "elapsedMs=${EndpointRule.utteranceMs(at, speechStartAt)} " +
                                            "text=${if (logTranscripts()) semantic.text().take(60) else "<hidden>"}")
                                        break
                                    }
                                    SemanticEndpoint.Verdict.PROVISIONAL -> {
                                        // A′: snapshot the segment and start its tail decode on a
                                        // copy (never on the live stream). Only the first one per
                                        // segment starts a decode; resumed speech discards it.
                                        if (!ProvisionalEndpoint.withinCopyBudget(seg.size, sr)) {
                                            // Bound: long segments skip the full-copy decode and
                                            // use the ordinary live finish, so it cannot starve
                                            // partials or delay long turns (device RTF pending).
                                            if (!provisionalBudgetLogged) {
                                                provisionalBudgetLogged = true
                                                VoxLog.d("event=endpoint-provisional action=skip seg=$segId reason=copy-budget audioMs=${seg.size * 1000L / sr}")
                                            }
                                        } else {
                                            val snap = provisional.onProvisional(
                                                segId, seg.size, semantic.text(), silentMs.toLong(), semantic.stableMs(at))
                                            if (snap != null) {
                                                if (!provisional.beginCopyDecode(segId)) {
                                                    // One full-copy decode in flight at a time:
                                                    // repeated snapshots after resumed speech must
                                                    // not queue work that starves the live stream.
                                                    provisional.discard(segId)
                                                    VoxLog.w("event=endpoint-provisional action=skip seg=$segId reason=decode-busy")
                                                } else {
                                                    val copy = seg.subList(0, snap.audioEndSample).toFloatArray()
                                                    VoxLog.d("event=endpoint-provisional action=snapshot seg=$segId audioEndSample=${snap.audioEndSample} silenceMs=${snap.silenceMs} stableMs=${snap.stableMs} textChars=${snap.text.length}")
                                                    val submitted = execSubmit {
                                                        try {
                                                            val t0 = android.os.SystemClock.uptimeMillis()
                                                            val decoded = try {
                                                                stt?.transcribeWhole(copy, sr)?.trim()
                                                            } catch (e: Throwable) {
                                                                VoxLog.e("transcribe:" + " " + e.message); null
                                                            }
                                                            val took = android.os.SystemClock.uptimeMillis() - t0
                                                            val accepted = provisional.onDecoded(
                                                                snap.segId, snap.audioEndSample, decoded, took)
                                                            VoxLog.d("event=stt-provisional seg=${snap.segId} accepted=$accepted decodeMs=$took textChars=${decoded?.length ?: 0}")
                                                        } finally {
                                                            provisional.endCopyDecode()
                                                        }
                                                    }
                                                    if (!submitted) {
                                                        provisional.discard(segId)
                                                        provisional.endCopyDecode()
                                                        VoxLog.w("event=endpoint-provisional action=skip seg=$segId reason=executor-stopped")
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    SemanticEndpoint.Verdict.CONTINUE -> {}
                                }
                            }
                        } else if (inSpeech && silentMs > silenceMs) break      // pause -> utterance complete
                        if (ackRate != Backchannel.Rate.OFF && inSpeech) {
                            val at = android.os.SystemClock.uptimeMillis()
                            val hyp = latestPartial.get()?.takeIf { it.segId == segId }?.text.orEmpty()
                            val moment = Backchannel.Moment(at, speechStartAt, silentMs.toLong(), silenceMs.toLong(),
                                hyp, semantic?.verdict(silentMs.toLong(), at), speaking || glueSpeaking || turnInFlight,
                                locale = AppLocale.current(context))
                            if (Backchannel.tryFire(moment, ackRate, ackLedger)) {
                                val clip = ErClips.clipFor("warm", ackRotate++)
                                val played = ErClips.play(context, clip)
                                VoxLog.d(Backchannel.fireLog(played, clip, ackRate.key,
                                    at - speechStartAt, silentMs.toLong(), ackLedger.recent(at)))
                            }
                        }
                        // B2 (revised): the old maxMs break chopped a long continuous
                        // utterance mid-sentence ("The app is." + a "That" fragment).
                        // EndpointRule never chops a still-talking speaker: past maxMs
                        // it stops only on a real pause (>100ms); the absolute ceiling
                        // is opt-in (vad_max_hard_ms, default 0 = disabled). The caller's
                        // 800ms pause rule owns normal turn ends. The partial early-start
                        // worker keeps running inside an extended segment (a 6 s tail
                        // snapshot past 8 s — a trigger only; the text is the whole segment).
                        // 0.9.1: from the speech onset, not the mic open (EndpointRule.utteranceMs).
                        val elapsedMs = EndpointRule.utteranceMs(android.os.SystemClock.uptimeMillis(), speechStartAt)
                        if (EndpointRule.shouldStop(elapsedMs, silentMs.toLong(), maxMs.toLong(), hardMs)) break
                        if (inSpeech && elapsedMs >= maxMs && !extendedLogged) {
                            extendedLogged = true
                            VoxLog.d("event=endpoint-extended ms=$elapsedMs")
                        }
                        // #38 partial STT: on a SEPARATE worker (never block capture),
                        // snapshot + transcribe; END the capture EARLY on a stable partial
                        // that reads as a finished thought after a genuine pause
                        // (VoiceLoopState.mayStart / EarlyStartRule). The partial is a
                        // TRIGGER: the turn text is the whole segment's transcription,
                        // or this partial only when it covered the whole utterance.
                        if (partialEnabled && inSpeech && !turnInFlight && !focusPause &&
                            cadence.due(android.os.SystemClock.uptimeMillis()) &&
                            seg.size >= (sr * minSpeechMs / 1000)) {
                            if (!partialRunning) {
                                partialRunning = true
                                val snapStart = if (live != null) liveFed else EarlyStartRule.snapshotStart(seg.size, sr)
                                val snapEnd = seg.size
                                val snap = seg.subList(snapStart, snapEnd).toFloatArray()
                                if (live != null) liveFed = snapEnd   // handed over: never fed again
                                val now = android.os.SystemClock.uptimeMillis()
                                val sm = silentMs.toLong()   // immutable snapshot: don't read the mutable silentMs in the lambda
                                // H3: guard the partial-STT submit (from the capture thread — it
                                // had NO guard before). On rejection, reset partialRunning so it
                                // isn't stuck true (which would wedge stop()'s bounded drain and
                                // block every future partial in the session).
                                if (!execSubmit partial@{
                                    try {
                                        val decodeAt = android.os.SystemClock.uptimeMillis()
                                        val t = runCatching { if (live != null) live.feedLive(segId, snap, sr) else stt?.transcribe(snap, sr) }.getOrNull()
                                        if (live != null) {
                                            liveFeedDecodeMs.addAndGet(android.os.SystemClock.uptimeMillis() - decodeAt)
                                            liveFeeds.incrementAndGet()
                                        }
                                        if (t.isNullOrBlank()) return@partial
                                        // The first hypothesis the recogniser produced for this
                                        // call: the bench's proof that audio was heard end to end.
                                        coldMarks.first("partial", "stage=first-partial text=${if (logTranscripts()) t.take(120) else "<hidden>"}")
                                        // A live partial covers the utterance from its first sample.
                                        val hypStart = if (live != null) 0 else snapStart
                                        if (segCounter == segId) latestPartial.set(PartialHyp(segId, t, hypStart, snapEnd))
                                        // #229: the endpointer's stability clock runs on the live
                                        // hypothesis, so it must see every tick that changed it.
                                        if (live != null) semantic?.onPartial(t, android.os.SystemClock.uptimeMillis())
                                        // #229: when semantic endpointing is on it owns the end
                                        // of the segment — the legacy partial trigger must not
                                        // close it before FINAL/ceiling (and before a PROVISIONAL
                                        // snapshot can be discarded by resumed speech).
                                        if (semantic == null && voiceState.mayStart(t, sm, now)) {
                                            main.post {
                                                if (!turnInFlight && !commitRequested && segCounter == segId) {
                                                    listener?.onLog(if (logTranscripts()) "// partial → ${t.take(120)}" else "// (partial)")
                                                    earlyCommitSeg = segId
                                                    commitRequested = true   // drain the loop; the turn runs below
                                                }
                                            }
                                        }
                                    } finally { partialRunning = false }
                                }) { partialRunning = false }   // H3: submit rejected (teardown race) — undo the flag set above
                            }
                        }
                    }
                    // C3: a focus loss that lands mid-capture closes the mic NOW (no
                    // transcribe delay) and parks the loop at the pause guard above.
                    if (focusPause) {
                        provisional.discard(segId)
                        stopRecorder("focus-loss")
                        continue
                    }
                    // B1 single-capture: r STAYS recording through the transcribe + the
                    // turn gate so its VOICE_COMMUNICATION AEC/NS session is the echo
                    // reference while the reply plays (no second recorders). Frames
                    // buffered while r was unread are flushed (not barge-checked) at the
                    // drain start below — the tail of the user's own utterance must never
                    // re-trigger the barge gate.
                    // Fix 1: the turn text is ALWAYS a transcription of the whole segment
                    // (windowed past the recognizer's window — transcribeWhole). The
                    // newest partial stands in for it only when it was decoded from the
                    // segment's first sample and no speech arrived after its snapshot:
                    // then it IS the whole utterance, and reusing it is the latency win.
                    val early = earlyCommitSeg == segId
                    // EchoTailRule: the mic reopened live (no deaf cooldown), so the reply's own
                    // tail can land in the first segment. Short speech that ended inside the guard
                    // is that tail — drop it before any transcription. Anything longer, or later,
                    // is the caller answering straight away, and keeps every syllable.
                    val speechEndAt = android.os.SystemClock.uptimeMillis() - (seg.size - lastSpeechEnd) * 1000L / sr
                    val guardUntil = echoGuardUntil
                    echoGuardUntil = 0L   // one guarded segment per reply
                    if (seeded == null && inSpeech && EchoTailRule.isEchoTail(speechEndAt, speechSamples * 1000L / sr, guardUntil)) {
                        VoxLog.d("event=echo-tail-drop speechMs=${speechSamples * 1000L / sr} endedMsAfterGuard=${speechEndAt - guardUntil}")
                        provisional.discard(segId)
                        continue
                    }
                    val speechOk = inSpeech && seg.size >= (sr * minSpeechMs / 1000)
                    val partial = latestPartial.get()?.takeIf { it.segId == segId }
                    val reused = speechOk && partial != null &&
                        EarlyStartRule.mayReusePartial(partial.start, partial.end, lastSpeechEnd)
                    // #229 A′: a snapshot that survived (no speech after its audio end) is
                    // consumed here on FINAL/ceiling/max-hard break. If its copy decode finished,
                    // use it; otherwise fall through to the ordinary full-segment decode.
                    val provisionalText = if (semantic != null)
                        provisional.resolveFinalFor(segId, lastSpeechEnd, 2_000L)?.takeIf { it.isNotBlank() }
                    else null
                    val provisionalMs = if (provisionalText != null) provisional.decodeMs(segId) else -1L
                    var finishAt = 0L
                    // Phase 1: the recogniser's OWN time for this segment — feeds that ran
                    // during speech plus the tail decode here. The `stt=` field above can never
                    // say this (it is `now - segStart`, and an idle segment reports its idle time).
                    var decodeMs = -1L
                    val text = when {
                        !speechOk -> null
                        provisionalText != null -> { decodeMs = provisionalMs; provisionalText }
                        reused -> { decodeMs = liveFeedDecodeMs.get(); partial!!.text }
                        live != null -> {
                            finishAt = android.os.SystemClock.uptimeMillis()
                            val d0 = finishAt
                            finishLive(live, segId, seg, liveFed, sr).also {
                                decodeMs = (android.os.SystemClock.uptimeMillis() - d0) + liveFeedDecodeMs.get()
                            }
                        }
                        else -> {
                            val d0 = android.os.SystemClock.uptimeMillis()
                            try { stt?.transcribeWhole(seg.toFloatArray(), sr) } catch (e: Throwable) { VoxLog.e("transcribe: ${e.message}"); null }
                                .also { decodeMs = android.os.SystemClock.uptimeMillis() - d0 }
                        }
                    }
                    if (semantic != null && speechOk)
                        VoxLog.d("event=stt-provisional-result seg=$segId used=${provisionalText != null} " +
                            "decodeMs=$provisionalMs")
                    if (text != null) {
                        LatencyStats.pushStt(android.os.SystemClock.uptimeMillis() - segStart)   // #40 speech->text
                        // The turn this segment is about to start is measured from the end of
                        // speech. Handed over here, consumed once in runStreamedTurn.
                        pendingSpeechEndAt = speechEndAt
                        lastSpeechEndAt = speechEndAt
                        pendingSttDecodeMs = decodeMs
                    }
                    // #179: the RTF a live call actually pays. feedDecodeMs is the recogniser's
                    // own time for this segment's audio (the partial worker's feeds, summed on
                    // the capture thread's clock); finishMs is the one-off tail after the pause.
                    // #235's proof is here too: feeds × the cadence is the whole utterance, so
                    // audioMs is decoded once — the ratio does not grow with the turn's length.
                    if (live != null && speechOk) {
                        val audioMs = (seg.size * 1000L / sr).coerceAtLeast(1L)
                        val feedMs = liveFeedDecodeMs.get()
                        val tailMs = if (finishAt > 0L) android.os.SystemClock.uptimeMillis() - finishAt else 0L
                        VoxLog.d("event=stt-rtf seg=$segId audioMs=$audioMs feedDecodeMs=$feedMs finishMs=$tailMs " +
                            "rtf=${VoxLog.num(feedMs.toFloat() / audioMs)} feeds=${liveFeeds.get()} " +
                            "cadenceMs=${ContinuousCapture.cadenceMs(continuous)} reused=$reused")
                    }
                    val t = (text ?: "").trim()
                    val speechMs = speechSamples * 1000L / sr
                    val clipMs = seg.size * 1000L / sr
                    VoxLog.d("realtime: speech=$inSpeech ms=$clipMs speechMs=$speechMs early=$early stt=${if (reused) "partial" else "whole"} text=${if (logTranscripts()) t.take(120) else "<hidden>"}")
                    // Noise / no-speech / non-speech + Whisper's hallucinations: stop r (it
                    // must be stopped before the next startRecording) and keep listening.
                    // 0.6.8 (the car-run field bug) stripped bracketed tags ("(buzzing)",
                    // "[inaudible]") anywhere; TranscriptValidator keeps that and adds the
                    // speech-evidence rules (implausible words/sec, runaway repetition,
                    // the non-speech phrase list on low-speech clips, min speech ratio).
                    val verdict = if (t.isEmpty()) TranscriptValidator.Verdict.Reject("empty")
                        else TranscriptValidator.validate(t, speechMs, clipMs)
                    val cleaned = (verdict as? TranscriptValidator.Verdict.Accept)?.text.orEmpty()
                    if (verdict is TranscriptValidator.Verdict.Reject && t.isNotEmpty())
                        VoxLog.d("event=stt-reject reason=${verdict.reason} speechMs=$speechMs clipMs=$clipMs text=${if (logTranscripts()) t.take(80) else "<hidden>"}")
                    if (verdict is TranscriptValidator.Verdict.Accept && verdict.collapsed)
                        VoxLog.d("event=stt-collapse reason=repetition text=${if (logTranscripts()) cleaned.take(80) else "<hidden>"}")
                    if (focusPause || cleaned.isBlank()) {
                        VoxLog.dd("realtime: noise-refuse raw=${if (logTranscripts()) t.take(60) else "<hidden>"}")
                        provisional.discard(segId)
                        // #228: with continuous capture the recorder never stops between turns
                        // — re-opening it is exactly the seam the switch removes.
                        if (!continuous) stopRecorder("turn-end")
                        continue
                    }
                    // The wait card is answered on the same mic as an approval, but it is
                    // not a consent request: a non-answer is the caller's next turn.
                    if (waitPromptPending()) {
                        val consumed = waitUtterance(cleaned)
                        VoxLog.d("event=wait-prompt-voice capture=segment consumed=$consumed " +
                            "text=${if (logTranscripts()) cleaned.take(80) else "<hidden>"}")
                        provisional.discard(segId)
                        if (!continuous) stopRecorder("turn-end")
                        continue
                    }
                    // #282: a phrase heard while a request is up answers the request; it
                    // is never a new turn (and never a barge against the waiting run).
                    if (approvalPending()) {
                        val matched = approvalVoice(cleaned)
                        VoxLog.d("event=approval-voice capture=segment matched=$matched " +
                            "text=${if (logTranscripts()) cleaned.take(80) else "<hidden>"}")
                        provisional.discard(segId)
                        if (!continuous) stopRecorder("turn-end")
                        continue
                    }
                    // #242: a segment opened by a barge carries the interrupting words. With
                    // turn-taking on, what they ARE decides what happens: a listening sound
                    // continues the cut reply, a word or two stops and listens (no turn), a
                    // sentence is a new turn. Without it every carry is a turn, as before.
                    if (seeded != null && AlphaGate.allows(context, AlphaGate.FeatureSet.PRESENCE)) {
                        val kind = Overlap.classify(cleaned, AppLocale.current(context))
                        val nowAt = android.os.SystemClock.uptimeMillis()
                        val proceed = when (kind) {
                            Overlap.Kind.NEW_TURN -> true
                            Overlap.Kind.BACKCHANNEL -> resumeSlot.continueAfterBackchannel(nowAt)
                            Overlap.Kind.BARGE -> false
                        }
                        VoxLog.d("event=overlap class=${kind.name.lowercase()} words=${Overlap.words(cleaned)} " +
                            "turn=$proceed resumable=${resumeSlot.has(nowAt)} " +
                            "text=${if (logTranscripts()) cleaned.take(60) else "<hidden>"}")
                        if (!proceed) {
                            main.post {
                                listener?.onState("listening")
                                listener?.onLog(if (kind == Overlap.Kind.BARGE) "// you cut in — listening" else "// (listening)")
                            }
                            provisional.discard(segId)
                            if (!continuous) stopRecorder("turn-end")
                            continue
                        }
                    }
                    // #229: only FINAL/ceiling commits, once per segId (a provisional snapshot
                    // never reaches the mind). The guard also pins exactly-one-commit by id.
                    val commit = provisional.commit(segId, cleaned)
                    if (commit == null) {
                        VoxLog.w("event=endpoint-commit skip reason=duplicate seg=$segId")
                        provisional.discard(segId)
                        if (!continuous) stopRecorder("turn-end")
                        continue
                    }
                    VoxLog.d("event=endpoint-commit seg=$segId chars=${cleaned.length} source=${if (provisionalText != null) "provisional" else if (reused) "partial" else "whole"}")
                    // HARD SPEAK-GATE: block until the reply AND its speech finish.
                    turnDone = java.util.concurrent.CountDownLatch(1)
                    val latch = turnDone
                    turnGen++
                    // ER Phase 5: a fresh mind turn starts with an empty barge
                    // capture — only the INTERRUPTING speech may fill it.
                    synchronized(erBargeSeg) { erBargeSeg.clear() }
                    turnUtterance = cleaned
                    turnAudio = if (inSpeech) seg.toFloatArray() else null   // the soul's ears (ER)
                    val myGen = turnGen
                    val bargeRmsMin = micFloat("barge_rms_min", 0.10f)
                    // 0.6.2 echo guard: read the user-facing slider once per turn.
                    erEchoSkipMs = micFloat("er_echo_skip_ms", 700f).toLong()
                    val bargeGraceMs = micInt("barge_grace_ms", BargeGate.DEFAULT_GRACE_MS).toLong()
                    val levelOnlyMs = micInt("barge_level_only_ms", BargeGate.DEFAULT_LEVEL_ONLY_MS.toInt()).toLong()
                    val vadAvailable = (vad?.isAvailable == true)
                    VoxLog.d("event=barge-watch mode=single-capture vad=${if (vadAvailable) "on" else "off"} rmsMin=${VoxLog.num(bargeRmsMin)} gen=$myGen")
                    // Fix 4: show what Hermes is about to be sent, before the reply exists.
                    main.post { listener?.onHeard(cleaned) }
                    main.post { runStreamedTurn(cleaned, myGen, fromVoice = true) }
                    // Single-capture barge drain. While the gate is locked we keep r
                    // recording and read frames here — compute RMS, feed the SHARED VAD,
                    // and route a barge check when `speaking` (playback mode) or
                    // `turnInFlight && !speaking` (generation mode). Frames are not
                    // appended to seg — but #12: every read also feeds bargeCarry (a 2 s
                    // history + the speech onset), and once a barge fires every later
                    // read is KEPT, so the interrupting words seed the next segment
                    // instead of vanishing. A barge decision posts bargeIn() on main,
                    // which releases the latch -> this drain exits. The reads pace at
                    // real-time (blocking), so the drain never lags the mic into a buffer
                    // flood; the latch is observed between reads (<= one read after the
                    // gate opens). The TURN_GATE_TIMEOUT_MS ceiling + the no-gate-release
                    // log are unchanged. VAD reset at gate close keeps barge-window state
                    // out of next-turn segmentation. The bargeInEnabled=false path still
                    // drains r (a recording mic that is never read floods its buffer).
                    val gateClosedAt = android.os.SystemClock.uptimeMillis()
                    lastActivityAt = gateClosedAt   // T2: this turn's activity clock starts at its gate close
                    var gateReleased = false
                    // #42: THE production barge/carry audio path — RMS, BargeGate's leaky
                    // sustains + decision, and BargeCarry's history/onset/fire. Extracted
                    // so a synthetic 16 kHz signal can be pushed through this exact code
                    // off-device (BargeAudioPathTest), with no mic, VAD or wall clock.
                    val bargeAudio = BargeAudioPath(sr, bargeRmsMin, vadAvailable, levelOnlyMs, bargeCarry, echo = echoFloor)
                    // Second accumulator (0.4.0.2 level-only escape): net time the RMS held
                    // above the RAISED bar (floor * LEVEL_ONLY_BOOST), its own bar, tracked
                    // with the same readAt clock discipline + the same O(1) float math as
                    // sustainedMs. A sub-bar read (that could still keep the VAD sustain
                    // alive) leaks THIS accumulator alone.
                    // 0.4.0.3: BOTH accumulators are LEAKY (BargeGate.accumulate) instead of
                    // reset-to-0. The 0.4.0.1/0.4.0.2 field log proved reset-to-0 unreachable
                    // at this 64ms read granularity: all 15 near-miss lines report sustainedMs
                    // as 0 or exactly 64, never 128, so the strict form never compounded past
                    // one frame and the escape's 400ms/7-frame requirement was arithmetically
                    // dead. Leaking makes the discriminator DUTY CYCLE at the bar (break-even
                    // 0.6) instead of perfect contiguity.
                    var sawPlayback = false
                    var playbackSince = 0L
                    // T1 probe state (dd-only, per turn, no allocation): lastReadAtMs is the
                    // wall-clock of the last successful drain read (CAUSE A mic-gap); peakRms
                    // is the peak level of the current near-floor run (>=0.7x floor) for the
                    // near-miss calibration; nearMissLoggedAtMs rate-limits event=barge-nearmiss
                    // to one per 2s; skipStateSinceMs + skipStateLogged catch the CAUSE B
                    // `!spk && !turnInFlight` skip state held >3s (a reply tail playing with the
                    // speaking flag already false = the deaf window) — once per turn.
                    var lastReadAtMs = 0L
                    // 0.9.1: per-second duty-cycle witness (event=barge-stat) for every
                    // checked PLAYBACK read — the near-miss probe prints only a run's
                    // first read, which cannot show the duty cycle the gate decides on.
                    val bargeStat = BargeStat()
                    var nearMissLoggedAtMs = 0L
                    var skipStateSinceMs = 0L
                    var skipStateLogged = false
                    // Drain the stale buffer (captured while the capture loop closed + the
                    // transcribe ran) WITHOUT checks: the user's own just-sent utterance
                    // must never re-trigger the barge gate as the turn starts. Non-blocking
                    // reads return only what is already buffered, so nothing new is lost.
                    bargeCarry.reset()
                    var flushGuard = 64
                    while (flushGuard-- > 0) {
                        val dn = try { r.read(shortBuf, 0, shortBuf.size, AudioRecord.READ_NON_BLOCKING) } catch (_: Throwable) { 0 }
                        if (dn <= 0) break
                    }
                    // 0.9.1 TurnGateCeiling: the ceiling counts from the turn's last sign of
                    // life, not from gate close — a long reply is not a wedged gate.
                    var lastAliveAt = gateClosedAt
                    var ceilingHit = false
                    while (listening && !gateReleased) {
                        val tickAt = android.os.SystemClock.uptimeMillis()
                        if (turnInFlight || speaking || sRunning) lastAliveAt = tickAt
                        if (TurnGateCeiling.expired(tickAt, gateClosedAt, lastAliveAt)) { ceilingHit = true; break }
                        if (latch.count == 0L) { gateReleased = true; break }   // gate open -> stop draining
                        val n = try { r.read(shortBuf, 0, shortBuf.size) } catch (_: Throwable) { 0 }
                        if (n <= 0) {
                            // No frames yet: bounded poll so a release is still observed
                            // (also the timeout ceiling's tick). Reads above pace the mic.
                            val opened = try { latch.await(40L, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (_: Throwable) { false }
                            if (opened) { gateReleased = true; break }
                            continue
                        }
                        val readAt = android.os.SystemClock.uptimeMillis()
                        lastActivityAt = readAt   // T2: a drain read is genuine turn activity
                        if (lastReadAtMs != 0L && bargeInEnabled && !bargeAudio.fired) {
                            val readGap = readAt - lastReadAtMs
                            // T1 CAUSE A probe: a >500ms gap between read RETURNS means the mic
                            // drain was starved (synth/write burst) so barge detection couldn't run.
                            if (readGap > BARGE_READ_GAP_MS)
                                VoxLog.dd("event=barge-gap gen=$myGen lastReadMs=$readGap speaking=$speaking")
                        }
                        lastReadAtMs = readAt
                        val spk = speaking
                        if (spk) { if (!sawPlayback) { sawPlayback = true; playbackSince = readAt } }
                        else sawPlayback = false
                        if (!bargeInEnabled) continue                          // drain-only (no buffer flood)
                        val frames = FloatArray(n)
                        for (i in 0 until n) frames[i] = shortBuf[i] / 32768f
                        if (bargeAudio.fired) {
                            // #12: the barge already fired — keep every word the user is
                            // still saying; it becomes the next turn (BargeCarry).
                            bargeAudio.keep(frames)
                            continue
                        }
                        // Playback grace: skip checks for barge_grace_ms after `speaking`
                        // became true so the TTS onset is never mistaken for the user
                        // (generation mode is exempt — nothing plays yet).
                        val inGrace = spk && (readAt - playbackSince) < bargeGraceMs
                        val stateSkip = !spk && !turnInFlight
                        // T1 CAUSE B probe: the `!spk && !turnInFlight` skip state. It is only
                        // ever legitimately brief (the turn-arm race / a settle-to-next-chunk
                        // seam); held >3s inside a locked gate means the reply is still playing
                        // (or wedged) with the speaking flag false — the drain is deaf and the
                        // user's barge is being swallowed. Log once per turn, dd-only. (the
                        // speaking flag is false by definition here — the flag lying low during a
                        // live tail is exactly the edge case this measures.)
                        if (stateSkip) {
                            if (skipStateSinceMs == 0L) skipStateSinceMs = readAt
                            if (!skipStateLogged && readAt - skipStateSinceMs > BARGE_SKIP_STATE_MS) {
                                skipStateLogged = true
                                VoxLog.dd("event=barge-skipcheck gen=$myGen why=state")
                            }
                        } else skipStateSinceMs = 0L
                        // 0.9.1: the reply's level at the playback head — the echo reference.
                        // Only the on-device voice has one; System TTS keeps the fixed floor.
                        val ref = if (spk) (tts as? SherpaTts)?.playbackRms() else null
                        // TurnWait: a wait line plays in GENERATION mode (nothing else does with
                        // Presence off), where no echo reference exists — its own sound must not
                        // read as the caller and cancel the turn it is waiting on.
                        val waitLine = !spk && ((glueSpeaking && glueSource == SOURCE_WAIT) || readAt < waitLineTailUntil)
                        if (inGrace || stateSkip || waitLine) {
                            bargeAudio.hold(frames, ref)   // reset sustains, history only (pre-roll)
                            bargeStat.reset()
                            continue
                        }
                        val vadSpeech = vadAvailable && (vad?.feed(frames) == true)
                        if (vadSpeech) callerVoiceAt = readAt
                        // The wait card uses the SAME segmented capture and recogniser as an
                        // approval, but its answers are KEEP/STOP and nothing it hears can
                        // authorise an action.
                        if (waitPromptPending()) {
                            captureApproval(frames, sr, vadSpeech, readAt)
                            bargeStat.reset()
                            continue
                        }
                        // #282: while an approval is up, the mic answers THAT — it must
                        // not barge-cancel the run that is waiting for the answer. The
                        // same frames, VAD and recogniser as the ordinary loop; only the
                        // decision is different.
                        if (approvalPending()) {
                            captureApproval(frames, sr, vadSpeech, readAt)
                            bargeStat.reset()
                            continue
                        }
                        // ER Phase 5: capture the interrupting speech while it plays —
                        // the two-stage design reads the utterance BEFORE deciding
                        // whether the mind cancels. During GENERATION (turnInFlight &&
                        // !speaking) the interrupted speech accumulates into erBargeSeg;
                        // a post-barge transcribe classifies it (the barge decision
                        // itself already fired on the level/VAD gate below).
                        // 0.6.2 echo fix: NOT while the soul's own filler is playing —
                        // speaker leak into the mic is the one input we know is not the
                        // user (AEC reduces but does not prove it). Skipping these frames
                        // keeps erBargeSeg honest: only user speech (or true silence)
                        // accumulates. erEchoSkipMs is a user-facing guard slider (0=off).
                        if (!spk && turnInFlight && !glueSpeaking &&
                            (erEchoSkipMs <= 0L || readAt - erEchoSkipSinceMs > erEchoSkipMs)) {
                            for (f in frames) erBargeSeg.add(f)
                        }
                        // #42: RMS + leaky sustains + the double-gate decision + the carry
                        // (history/onset/fire) live in the production BargeAudioPath; the
                        // deterministic test drives this same call with a synthetic signal.
                        val bf = bargeAudio.process(frames, vadSpeech, readAt, ref)
                        if (spk) {
                            bargeStat.add(bf.level, bargeAudio.floor, bargeAudio.levelFloor, vadSpeech, readAt, ref ?: 0f)?.let {
                                // d(), not dd(): this line exists to be read in an
                                // EXPORTED log. dd() reaches the file only with the
                                // debug-file toggle on — the 0.6.4 field bug (the ER
                                // verdict lines were invisible in the export for
                                // exactly this reason). One line a second is cheap.
                                VoxLog.d("event=barge-stat gen=$myGen ${it.render()} sustainedMs=${bf.sustainedMs} levelSustain=${bf.sustainedLevelMs} echo=${if (echoFloor.calibrated) VoxLog.num(echoFloor.echoLevel, 3) else "-"}")
                            }
                        } else bargeStat.reset()
                        // 0.6.2 echo guard: track glue playback end so the capture skip
                        // window (erEchoSkipMs) starts when the filler's tail is dying.
                        if (glueSpeaking) erEchoSkipSinceMs = readAt
                        if (bf.fired) {
                            VoxLog.d("event=barge-in source=single-capture mode=${if (spk) "playback" else "generation"} rms=${VoxLog.num(bf.level, 3)} vad=$vadSpeech gen=$myGen speaking=$spk")
                            bargeDecisionAt = android.os.SystemClock.uptimeMillis()   // #D1: measure main-queue delay to the gate release
                            main.post { bargeIn() }
                        } else if (spk && bf.nearMiss &&
                            readAt - nearMissLoggedAtMs >= BARGE_NEARMISS_WINDOW_MS) {
                            // T1 CAUSE C probe (decide false): the user is audibly there but the
                            // double gate didn't fire — either level is ABOVE the floor and the
                            // sustain is still accumulating / VAD disagrees (sustainedMs>0), or
                            // level is approaching it (>=0.7x floor) with VAD agreeing.
                            // 0.4.0.3 blind spot closed: levelSustain= is the ESCAPE's own
                            // accumulator (levelBar= its bar), which 0.4.0.2 never printed —
                            // sustainedMs= alone could not show why the escape stayed silent.
                            nearMissLoggedAtMs = readAt
                            VoxLog.dd("event=barge-nearmiss gen=$myGen peakRms=${VoxLog.num(bf.peakRms, 3)} vad=$vadSpeech sustainedMs=${bf.sustainedMs} floor=${VoxLog.num(bargeAudio.floor, 3)} levelSustain=${bf.sustainedLevelMs} levelBar=${VoxLog.num(bargeAudio.levelFloor, 3)} need=$levelOnlyMs")
                        }
                    }
                    val gateLockedNow = android.os.SystemClock.uptimeMillis()
                    // 0.9.1: every ceiling exit is logged — 0.9.0's flat 60 s exit was silent
                    // whenever the drain itself was reading (always), so the field log shows
                    // only the mic reopening mid-reply (event=cue cue=listening).
                    if (ceilingHit)
                        VoxLog.w("event=gate-ceiling gen=$myGen afterClose=${gateLockedNow - gateClosedAt}ms sinceAlive=${gateLockedNow - lastAliveAt}ms speaking=$speaking turnInFlight=$turnInFlight sRunning=$sRunning")
                    if (!gateReleased && gateLockedNow - gateClosedAt >= TURN_GATE_TIMEOUT_MS && gateLockedNow - lastActivityAt > GATE_STALL_IDLE_MS)
                        VoxLog.w("event=gate-timeout await=turn-gate gen=$myGen after=${TURN_GATE_TIMEOUT_MS}ms sinceActivity=${gateLockedNow - lastActivityAt}ms still-locked speaking=$speaking streamed=$streamed sRunning=$sRunning turnInFlight=$turnInFlight")
                    vad?.reset()   // clear barge-window VAD state before the next turn's segmentation
                    // #12 (the vanish): this is where interrupting words used to die — r.stop()
                    // threw away the buffered audio and the 450 ms cooldown below deafened the
                    // mic while the user was mid-sentence. A fired barge whose gate released
                    // (anything but an ER HOLD) now carries its audio into the next segment,
                    // and the recorder keeps running. event=barge-carry is the field witness:
                    // seeded=true + a later realtime: line with speech=true proves the words
                    // survived; seeded=false names why they were (deliberately) not a turn.
                    if (bargeCarry.fired) {
                        val held = erHoldReleasedGen == myGen
                        val carriedMs = bargeCarry.carriedMs
                        val leadMs = bargeCarry.leadMs
                        if (BargeCarry.shouldSeed(true, gateReleased, held) && listening) {
                            seed = bargeCarry.take()
                            VoxLog.d("event=barge-carry gen=$myGen seeded=true ms=$carriedMs leadMs=$leadMs")
                        } else {
                            bargeCarry.reset()
                            VoxLog.d("event=barge-carry gen=$myGen seeded=false reason=${if (held) "hold" else if (!listening) "stopped" else "gate-timeout"} ms=$carriedMs")
                        }
                    }
                    if (seed == null) {
                        // No deaf cooldown (EchoTailRule): the recorder keeps running so a caller
                        // who answers straight away keeps their first syllables; the reply's echo
                        // tail is judged on the next segment instead.
                        echoGuardUntil = android.os.SystemClock.uptimeMillis() + EchoTailRule.GUARD_MS
                    }
                }
                loopActive = false
                // #19: the natural loop exit never runs stop() (the caller's terminal
                // path), so release the native AudioRecord here — otherwise the next
                // start() overwrites `record` and leaks one audio session per listen.
                stopRecorder("loop-end")
                try { r.release() } catch (_: Throwable) {}
                VoxLog.d("event=capture-mic action=close ${micSession.summary()}")
                record = null
                main.post { listener?.onState("idle") }
            }) return false   // 0.5.0.1 / H3: executor stopped/shutdown (or the submit raced teardown) — don't open the mic
            true
        } catch (e: Throwable) {
            VoxLog.e("offline listen: ${e.message}")
            return listen()   // degrade to platform STT
        }
    }

    fun stop(signal: SampleStore.StopSignal) {
        listening = false
        recognizer?.destroy(); recognizer = null
        // #282: a hanging-up call withdraws any open approval — never answer a request
        // the user can no longer see. The gate's latch still refuses a late tap.
        // A held card is withdrawn too: "held" means the TURN ended, not the call.
        heldApprovalRuns.clear()
        closeApprovals("call-ended")
        resetApprovalCapture()
        // ER Phase 4: controller teardown kills the presence loop first — its
        // handler callbacks must never outlive the executor they feed.
        erActive = false; erPresence.stop("call-end")
        soulGreeted = false   // 0.8/M3c: the next call opens with a greeting too
        pendingTurn.clear()   // F3: a hangup is not a reason to answer queued words after it
        // 0.8/M1: the session's final ER numbers (the periodic emit covers the live
        // case; this one guarantees a hangup always closes the measurement out).
        if (presenceActive) VoxLog.er(ErTelemetry.line())
        // #D1: endCall uses the SAME single silence path as barge/hush — stopTts
        // (closes the SherpaTts fence -> streamChunk returns false -> no track
        // resurrection), close the streaming worker, cancel the SSE stream, then
        // release the turn gate, all synchronously on this thread.
        // 0.9.0 FIELD: the gate release alone does NOT stop the poll loop. Barge-in
        // sets genCancelled before silencing; stop() did not, so a hang-up mid-turn
        // left the poller asking the gateway for a stream the app had just cancelled.
        // It answered "no such stream" ~1,900 times a second until the 200-error cap
        // aborted the turn and reported it as `err=timeout` — a deliberate hang-up
        // logged as a failure, 200 lines at a time (field log 2026-10-20,
        // 00:16:39 and 00:23:06). Same flag as the barge path, same effect: the loop
        // sees it at the top of its next iteration and retires.
        genCancelled = true
        silenceAll("stop")
        // #8: wait (bounded) for the capture loop + partial worker to exit their
        // native calls (vad.feed / stt.transcribe / record.read) before releasing
        // the native handles -> no use-after-free on a background/teardown race.
        val drainStart = android.os.SystemClock.uptimeMillis()
        var waited = 0L
        while ((loopActive || partialRunning) && waited < 500L) {
            android.os.SystemClock.sleep(20L); waited = android.os.SystemClock.uptimeMillis() - drainStart
        }
        try { record?.stop(); record?.release() } catch (_: Exception) {}
        if (record != null) VoxLog.d("event=capture-mic action=close reason=call-stop session=${record?.audioSessionId}")
        record = null
        try { ns?.release() } catch (_: Exception) {}; ns = null
        ttsHost?.release()   // #373: shuts the engine down and drops it — a released engine is never reused
        stt?.shutdown(); vad?.shutdown()
        // After shutting the legs down the pipeline is no longer warm: reset the ready
        // flags so isWarm() reflects reality (a stale true left transcribe returning null).
        ttsReady = false
        sttReady = false
        readiness.stop()
        voiceState.reset()
        // G0.3 (#596/D54): keep a bounded, local copy of every fifth completed call and the
        // first call after an install/upgrade — stamped build/gate/turns/outcome, never
        // uploaded. MainActivity tells us explicitly whether this stop ENDED the call or a
        // route rebuild REPLACED this line while the call stayed live; a genuine end writes
        // synchronously (no deferral window a process death could lose), while REPLACED
        // carries the snapshot forward and writes nothing mid-call.
        resolveSampleOnStop(signal)
        stopped = true   // 0.5.0.1: terminal — fence every submit BEFORE shutdown
        // #19: a stopped controller is terminal — shut the executor down
        // (bounded/graceful) so its threads aren't leaked. Reuse-after-stop is
        // forbidden: the activity nulls its reference so a dead executor is never
        // re-armed.
        exec.shutdown()
    }

    /** Idempotent re-init: for each leg whose ready flag is false, re-call its init so
     *  start() can warm the pipeline again after a stop(). Guarded so overlapping
     *  start() calls never double-init a leg. */
    private fun ensureWarm() {
        if (initializing) return
        initializing = true
        try {
            // #373: the host re-acquires (or re-inits) the voice leg itself, applying the
            // policy — a missing model or a dead engine becomes the system voice, never a
            // silent leg.
            ttsHost?.ensure()
            val s = stt; if (s != null && !sttReady) s.init { onSttReady(it) }
            val v = vad; if (v != null && !v.isAvailable) v.init {}
        } finally { initializing = false }
    }

    /** A text turn (the Send path / the text fallback). [pasted] is a clipboard turn:
     *  the text goes to the entity exactly as typed; a paste is never a command and its
     *  body is never logged. */
    fun sendText(text: String, pasted: Boolean = false) {
        if (text.isBlank()) return
        stopTts()
        // #240: a typed turn is a NEW reply, so it takes a new id. Reusing the live
        // turnGen ended the previous voice reply under the same id, and the ledger
        // (correctly) refuses to reopen an ended id — the typed turn would go silent.
        turnGen++
        runStreamedTurn(text, turnGen, pasted = pasted)
    }

    // ---- #282: approvals -----------------------------------------------------

    /** Touch: answer the approval currently on screen. A duplicate tap (or a choice the
     *  gateway did not offer) is a local no-op and never a second POST. */
    fun answerApproval(choice: String) {
        val request = approvalGate.current() ?: return
        if (approvalRefusedWhileLocked(request, choice, "touch")) return
        val answer = approvalGate.answer(request.key(), choice, "touch") ?: run {
            VoxLog.d("event=approval ignored reason=duplicate-or-unoffered choice=$choice request=${request.key()}")
            return
        }
        submitApproval(answer)
    }

    /**
     * Voice: interpret [text] while a request is up. True when the utterance was an
     * approval answer (even a duplicate or a locked refusal), so the capture loop must
     * NOT start a turn. "approve" takes the least-privilege yes the gateway offered;
     * "no" is always deny.
     */
    fun approvalVoice(text: String): Boolean {
        // The wait card is answered by the SAME recogniser and allowlist shape, but its
        // two answers are keep/stop and nothing it hears authorises an action.
        if (waitPromptPending()) return waitUtterance(text)
        val request = approvalGate.current() ?: return false
        val choice = ApprovalVoice.resolve(text, request.choices, AppLocale.current(context)) ?: run {
            if (text.isNotBlank()) approvalNoAnswer(request)
            return false
        }
        if (approvalRefusedWhileLocked(request, choice, "voice")) return true
        val answer = approvalGate.answer(request.key(), choice, "voice") ?: return true
        submitApproval(answer)
        return true
    }

    /**
     * 0.11 locked-phone rule: a yes needs an unlocked phone. A refusal is a local no-op
     * on [approvalGate], so the request stays pending until the phone is unlocked. The
     * card and (during a call) the voice say why in the app's locale.
     */
    private fun approvalRefusedWhileLocked(request: ApprovalRequest, choice: String, source: String): Boolean {
        if (!ApprovalLock.refuses(choice, phoneLocked())) return false
        val key = request.key()
        VoxLog.d(ApprovalLock.logLine(key, source))
        main.post {
            if (approvalGate.current()?.key() != key) return@post
            val message = context.getString(R.string.hv_approval_locked)
            listener?.onApprovalLocked(promptOf(request), message)
            speakGlue(message, critical = true, source = SOURCE_APPROVAL_LOCKED)
        }
        return true
    }

    /** The phone's lock state; a missing keyguard service reads as unlocked. */
    private fun phoneLocked(): Boolean {
        val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            ?: return false
        return keyguard.isKeyguardLocked || keyguard.isDeviceLocked
    }

    /** True while an approval card is up, so the mic answers instead of starting a turn. */
    private fun approvalPending(): Boolean = approvalGate.current() != null

    // ---- The wait prompt (not an approval) ---------------------------------

    /** True while the silent ceiling's question is on screen. */
    private fun waitPromptPending(): Boolean = waitCardUp

    /** Touch: answer the wait card. A duplicate tap is a local no-op. */
    fun answerWaitPrompt(answer: WaitPrompt.Answer) {
        answerWait(answer, "touch")
    }

    /**
     * Records the first answer and dismisses the card. KEEP speaks its own short
     * acknowledgement and grants the one extension; STOP is spoken by the abandonment
     * path, exactly like the other ceilings. Nothing here touches [approvalGate].
     */
    private fun answerWait(answer: WaitPrompt.Answer, source: String) {
        if (!waitCardUp) {
            VoxLog.d("event=wait-prompt ignored reason=no-card answer=${answer.name.lowercase()}")
            return
        }
        // Requirement and safety rule: a wait question never answers over an approval.
        if (approvalPending()) {
            VoxLog.d("event=wait-prompt dismissed reason=approval-owns-screen")
            dismissWaitPrompt(WaitPrompt.Outcome.DISMISSED)
            return
        }
        val now = android.os.SystemClock.uptimeMillis()
        val extensionMs = WaitPrompt.extensionMs(waitHostRemainingMs)
        if (!waitRun.answer(answer, now, extensionMs)) {
            VoxLog.d("event=wait-prompt ignored reason=duplicate answer=${answer.name.lowercase()}")
            return
        }
        waitCardUp = false
        VoxLog.d("event=wait-prompt answer=${answer.name.lowercase()} source=$source " +
            "extensionMs=${if (answer == WaitPrompt.Answer.KEEP) extensionMs else 0L}")
        val card = WaitPromptCard(AppLocale.current(context))
        main.post {
            listener?.onWaitPromptResolved(
                card,
                if (answer == WaitPrompt.Answer.KEEP) WaitPrompt.Outcome.KEEP else WaitPrompt.Outcome.STOP,
            )
            if (answer == WaitPrompt.Answer.KEEP) speakGlue(WaitPrompt.lineKept(AppLocale.current(context)), source = SOURCE_WAIT)
        }
    }

    /** Shows and speaks the question. Main thread only; never over an approval card. */
    private fun showWaitPrompt(gen: Long) {
        if (gen != turnGen || !turnInFlight || genCancelled) {
            waitRun.reset()
            return
        }
        if (approvalPending()) {
            VoxLog.d("event=wait-prompt suppressed reason=approval")
            waitRun.reset()
            return
        }
        if (waitCardUp) return
        waitCardUp = true
        VoxLog.d("event=wait-prompt show gen=$gen windowMs=${WaitPrompt.WINDOW_MS}")
        val locale = AppLocale.current(context)
        listener?.onWaitPrompt(WaitPromptCard(locale))
        // One short line, in the being's own voice. It is glue: the mind's reply has not
        // started, and a caller who talks over it barges the turn by the existing rules.
        speakGlue(WaitPrompt.question(locale), source = SOURCE_WAIT)
    }

    /** Dismisses the card without answering it. Thread-safe (the worker may call it). */
    private fun dismissWaitPrompt(outcome: WaitPrompt.Outcome) {
        if (!waitCardUp) return
        waitCardUp = false
        VoxLog.d("event=wait-prompt dismissed outcome=${outcome.name.lowercase()}")
        val card = WaitPromptCard(AppLocale.current(context))
        main.post { listener?.onWaitPromptResolved(card, outcome) }
    }

    /** A new turn, a resumed stream or an approval: the old prompt no longer applies. */
    private fun resetWaitPrompt() {
        if (waitCardUp) dismissWaitPrompt(WaitPrompt.Outcome.DISMISSED)
        waitRun.reset()
        waitBudgetExtended = false
        waitHostRemainingMs = null
    }

    /**
     * Voice answer while the wait card is up. The whole utterance must be an answer, by
     * the same allowlist shape as an approval. Anything else is NOT an answer: the card is
     * dismissed and those words become the caller's next turn (the stalled run is cut the
     * same way a barge cuts it). A hedge is therefore neither "keep waiting" nor an action.
     *
     * Returns true when the wait card consumed the utterance (so it must not start a
     * normal turn directly).
     */
    private fun waitUtterance(text: String): Boolean {
        if (!waitCardUp) return false
        val answer = WaitPrompt.resolve(text, AppLocale.current(context))
        VoxLog.d("event=wait-prompt-voice answer=${answer?.name?.lowercase() ?: "none"} " +
            "text=${if (logTranscripts()) text.take(80) else "<hidden>"}")
        if (answer != null) {
            answerWait(answer, "voice")
            return true
        }
        dismissWaitPrompt(WaitPrompt.Outcome.DISMISSED)
        if (text.isNotBlank()) {
            // Their words are the newer intent. Queue them and cut the stalled turn; the
            // gate release submits the queued turn (the F3 path every spoken turn uses).
            pendingTurn.offer(text, android.os.SystemClock.uptimeMillis())
            genCancelled = true
            VoxLog.d("event=wait-prompt question-as-turn chars=${text.length}")
            main.post { silenceAll("wait-question") }
        }
        return true
    }

    /**
     * 0.9.1 soak: an utterance arrived while [request]'s card is up and it was not an answer.
     * Say what the card can hear, once for this card, and only into silence. This never
     * answers: the gate is not touched, so the card stays up and its timeout still runs.
     */
    private fun approvalNoAnswer(request: ApprovalRequest) {
        val key = request.key()
        main.post {
            if (approvalGate.current()?.key() != key) return@post   // answered or replaced meanwhile
            val busy = glueBlocked() || glueSpeaking
            when (approvalNudge.onNoAnswer(key, busy)) {
                ApprovalNudge.Outcome.SPEAK -> {
                    VoxLog.d(ApprovalNudge.logLine(key))
                    val locale = AppLocale.current(context)
                    val line = if (locale == AppLocale.FALLBACK) ApprovalNudge.LINE else ApprovalNudge.line(locale)
                    speakGlue(line, source = SOURCE_APPROVAL_PROMPT)
                }
                ApprovalNudge.Outcome.BUSY ->
                    VoxLog.d("event=approval-prompt-skip request=$key reason=voice-busy")
                ApprovalNudge.Outcome.ALREADY -> {}
            }
        }
    }

    /**
     * #376: the debug-only approval arm. The run has already been placed (see
     * [ApprovalArm]); this watches its status until the gateway parks it on an approval and
     * then feeds that request into exactly the same surface a stream event does — the same
     * gate, the same card, the same `event=approval …` line, the same timeout.
     *
     * The request is read from `GET /v1/runs/{id}` rather than an SSE stream because the
     * run lane parks the request in the run's own state; the card must outlive the poller,
     * and it does — [ApprovalGate] owns it from [approvalArrived] on.
     *
     * Reachable only from the debug harness (DebugHarnessActivity, debug source set, DUMP-gated; absent from release).
     */
    fun armApproval(runId: String) {
        if (runId.isEmpty()) return
        armRunId = runId
        VoxLog.d("event=approval-arm run=$runId watch=run-status")
        execSubmit { watchArmRun(runId) }
    }

    /** Polls one arm run. Runs on the controller executor (blocking HTTP is not main). */
    private fun watchArmRun(runId: String) {
        val t0 = android.os.SystemClock.uptimeMillis()
        var lastStatus = ""
        var readErrors = 0
        while (!stopped && android.os.SystemClock.uptimeMillis() - t0 < ApprovalArm.WATCH_MS) {
            val body = try {
                session.armRunStatus(runId)
            } catch (e: Exception) {
                // A durable run id outlives a restart or a transient 5xx; retry until the
                // deadline instead of abandoning a card the gateway may still raise.
                if (readErrors++ == 0) {
                    VoxLog.w("event=approval-arm-status-failed run=$runId err=${e.message?.take(120)}")
                }
                sleepArm()
                continue
            }
            readErrors = 0
            val status = ApprovalArm.statusOf(body)
            val request = try {
                ApprovalArm.requestFromRunStatus(body)
            } catch (e: JsonException) {
                VoxLog.w("event=approval-arm-unreadable run=$runId err=${e.message?.take(120)}")
                null
            }
            if (request != null) {
                // The run is still alive by definition: the gateway is parked on the request.
                VoxLog.d("event=approval-arm run=$runId status=$status requested=true")
                main.post { approvalArrived(request, runAlive = true) }
                return
            }
            if (status != lastStatus) {
                lastStatus = status
                VoxLog.d("event=approval-arm run=$runId status=$status requested=false")
            }
            if (status in ApprovalArm.TERMINAL_STATUSES) {
                VoxLog.d("event=approval-arm-end run=$runId status=$status requested=false")
                armRunId = ApprovalArm.armedAfter(armRunId, runId)
                return
            }
            sleepArm()
        }
        VoxLog.w("event=approval-arm-timeout run=$runId watched_ms=${ApprovalArm.WATCH_MS}")
        armRunId = ApprovalArm.armedAfter(armRunId, runId)
    }

    private fun sleepArm() {
        try {
            Thread.sleep(ApprovalArm.POLL_MS)
        } catch (_: InterruptedException) {
            // Tearing down: the next loop condition ends the watch.
        }
    }

    /** Called from the stream worker when an `approval.request` arrives. */
    private fun approvalArrived(request: ApprovalRequest, runAlive: Boolean, fromTurn: Boolean = false) {
        // The approval owns the screen. A wait question never coexists with it; the
        // unanswered card is dismissed and its state dropped (the approval event also
        // resets the silence clock, so a later silence may ask again).
        if (waitCardUp) {
            dismissWaitPrompt(WaitPrompt.Outcome.DISMISSED)
            waitRun.reset()
            waitBudgetExtended = false
        }
        val accepted = approvalGate.offer(request, runAlive)
        if (accepted == null) {
            VoxLog.d("event=approval ignored reason=${if (!runAlive) "run-ended" else "duplicate"} " +
                "run=${request.runId} request=${request.key()}")
            return
        }
        // Only a card raised by the live turn may pause that turn's budget / be held
        // for it; re-reads and the debug arm are not this turn's clock.
        if (fromTurn) synchronized(turnApprovalKeys) { turnApprovalKeys.add(accepted.key()) }
        VoxLog.d("event=approval-request run=${accepted.runId} request=${accepted.key()} " +
            "choices=${accepted.choices.joinToString(",")} action=${accepted.action().take(180)}")
        main.post {
            listener?.onLog("// approval: ${accepted.line()}")
            showNextApproval()
            // Platform-STT installs: the existing recogniser is idle between turns, so
            // arm that same path to hear the hands-free yes/no. The on-device loop is
            // already draining the mic, so it needs nothing here.
            if (stt == null && listening && !speaking && !glueSpeaking) listen()
        }
    }

    /** Shows the oldest pending request (main thread only). */
    private fun showNextApproval() {
        val request = approvalGate.current() ?: return
        val key = request.key()
        if (key == approvalShownKey) return
        approvalShownKey = key
        approvalNudge.reset()   // a new card on screen: its own one prompt
        approvalTimeoutKey = key
        val prompt = promptOf(request)
        listener?.onApproval(prompt)
        main.removeCallbacks(approvalTimeout)
        main.postDelayed(approvalTimeout, approvalGate.timeoutMs)
    }

    /**
     * The decision is logged HERE, before the POST, so a field report has the fact even
     * when the gateway later refuses it. The POST itself runs off-main (blocking HTTP on
     * main throws on Android). [ApprovalGate] has already removed the request, so a
     * racing tap/voice/timeout cannot produce a second answer.
     */
    private fun submitApproval(answer: ApprovalAnswer) {
        main.removeCallbacks(approvalTimeout)
        approvalTimeoutKey = ""
        approvalShownKey = ""
        approvalNudge.reset()
        // The request is decided, so this run no longer needs to be held past a loop end.
        heldApprovalRuns.remove(answer.request.runId)
        // #413 nit: nor exempted as the debug arm's run — its one card is answered.
        armRunId = ApprovalArm.armedAfter(armRunId, answer.request.runId)
        VoxLog.d(answer.logLine())
        val prompt = promptOf(answer.request)
        main.post {
            listener?.onApprovalResolved(prompt, answer.choice, answer.timedOut)
            if (!answer.timedOut) listener?.onState("thinking")
        }
        execSubmit {
            try {
                session.answerApproval(
                    answer.request.runId, answer.choice, answer.request.requestId,
                    answer.request.executionGeneration,
                )
                VoxLog.d("event=approval-sent run=${answer.request.runId} request=${answer.request.key()} choice=${answer.choice}")
            } catch (e: Exception) {
                VoxLog.w("event=approval-post-failed run=${answer.request.runId} " +
                    "request=${answer.request.key()} choice=${answer.choice} err=${e.message?.take(120)}")
            }
            main.post { showNextApproval() }
        }
    }

    /** The run ended: withdraw its requests rather than answering them. */
    private fun closeApprovals(reason: String) {
        // #376: the arm's run belongs to no turn. A turn finishing (or a call ending) must
        // not withdraw a card the phone can still answer, so its run is kept. The same
        // applies to a run whose stream was lost: [heldApprovalRuns] says its request is
        // still answerable, and a later turn's completion must not sweep it away.
        val keep = LinkedHashSet<String>()
        synchronized(heldApprovalRuns) { keep.addAll(heldApprovalRuns) }
        if (armRunId.isNotEmpty()) keep.add(armRunId)
        val dropped = if (keep.isEmpty()) approvalGate.closeAll() else approvalGate.closeAllExcept(keep)
        if (dropped.isEmpty()) return
        main.removeCallbacks(approvalTimeout)
        approvalTimeoutKey = ""
        approvalShownKey = ""
        approvalNudge.reset()
        for (request in dropped) {
            VoxLog.d("event=approval ignored reason=$reason run=${request.runId} request=${request.key()}")
            main.post { listener?.onApprovalClosed(promptOf(request), reason) }
        }
    }

    /**
     * True while the CURRENT turn's run has a request pending — on screen or queued.
     *
     * L2 (0.9.1 review): this used to ask only about the card heading the queue. With a held
     * or arm card first, this turn's own parked request sat second: the budget never paused
     * and the turn expired at 120 s while its card was not even on screen.
     */
    private fun turnApprovalWaiting(): Boolean = turnApprovalPending().isNotEmpty()

    /** This turn's still-pending requests (a held or arm card is not included). */
    private fun turnApprovalPending(): List<ApprovalRequest> =
        approvalGate.pendingFor(synchronized(turnApprovalKeys) { turnApprovalKeys.toSet() })

    /**
     * Re-reads a held run's status after its stream loop ended. If the gateway is still
     * parked on the request, the card is re-bound (or kept) rather than withdrawn; if
     * the run reached a terminal state, the held card is closed for good.
     *
     * The smallest version of the app-scoped holder: one read per loop exit. A
     * continuous liveness watch / full reattach UI is left for the runs-route flip.
     */
    private fun recheckHeldApproval(runId: String) {
        if (runId.isEmpty()) return
        execSubmit {
            val body = try {
                session.armRunStatus(runId)
            } catch (e: Exception) {
                VoxLog.d("event=approval-recheck result=unreadable run=$runId err=${e.message?.take(120)}")
                return@execSubmit
            }
            val status = ApprovalArm.statusOf(body)
            if (status in ApprovalArm.TERMINAL_STATUSES) {
                heldApprovalRuns.remove(runId)
                val dropped = approvalGate.closeRun(runId)
                if (dropped.isNotEmpty()) {
                    VoxLog.d("event=approval-recheck result=run-ended run=$runId status=$status")
                    main.removeCallbacks(approvalTimeout)
                    approvalTimeoutKey = ""
                    approvalShownKey = ""
                    approvalNudge.reset()
                    for (request in dropped) {
                        main.post { listener?.onApprovalClosed(promptOf(request), "run-ended") }
                    }
                }
                return@execSubmit
            }
            val request = try {
                ApprovalArm.requestFromRunStatus(body)
            } catch (_: JsonException) {
                null
            }
            if (request != null) {
                VoxLog.d("event=approval-recheck result=rebound run=$runId status=$status request=${request.key()}")
                approvalArrived(request, runAlive = true)
                main.post { showNextApproval() }
            }
        }
    }

    /**
     * M1 (0.9.1 review): the stream loop's cancelled exits retire THEIR OWN stream. A
     * barge-in cancels [currentStream], which is assigned only after startStream returns;
     * one landing in that window cancelled nothing (or the previous turn's stream), and the
     * loop then left without a cancel — on /v1/runs the run generated on, tools included,
     * and the StreamState was never retired. `Streams.cancel` is idempotent, so a stream
     * the barge-in did reach makes this a no-op.
     */
    private fun cancelOwnStream(sid: String) {
        if (sid.isBlank()) return
        try { session.cancelStream(sid) } catch (_: Exception) {}
    }

    /**
     * The turn ran out of AGENT time. Ask the route what abandoning means: close the
     * socket on /v1/responses (which aborts the generation), or POST /stop on /v1/runs
     * (where the socket is only a subscriber and the run would otherwise keep going).
     */
    private fun abandonTurn(gen: Long, streamId: String, route: TurnRoute, budget: TurnBudget, why: String) {
        // A runs stream's own id maps to its run. L1 (0.9.1 review): there is no fallback.
        // The id is empty only while the admission is in flight, and the card heading the
        // queue then may be an earlier turn's held card or the arm's — stopping it would
        // stop another turn's run. Closing this turn's own stream is enough: the cancel and
        // the admission meet in `StreamState.bindRun`, which stops the run once it is named.
        val runId = session.runIdOf(streamId)
        VoxLog.w("event=turn-abandon gen=$gen route=${route.name.lowercase()} reason=$why " +
            "run=${runId.ifEmpty { "-" }} elapsedMs=${budget.elapsedMs()} " +
            "pausedMs=${budget.pausedMs()} limitMs=${StreamPollGate.STREAM_TURN_TIMEOUT_MS}")
        val stopped = TurnAbandon.perform(
            route = route,
            streamId = streamId,
            runId = runId,
            closeSocket = { id ->
                try { session.cancelStream(id) } catch (e: Exception) {
                    VoxLog.w("event=turn-abandon action=close-failed err=${e.message?.take(120)}")
                }
            },
            stopRun = { id ->
                try { session.stopRun(id) } catch (e: Exception) {
                    VoxLog.w("event=turn-abandon action=stop-failed run=$id err=${e.message?.take(120)}")
                }
            },
        )
        VoxLog.d("event=turn-abandon-done route=${route.name.lowercase()} stopped=$stopped")
    }

    private fun promptOf(request: ApprovalRequest): ApprovalPrompt {
        val locale = AppLocale.current(context)
        return ApprovalPrompt(
            runId = request.runId,
            requestId = request.key(),
            action = request.action(locale),
            line = request.line(locale),
            choices = request.choices,
            timeoutMs = approvalGate.timeoutMs,
        )
    }

    /**
     * One batch of microphone frames while an approval is pending. This is a small
     * VAD-segmented capture on the SAME recorder/recogniser as a turn — not a second
     * listener. A short pause ends the utterance; the transcript is matched against
     * "approve"/"no" and anything else is ignored (never sent as a turn).
     */
    private fun captureApproval(frames: FloatArray, sr: Int, spoke: Boolean, readAt: Long) {
        if (speaking || glueSpeaking) { resetApprovalCapture(); return }
        if (!approvalInSpeech && !spoke) {
            approvalPre.add(frames)
            return
        }
        if (spoke) {
            approvalInSpeech = true
            approvalSilentMs = 0
        } else if (approvalInSpeech) {
            approvalSilentMs += frames.size * 1000L / sr
        }
        if (approvalInSpeech) {
            if (approvalSeg.isEmpty() && approvalPre.size > 0) approvalPre.drainInto(approvalSeg)
            for (f in frames) approvalSeg.add(f)
        }
        if (approvalInSpeech && approvalSilentMs >= APPROVAL_PAUSE_MS &&
            approvalSeg.size >= sr * 250 / 1000) {
            val snapshot = approvalSeg.toFloatArray()
            resetApprovalCapture()
            transcribeApproval(snapshot, sr, readAt)
        }
    }

    private fun resetApprovalCapture() {
        approvalSeg.clear()
        approvalPre.clear()
        approvalInSpeech = false
        approvalSilentMs = 0L
    }

    private fun transcribeApproval(samples: FloatArray, sr: Int, readAt: Long) {
        if (approvalDecoding) return
        approvalDecoding = true
        execSubmit {
            try {
                val raw = try { stt?.transcribeWhole(samples, sr)?.trim() } catch (_: Throwable) { null }
                val said = raw?.let {
                    (TranscriptValidator.validate(it, -1L, -1L) as? TranscriptValidator.Verdict.Accept)?.text
                } ?: raw
                if (waitPromptPending()) {
                    // Not an answer = the caller's next turn; blank = no answer yet.
                    if (!said.isNullOrBlank()) waitUtterance(said)
                    return@execSubmit
                }
                val request = approvalGate.current()
                if (request != null && !said.isNullOrBlank()) {
                    val choice = ApprovalVoice.resolve(said, request.choices, AppLocale.current(context))
                    VoxLog.d("event=approval-voice ms=${android.os.SystemClock.uptimeMillis() - readAt} " +
                        "request=${request.key()} choice=${choice ?: "none"} " +
                        "text=${if (logTranscripts()) said.take(80) else "<hidden>"}")
                    if (choice != null) {
                        if (!approvalRefusedWhileLocked(request, choice, "voice")) {
                            approvalGate.answer(request.key(), choice, "voice")?.let { submitApproval(it) }
                        }
                    } else {
                        approvalNoAnswer(request)
                    }
                }
            } finally {
                approvalDecoding = false
            }
        }
    }

    private fun initTts(): Boolean {
        ttsHost?.ensure()
        return true
    }

    // --- Listening (on-device STT; guarded for a headless emulator / missing service) ---
    private fun listen(): Boolean {
        stopTts()
        listening = true
        recognizer?.destroy()
        var readyAnnounced = false
        fun announceReady() {
            if (!readyAnnounced && listening) {
                readyAnnounced = true
                // #328: the eye means "the mic is capturing", not "the controller intends to".
                listener?.onState("listening")
                coldMarks.first("eye", "stage=eye path=platform")
            }
        }
        return try {
            val r = SpeechRecognizer.createSpeechRecognizer(context)
            r.setRecognitionListener(object : android.speech.RecognitionListener {
                override fun onReadyForSpeech(p: Bundle?) { announceReady() }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(b: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(p: Bundle) {}
                override fun onEvent(t: Int, p: Bundle?) {}
                override fun onResults(p: Bundle) {
                    val text = p.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: return
                    // 0.6.8: the same bracketed-noise strip as the on-device loop —
                    // platform transcripts hallucinate [sound]/(buzzing) too.
                    val cleaned = text.replace(Regex("\\[[^\\]]{0,30}\\]|\\([^)]{0,30}\\)"), " ").trim()
                    // #282: on this leg the same recogniser is armed for the approval
                    // while one is pending; its answer never becomes a turn.
                    if (waitPromptPending()) {
                        waitUtterance(cleaned)
                        if (listening && waitPromptPending()) listen()
                        return
                    }
                    if (approvalPending()) {
                        val matched = approvalVoice(cleaned)
                        VoxLog.d("event=approval-voice capture=platform matched=$matched " +
                            "text=${if (logTranscripts()) cleaned.take(80) else "<hidden>"}")
                        if (listening && approvalPending()) listen()
                        return
                    }
                    if (cleaned.isNotBlank() && cleaned.length >= 3) runStreamedTurn(cleaned, turnGen, fromVoice = true) else if (listening) listen()
                }
                override fun onError(e: Int) {
                    if (e == SpeechRecognizer.ERROR_SPEECH_TIMEOUT || e == SpeechRecognizer.ERROR_NO_MATCH) {
                        if (listening) listen()
                    } else if ((e == SpeechRecognizer.ERROR_CLIENT || e == SpeechRecognizer.ERROR_AUDIO) &&
                        listenRetry < 1) {
                        // #328 cold start: the route/mic is not up yet on the first attempt.
                        // Retry once before surfacing an error, so the first sentence is not lost.
                        listenRetry++
                        VoxLog.w("event=stt-retry code=$e attempt=$listenRetry (cold-start audio route)")
                        main.postDelayed({ if (listening) listen() }, 400L)
                    } else {
                        listening = false
                        listener?.onError("speech unavailable ($e)")
                        listener?.onState("idle")
                    }
                }
            })
            recognizer = r
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, AppLocale.languageTag(context))
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            }
            r.startListening(intent)
            // A device that never delivers onReadyForSpeech would otherwise show no eye at all;
            // this keeps the UI honest without letting a slow route look like a dead one.
            main.postDelayed({ announceReady() }, 1500L)
            listener?.onLog("// hear → listening")
            true
        } catch (e: Throwable) {
            listening = false
            listener?.onError("speech unavailable: ${e.message}")
            listener?.onState("idle")
            false
        }
    }

    /**
     * B1 (#421 step 1): what the phone is doing, for the voice turn's `instructions`.
     *
     * Every fact here is cheap and readable without a permission we do not have: the local clock,
     * the battery percentage, whether there is a validated network, whether Do Not Disturb is on,
     * and the presence layer's own state. Never transcript text — the caller's words reach the
     * mind as `input`, once. Read-only: nothing on this path can change the phone.
     */
    private fun presenceContextBlock(): String {
        val now = java.util.Calendar.getInstance()
        val clock = "%02d:%02d".format(now.get(java.util.Calendar.HOUR_OF_DAY), now.get(java.util.Calendar.MINUTE))
        val battery = try {
            val bm = context.getSystemService(Context.BATTERY_SERVICE) as? android.os.BatteryManager
            bm?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
        } catch (_: Throwable) { null }
        val online = try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
            val caps = cm?.let { c -> c.activeNetwork?.let { c.getNetworkCapabilities(it) } }
            caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        } catch (_: Throwable) { false }
        val dnd = try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager
            nm != null && nm.currentInterruptionFilter != android.app.NotificationManager.INTERRUPTION_FILTER_ALL
        } catch (_: Throwable) { false }
        return PresenceContext.block(
            soul = PresenceContext.soulToken(lastHeardSource, erPresenceOn && presenceActive),
            speaking = speaking || glueSpeaking,
            lastLine = lastHeardLine,
            clock = clock,
            battery = battery,
            online = online,
            dnd = dnd,
        )
    }

    // --- The streamed entity turn (REAL SSE) ---
    private fun runStreamedTurn(text: String, gen: Long, fromVoice: Boolean = false, pasted: Boolean = false) {
        if (turnInFlight) {
            VoxLog.d("turn suppressed (in flight)")
            // F3 (2026-11-04 review): the mind was never asked, so the receipt says so — but the
            // words are NOT dropped. They go into the one pending slot and become the next turn
            // when this one settles (newest wins: [PendingTurn]).
            if (pendingTurn.offer(text, android.os.SystemClock.uptimeMillis()))
                VoxLog.er("event=er-pending gen=$gen queued=true reason=${ErHandoff.REASON_SUPPRESSED} chars=${text.length}")
            noteHandoff(gen, false, ErHandoff.REASON_SUPPRESSED, "-", text.length)
            releaseTurnGate(turnGen, "suppressed-inflight"); return
        }
        // A turn the caller just started by speaking is newer than anything queued: their own
        // words supersede the queued echo of an earlier ones (the pending slot is "newest wins").
        pendingTurn.clear()
        // D38: the phone parses nothing. Every voice turn goes to the mind, which decides what it
        // means.
        val voiceTurn = fromVoice && presenceActive
        // 0.6.2 user-facing gates: the semantic-barge scope and the presence
        // runtime are user-togglable in Settings (er_semantic_barge / er_presence).
        // erSemanticBarge=false → presence voice turns always cancel on a barge;
        // erPresenceOn=false → the classifier/window still run (the drift-sync log
        // stays honest) but NOTHING is spoken as glue.
        erSemanticBarge = voiceTurn && prefsGetBoolean("er_semantic_barge", true)
        erPresenceOn = prefsGetBoolean("er_presence", true)
    // ER Phase 4: classify the voice utterance and open the presence window.
        // The classifier runs BEFORE the stream submit; the ack filler may land
        // first (P3), the mind's reply still preempts via speak() precedence.
        // 0.6.2: erPresenceOn=false (Settings "Soul presence" off) → the
        // classifier + drift log still run (the mind's sync stays honest) but
        // ErPresence speaks nothing (the speakGlue lambda becomes a no-op).
        // A3 / F5 (2026-11-04 review): at TURN START the caller's words are an ANSWER to the
        // last question, so "yes" is not a backchannel to acknowledge — it is the turn. The canned
        // "okay — take the time you need" used to answer "want me to write those points to a
        // markdown file?", and that answer is gone: the window opens, nothing is spoken, and the
        // soul gets its usual chance at the beat. (The hold line still exists for a backchannel
        // spoken WHILE the mind works — that one really is the patient caller.)
        if (voiceTurn) {
            erActive = true
            erMindLive = true
            val presenceTarget = if (erPresenceOn) erPresence else erPresence.silentProxy
            presenceTarget.onTurnStart(text, android.os.SystemClock.uptimeMillis(), AppLocale.current(context))
        }
        // D30 — THE SOUL IS A COMPANION, NOT A GATEKEEPER. Every voice turn goes to the mind at
        // once; nothing waits on the soul and the mind is never told the voice answered. The soul's
        // one render at turn start asks for the BEAT — two to six words while the mind starts — or
        // silence. The beat races the mind: it is dropped if the mind's first text (or its voice)
        // gets there first, which is correct — the answer is what the caller is waiting for.
        soulSpokeThisTurn = false
        workingAsk = text; mindTool = null
        workingWarm = null
        synchronized(workingSaid) { workingSaid.clear() }
        (tts as? SherpaTts)?.mood = VoiceMood.WARM   // a heard mood applies to the turn it was heard in
        val soulTurn = SoulTurnState()
        val decide = soulDecide
        // D30 + F5: every turn may be opened by a beat, whatever the caller's phrasing was.
        if (voiceTurn && erPresenceOn && decide != null) {
            val heardAudio = if (prefsGetBoolean(SoulAudio.PREF, true)) turnAudio else null
            decide(ErSoulTurn.KIND_TURN, text, null, heardAudio) { o, mood ->
                val beat = ErSoulTurn.turnBeat(o)
                synchronized(soulTurn) {
                    soulTurn.decision = ErSoulTurn.decisionName(o)
                    // The tone the soul heard steers this turn's delivery.
                    if (mood != null && gen == turnGen) {
                        soulTurn.mood = mood
                        (tts as? SherpaTts)?.mood = mood
                        VoxLog.er("event=er-mood mood=${mood.name.lowercase()} gen=$gen")
                    }
                }
                // A render that answered instead of opening is not spoken: the mind is answering.
                if (beat == null && o is ErSoulTurn.Outcome.Spoken)
                    VoxLog.er("event=er-soul-drop reason=not-a-beat gen=$gen")
                if (beat != null) main.post {
                    if (!turnInFlight || gen != turnGen || genCancelled) return@post
                    if (soulSpokeThisTurn || firstTextLatch || speaking) {
                        // The beat lost the race to the mind — correct, the answer is what was asked.
                        VoxLog.er("event=er-soul-drop reason=${if (soulSpokeThisTurn) "already-spoke" else "late"} gen=$gen")
                        return@post
                    }
                    soulSpokeThisTurn = true
                    speakGlue(beat, source = "soul-beat") {
                        // D30: "the soul spoke" is recorded when the caller can HEAR it, not on render.
                        synchronized(soulTurn) { soulTurn.played = true }
                        erPresence.noteSoulSpoke("beat", beat, android.os.SystemClock.uptimeMillis())
                        VoxLog.er("event=er-soul-played kind=beat gen=$gen")
                    }
                }
            }
        }
        turnInFlight = true
        voiceState.arm()        // #60: re-arm exactly-once for this turn (via VoiceLoopState)
        // C4: per-turn latches + origin. firstTextLatch arms the first-delta push;
        // firstAudioPushed arms the first-REAL-audio push (the streamChunk seam in the
        // streaming worker). turnStartedAt gives the worker the SAME t0 origin every
        // other metric is measured from, so firstAudio is comparable to firstByte/Text.
        firstTextLatch = false
        firstTextAtMs = 0L
        workingAnchor.reset()
        toolGap.newTurn()
        firstAudioPushed = false
        firstSoundPushed = false
        turnToolCalls = 0; turnToolOutputs = 0
        genCancelled = false
        // A new turn starts with no wait question: the previous one's card (if any) is
        // retired and its one extension does not carry over.
        resetWaitPrompt()
        replyGen = gen
        if (!replies.begin(gen)) VoxLog.w("event=reply-begin refused gen=$gen (already open or ended)")   // #240
        armTranscript()         // 0.5.0-A: a fresh reveal cursor for this turn
        val t0 = android.os.SystemClock.uptimeMillis()
        turnStartedAt = t0
        // Phase 1: take this turn's speech-end anchor (one-shot — a typed turn must not
        // inherit the previous utterance's) and the recogniser time that produced the text.
        // The 15 s ceiling is a sanity rail, not a tunable: an anchor older than that belongs
        // to a segment whose turn never started (a stop or a hangup mid-transcribe), and
        // reporting it against a later typed turn would be a fabricated latency.
        val anchor = pendingSpeechEndAt
        turnSpeechEndAt = if (anchor > 0L && t0 - anchor in 0L..15_000L) anchor else 0L
        pendingSpeechEndAt = 0L
        if (pendingSttDecodeMs >= 0L) { LatencyStats.pushSttDecode(pendingSttDecodeMs); pendingSttDecodeMs = -1L }
        // The mid-run aside's render starts with the run, not when the cadence's slot comes due:
        // the slot cannot open before LAG_AFTER_MS, and waiting until it does puts the whole
        // render between "due" and "delivered" (docs/PRESENCE-LATE-DIAGNOSIS.md). A turn that
        // ends before then makes the prewarm bail on its gen check.
        main.postDelayed({ prewarmWorkingLine(gen) }, ErFillers.LAG_AFTER_MS)
        listener?.onState("thinking")
        // ER Phase 7: the mind sees what the soul already said this turn.
        // A2: the drift-sync rides the request instructions, not the user text.
        // #327: a paste can be a megabyte of someone's clipboard. Its body never reaches
        // the console (or the file log, which mirrors the console) even when "log spoken
        // transcript" is on — only its size does.
        listener?.onLog(
            if (pasted) "// you → (pasted, ${text.length} characters)"
            else if (logTranscripts()) "// you → $text"
            else "// (you spoke)")
        if (shouldSpeak() && tts?.supportsStreaming == true) streamBegin(gen)
        // 0.5.0.1 / H3: route the turn submit through the guard. It re-checks
        // stopped/isShutdown AND catches the RejectedExecutionException from the check-
        // then-act race, so a turn-start racing teardown bails cleanly (the rejection
        // branch below) instead of throwing out of the main.post runnable. The old
        // separate pre-check is folded into that branch — one place, no gap between the
        // check and the submit for a shutdown to slip through.
        if (!execSubmit {
                // #6: ONE terminal state for this turn. The first transition out of
                // RUNNING (complete / fail / cancel) wins; every later chunk, error or
                // completion is a no-op. Declared OUTSIDE the try so the catch can resolve
                // a fallback for a failure thrown mid-flight.
                val terminal = StreamTurnTerminal()
                // The route is fixed for the life of this turn: a settings flip must not
                // change what abandoning an already-running turn means. Ask the session,
                // which knows this profile's `/v1/runs` fallback, not the process default.
                val route = session.route()
                LatencyStats.setTurnRoute(route.name.lowercase())
                // Promoted out of the try so the finally can decide whether a pending
                // approval is still answerable after the loop ends.
                var done = false
                var abandoned = false
                var readerRunEnd = ""
                // A new turn owns a new set of cards; an older held/arm card is not it.
                synchronized(turnApprovalKeys) { turnApprovalKeys.clear() }
                try {
                // R2: metadata-only provenance (dd: logcat full, file only in debug
                // mode) — model/provider ids are config, not user content.
                VoxLog.dd("event=start-stream gen=$gen model=${prefString("model", "hermes-agent")} provider=${prefString("provider", "")}")
                // A2 (2026-11-04 review, F4): a VOICE turn tells the mind it is on a call
                // through the request's ephemeral `instructions`, never by rewriting the
                // caller's words. Typed sends carry none: a typed message may legitimately
                // ask for code blocks / deep work. sendText() passes fromVoice=false; both
                // STT loops pass true. D30: nothing waits on the soul — the beat renders
                // beside this submit, not in front of it.
                if (genCancelled) {
                    // Nothing will be sent: the receipt says the mind never saw this turn.
                    noteHandoff(gen, false, ErHandoff.REASON_CANCELLED,
                        synchronized(soulTurn) { soulTurn.decision }, text.length)
                    endReply(gen, ReplyLedger.End.CANCELLED); return@execSubmit
                }
                val heardMood = synchronized(soulTurn) { soulTurn.mood }
                // A2: the soul-sync is part of the request's instructions, not of the caller's
                // words. The transcript the agent keeps therefore reads like a conversation.
                val sync = if (voiceTurn) ErDrift.sync(erPresence.drainSoulActions(),
                    heardMood?.let { ErDrift.Vibe(mood = it.vibeMood, energy = it.vibeEnergy) } ?: ErDrift.Vibe()) else ""
                // #243: a voice turn after a barge carries where the cut landed, once.
                val resume = if (voiceTurn && AlphaGate.allows(context, AlphaGate.FeatureSet.PRESENCE))
                    resumeSlot.take(android.os.SystemClock.uptimeMillis()) else null
                if (resume != null) VoxLog.d("event=resume-offer heardChars=${resume.first.heard.length} " +
                    "unsaidChars=${resume.first.unsaid.length} ageMs=${android.os.SystemClock.uptimeMillis() - resume.first.atMs}")
                val turnText = if (resume != null) resume.second + text else text
                // The voice turn's request: the register in `instructions` (ephemeral, never
                // stored) plus, with Presence, the presence context; and the reasoning effort
                // the user chose (default low — a voice turn wants the fast answer).
                // Naturalness #1 (2026-11-05): this keys on SPOKEN, not on Presence. A spoken
                // turn with Presence off used to ride startStream(text) bare — no register and
                // no reasoning override — so the gateway ran its default effort and a long-form
                // answer: first text 80–91 s on the Pixel 7 against 7–13 s for the same
                // question with Presence on, both streams open in ~60 ms. The register and
                // the effort are about being on a call, not about the being.
                val instructions = when {
                    voiceTurn -> VoiceTurn.instructions(sync, presenceContextBlock())
                    fromVoice -> VoiceTurn.instructions()
                    else -> ""
                }
                val reasoning = if (fromVoice)
                    com.hermesvox.core.ResponsesClient.reasoningOption(
                        prefString(VoiceTurn.PREF_REASONING, com.hermesvox.core.ResponsesClient.DEFAULT_EFFORT))
                else null
                val sid = if (fromVoice) session.voiceTurn(turnText, instructions, reasoning) else session.startStream(text)
                VoxLog.d("startStream -> $sid spoken=$fromVoice presence=$voiceTurn reasoning=${if (fromVoice) prefString(VoiceTurn.PREF_REASONING, com.hermesvox.core.ResponsesClient.DEFAULT_EFFORT) else "-"}")
                // THE RECEIPT (the reporter's check): one line per turn proving the mind was
                // handed the turn, with the soul's decision that preceded it.
                val handed = sid.isNotBlank()
                noteHandoff(gen, handed,
                    if (handed) (if (voiceTurn) ErHandoff.REASON_VOICE_TURN else ErHandoff.REASON_TEXT_TURN)
                    else ErHandoff.REASON_NO_STREAM,
                    synchronized(soulTurn) { soulTurn.decision }, text.length)
                currentStream = sid
                val firstByteAt = android.os.SystemClock.uptimeMillis()
                var firstByteDone = false
                // H1: `tries` is now a poll-iteration counter for the diagnostics log
                // lines ONLY — it is no longer the loop exit. The old `tries < 600` cap
                // was an EVENT counter under active streaming (WaitStream returns the
                // instant a delta is buffered), so a long reply was thrown away as
                // "timeout" at event #600 (~15-20s in). The exit is wall-clock now.
                var tries = 0
                // 0.6.8: consecutive poll-error cap (the field poll-storm fix).
                var pollErrors = 0
                // The turn's one clock. It pauses while an approval is pending, so the
                // human's decision time is not charged to the agent (see TurnBudget).
                val budget = TurnBudget(now = { android.os.SystemClock.uptimeMillis() })
                var lastEventAt = android.os.SystemClock.uptimeMillis()
                var stall5 = false
                var stall15 = false
                var checkInsSaid = 0
                while (true) {
                    val tick = android.os.SystemClock.uptimeMillis()
                    // Idempotent: repeated true ticks pause once; repeated false ticks
                    // resume once. The paused total accumulates, never resets.
                    budget.approvalPending(turnApprovalWaiting(), tick)
                    if (!budget.keepPolling(done, tick)) break
                    // D2: a barge-in during generation (before startStream returned) sets
                    // genCancelled; break so the turn's worker retires without settling a
                    // ghost reply (the gate was already released by bargeIn()).
                    // #240: a cut reply is dead for good, even after the next turn resets genCancelled.
                    if (genCancelled || replies.isDead(gen)) {
                        cancelOwnStream(sid)   // M1: the barge-in may have missed this stream
                        terminal.cancel()
                        endReply(gen, ReplyLedger.End.CANCELLED, if (genCancelled) "cancel" else "reply-dead")
                        break
                    }
                    // #39: wake on NEW data instead of sleeping a fixed 240ms tick. The
                    // session (waitStream) signals the app the instant an SSE event lands, so
                    // deltas render as they arrive; the 100ms budget is only the idle floor
                    // (no data yet -> check again). End-of-stream completion wakes too, so
                    // `done` is observed promptly and never padded by a poll-tick.
                    try { session.waitStream(sid, 100) } catch (e: Exception) { if (!genCancelled) VoxLog.w("event=stream-wait err=${e.message?.take(120)} gen=$gen tries=$tries") } // raises on a retired stream
                    var payload: String? = null
                    try { payload = session.pollStreamJSON(sid) } catch (e: Exception) {
                        // 0.6.8 (the field poll-storm): a stream orphaned by process death
                        // returns "no such stream" FOREVER, and this loop spun 46,712 times
                        // in ~3s on it (full CPU + 38K log lines). Cap consecutive poll
                        // errors: N in a row = the stream is dead — abort the turn with a
                        // surfaced error instead of spinning. Any successful poll resets.
                        if (!genCancelled && !done) {
                            VoxLog.w("event=stream-poll-error err=${e.message?.take(120)} gen=$gen tries=$tries")
                            pollErrors++
                            if (pollErrors >= POLL_ERROR_MAX) {
                                VoxLog.e("event=stream-poll-abort gen=$gen pollErrors=$pollErrors — the stream is unrecoverable; aborting the turn")
                                when (val action = terminal.fail("poll-abort")) {
                                    is StreamAction.Fallback -> deliverFallback(action, gen)
                                    is StreamAction.Failure -> main.post {
                                        listener?.onError("hermes: the voice stream was lost (connection or gateway restart). Try again.")
                                        // F9: a car hears the repair; the pill is unread.
                                        if (!speakRepair(gen, "stream-lost")) {
                                            listener?.onState("idle")
                                            releaseTurnGate(gen, "stream-lost")
                                        }
                                    }
                                    else -> {}   // None: already terminal; Completed: unreachable
                                }
                                break
                            }
                        }
                    }
                    if (payload != null) {
                        pollErrors = 0   // a successful poll resets the consecutive-error cap
                        if (!firstByteDone) { firstByteDone = true; LatencyStats.pushFirstByte(firstByteAt - t0) }   // #40
                        val obj = JSONObject(payload)
                        val evts = obj.optJSONArray("events")
                        val doneNow = obj.optBoolean("done")
                        val pollErr = obj.optString("error", "")
                        val textLen = obj.optString("text", "").length
                        // #6: keep the terminal's assembled text in step with the gateway's
                        // authoritative snapshot, so a failure at ANY later point falls back
                        // to everything the entity actually wrote. Ignored once terminal.
                        terminal.assembled(obj.optString("text", ""))
                        // #243: what the entity has written so far, for the interruption record.
                        liveReply = gen to terminal.text()
                        if (doneNow) liveReplyDone = gen
                        // K1: real events off the wire = the LIVE channel is authorized.
                        // The conn-test probe defers to this (liveAuthState).
                        if ((evts?.length() ?: 0) > 0) noteLiveAuthorized()
                        if ((evts?.length() ?: 0) > 0 || doneNow || pollErr.isNotBlank()) {
                            // previewB: the stall is OVER — tell the display, which has been
                            // holding the waiting constellation, before anything else lands.
                            if (stall5 || stall15) main.post { listener?.onLog(STREAM_RESUME) }
                            lastEventAt = tick
                            stall5 = false; stall15 = false
                            lastActivityAt = tick   // T2: a real SSE delta/event batch is turn activity
                            // The stream is alive again, so the wait question no longer applies.
                            if (waitCardUp) {
                                dismissWaitPrompt(WaitPrompt.Outcome.DISMISSED)
                                waitRun.reset()
                                waitBudgetExtended = false
                            }
                            VoxLog.dd("event=stream-poll gen=$gen ev=${evts?.length() ?: 0} done=$doneNow textLen=$textLen err=${pollErr.take(70)}")
                        } else {
                            val idle = tick - lastEventAt
                            // previewB: the SAME detection now also reaches the presence layer.
                            // It was log-only, so a 15s provider hang looked exactly like rest.
                            // #282: an approval wait is the human's turn, not a stalled
                            // provider — the card is the signal, so no stall warning.
                            val waiting = turnApprovalWaiting()
                            if (!waiting && idle >= 15000 && !stall15) { stall15 = true; VoxLog.w("event=stream-stall gen=$gen idleMs=$idle no-events=15s"); main.post { listener?.onLog("$STREAM_STALL idleMs=$idle") } }
                            else if (!waiting && idle >= 5000 && !stall5) { stall5 = true; VoxLog.w("event=stream-stall gen=$gen idleMs=$idle no-events=5s"); main.post { listener?.onLog("$STREAM_STALL idleMs=$idle") } }
                            // The optional host statement of how much of the run's allowance
                            // remains; absent on today's gateway, where the 120 s default applies.
                            val hostRemaining = obj.optLong("run_remaining_ms", -1L)
                            if (hostRemaining >= 0L) waitHostRemainingMs = hostRemaining
                            // TurnWait: a stream that stays open and sends NOTHING had no
                            // failure path short of the budget. At the silent ceiling the app
                            // now ASKS instead of abandoning; the caller's answer, not the
                            // clock, decides whether to wait or stop.
                            if (idle >= TurnWait.SILENT_STREAM_MS || waitRun.answer() != null || waitCardUp) {
                                if (waitRun.extensionGiven() && !waitBudgetExtended) {
                                    waitBudgetExtended = true
                                    val extra = waitRun.grantedExtensionMs()
                                    budget.extend(extra)
                                    VoxLog.d("event=wait-prompt extend gen=$gen extraMs=$extra " +
                                        "deadlineMs=${budget.deadlineMs(tick)}")
                                }
                                val step = waitRun.step(
                                    silentForMs = idle,
                                    nowMs = tick,
                                    toolRunning = turnToolCalls > turnToolOutputs,
                                    // ANY card owns the screen, not only this turn's (a held or
                                    // debug-arm approval must not have a wait question on top).
                                    approvalWaiting = waiting || approvalPending(),
                                )
                                if (step == WaitPrompt.Step.ASK && waitRun.markAsked(tick)) {
                                    // The card's window must be answerable. The agent budget can
                                    // be seconds from expiring when the question goes up (a run
                                    // that goes quiet 55 s into the turn asks at 115 s, five
                                    // seconds before the 120 s budget): without this the card
                                    // would vanish almost at once and the caller would hear the
                                    // timeout line instead of the question's own outcome.
                                    // Granting exactly the window buys only the ten seconds it
                                    // takes to answer; "keep waiting" is the separate, once-only
                                    // extension below.
                                    budget.extend(WaitPrompt.WINDOW_MS)
                                    VoxLog.w("event=wait-silent gen=$gen idleMs=$idle " +
                                        "tools=$turnToolCalls/$turnToolOutputs — asking " +
                                        "windowMs=${WaitPrompt.WINDOW_MS}")
                                    main.post { showWaitPrompt(gen) }
                                }
                                val why = WaitPrompt.reason(step)
                                if (why != null) {
                                    WaitPrompt.stopOutcome(step)?.let { dismissWaitPrompt(it) }
                                    VoxLog.w("event=stream-silent gen=$gen idleMs=$idle " +
                                        "tools=$turnToolCalls/$turnToolOutputs — stopping the wait reason=$why")
                                    abandoned = true
                                    abandonTurn(gen, sid, route, budget, why)
                                    throw Exception(why)
                                }
                            }
                        }
                        emitEvents(evts, t0, gen)
                        // TurnWait: with Presence silent, a spoken turn that has not started its
                        // reply gets at most two short, true check-ins (15 s, 40 s).
                        if (fromVoice && !doneNow && checkInsSaid < TurnWait.MAX_CHECK_INS) {
                            val line = TurnWait.checkIn(tick - t0, checkInsSaid, firstTextLatch,
                                presenceSpeaks = voiceTurn && erPresenceOn,
                                approvalWaiting = turnApprovalWaiting(),
                                callerQuietMs = tick - callerVoiceAt,
                                locale = AppLocale.current(context))
                            if (line != null) {
                                checkInsSaid++
                                VoxLog.d("event=wait-line gen=$gen n=$checkInsSaid waitedMs=${tick - t0}")
                                main.post {
                                    if (gen == turnGen && turnInFlight && !genCancelled && !firstTextLatch)
                                        speakGlue(line, source = SOURCE_WAIT)
                                }
                            }
                        }
                        if (obj.optBoolean("done")) {
                            done = true
                            readerRunEnd = obj.optString("run_end", "")   // H3: "lost" = the run may outlive the turn
                            val err = obj.optString("error", "")
                            val finalText = obj.optString("text", "")
                            // 0.6.8: reply text in the log (when transcript logging is on)
                            // — the "replies with a previous message" field report needs
                            // the actual reply text to prove replay vs topical drift.
                            val replyEvidence = if (logTranscripts()) finalText.take(100) else ""
                            VoxLog.d("turn done: gen=" + gen + " resp=" + obj.optString("response_id", "") + " len=" + finalText.length + " err=" + err.take(40) + (if (replyEvidence.isNotBlank()) " text=$replyEvidence" else ""))
                            if (err.isBlank()) noteLiveAuthorized() else noteLiveFailure(err)
                            if (err.isNotBlank()) {
                                // #6: a terminal gateway error is a FAILURE. It falls back
                                // when any text was assembled — through the SAME settle path
                                // a completed reply uses, exactly once.
                                when (val action = terminal.fail("reply-error")) {
                                    is StreamAction.Fallback -> deliverFallback(action, gen)
                                    is StreamAction.Failure -> {
                                        endReply(gen, ReplyLedger.End.FAILED, "reply-error")   // #240 rule 1
                                        stopStreaming()   // abort: close the streaming worker + release the track
                                        main.post {
                                            listener?.onError("hermes: $err")
                                            if (!speakRepair(gen, "reply-error")) {
                                                listener?.onState("idle")
                                                releaseTurnGate(gen, "reply-error")
                                            }
                                        }
                                    }
                                    else -> {}                // None (already terminal) / Completed (unreachable)
                                }
                            } else if (finalText.isNotBlank()) {
                                terminal.complete()
                                LatencyStats.pushFullReply(android.os.SystemClock.uptimeMillis() - t0)   // #40 full reply
                                main.post { settleReply(finalText, gen) }
                            } else {
                                terminal.fail("empty-reply")   // nothing assembled: still an error
                                endReply(gen, ReplyLedger.End.FAILED, "empty-reply")   // #240 rule 1
                                stopStreaming()   // empty reply: still close the streaming worker
                                // F9: an empty reply is not a sanctioned skip any more (D30),
                                // so it ends with words rather than silence.
                                main.post {
                                    if (!speakRepair(gen, "empty-reply")) {
                                        listener?.onState("idle"); releaseTurnGate(gen, "empty-reply")
                                    }
                                }
                            }
                        }
                    }
                    if (done) break
                    tries++
                }
                if (genCancelled) { cancelOwnStream(sid); terminal.cancel(); endReply(gen, ReplyLedger.End.CANCELLED, "cancel"); VoxLog.d("turn interrupted during generation") }
                else if (!done) {
                    // The agent's budget is spent. What that means is the route's call:
                    // /v1/responses closes the socket; /v1/runs stops the run itself, so
                    // it is never left working (or parked on an approval) with no client.
                    abandoned = true
                    abandonTurn(gen, sid, route, budget, "budget")
                    throw Exception("timeout")
                }
            } catch (e: Throwable) {
                noteLiveFailure(e.message)   // K1: only a real auth rejection moves the live verdict
                VoxLog.e("event=stream-turn-failed gen=$gen err=${e.message}")
                val reason = when (e.message) {
                    "timeout" -> TurnRepair.REASON_TIMEOUT
                    TurnRepair.REASON_SILENT -> TurnRepair.REASON_SILENT
                    TurnRepair.REASON_WAIT_STOP -> TurnRepair.REASON_WAIT_STOP
                    TurnRepair.REASON_WAIT_NO_ANSWER -> TurnRepair.REASON_WAIT_NO_ANSWER
                    TurnRepair.REASON_WAIT_EXTENDED -> TurnRepair.REASON_WAIT_EXTENDED
                    else -> "stream-error"
                }
                when (val action = terminal.fail(reason)) {
                    is StreamAction.Fallback -> deliverFallback(action, gen)
                    is StreamAction.Failure -> {
                        endReply(gen, ReplyLedger.End.FAILED, reason)   // #240 rule 1
                        stopStreaming()
                        main.post {
                            listener?.onError("hermes: ${e.message}")
                            if (!speakRepair(gen, reason)) {
                                listener?.onState("idle")
                                releaseTurnGate(gen, reason)
                            }
                        }
                    }
                    StreamAction.None -> {}   // cancelled, or the fallback already delivered
                    else -> {}                // Completed: unreachable from fail()
                }
            } finally {
                currentStream = null
                turnInFlight = false
                // A wait card belongs to its turn; the turn is over, so the question is too.
                if (waitCardUp) dismissWaitPrompt(WaitPrompt.Outcome.DISMISSED)
                waitRun.reset()
                waitBudgetExtended = false
                // F3: the mind's turn is over. If words were queued during it, they are next —
                // runPendingTurn waits for this reply's voice to finish if it is still playing.
                main.post { runPendingTurn() }
                // #282: a request cannot be answered once its run is over; withdraw it
                // rather than leaving a card that would 409 if tapped. A loop that ended
                // while the run was STILL alive (lost stream, poll abort) is the exception:
                // hold its card past the loop so a reattach can answer it.
                // H3: key on what the reader knows about the RUN, not on the loop's done flag —
                // a failed reader also ends done, while its run may still be parked on the card.
                val keep = TurnApprovalHold.keep(TurnApprovalHold.runEnded(done, readerRunEnd),
                    abandoned, genCancelled, turnApprovalPending())
                if (keep.isNotEmpty()) {
                    heldApprovalRuns.addAll(keep)
                    VoxLog.d("event=approval-hold reason=answerable run=${keep.joinToString(",")}")
                }
                closeApprovals("run-ended")
                // A stream loop that ended while its run was still alive held the card
                // above; ask the gateway once whether that run is still parked or done.
                for (runId in keep) recheckHeldApproval(runId)
                // ---- ErHandoff: the turn is over ----
                // One receipt per turn (a no-op when the submit already logged `ok=true`; it
                // fires here when the submit itself threw).
                val soulDecision = synchronized(soulTurn) { soulTurn.decision }
                noteHandoff(gen, false, ErHandoff.REASON_NO_STREAM, soulDecision, text.length)
                // ER Phase 4/5: the mind has answered (or failed) — the presence
                // window closes; the reply's speech owns the floor now.
                toolGap.endTurn()
                if (erActive || erMindLive) {
                    erActive = false; erMindLive = false; turnUtterance = null
                    erPresence.onMindReply()
                }
                // (the drain loop below retires itself when the gate opens; the speak-gate
                // is released in the speak-complete callback, not here)
            }
        }) {
            // 0.5.0.1 / H3: the submit was rejected (executor stopped/shutdown, or a
            // shutdown raced the submit) — bail cleanly: drop the in-flight flag and
            // release this turn's gate so the listen loop is never wedged by a turn that
            // never started. (This is the old pre-check body, now on the rejection path.)
            VoxLog.d("event=turn-dropped reason=stopped gen=$gen")
            noteHandoff(gen, false, ErHandoff.REASON_STOPPED, "-", text.length)
            endReply(gen, ReplyLedger.End.FAILED, "stopped")   // #240 rule 1: no open id survives teardown
            turnInFlight = false
            releaseTurnGate(gen, "stopped")
            return
        }
    }

    private fun emitEvents(arr: JSONArray?, t0: Long, gen: Long) {
        if (arr == null) return
        // #282: an approval that lands AFTER the turn's terminal event is not answerable,
        // and must not be surfaced. Track order within the batch, not just the poll's
        // done flag, so an approval that arrived just BEFORE completion still shows.
        var runEnded = false
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            when (e.optString("type")) {
                "response.created" ->
                    main.post { listener?.onLog("// entity responding…") }
                "response.output_item.added" -> when (e.optString("item_type")) {
                    "function_call" -> {
                        turnToolCalls++
                        val name = e.optString("name")
                        val args = e.optString("arguments")
                        mindTool = if (args.isBlank()) name else "$name (${args.take(60)})"
                        // Text/tool boundary: speak the held pre-tool tail BEFORE the wait, and
                        // reopen a mind-work window for the gap when pre-tool text existed.
                        streamBoundary(gen)
                        val now = android.os.SystemClock.uptimeMillis()
                        val gapStart = toolGap.toolCall(now)
                        if (gapStart > 0L) {
                            workingAnchor.reset()
                            if (erPresenceOn && erActive && !genCancelled && shouldSpeak()) {
                                erPresence.onToolGap(gapStart)
                            }
                            // A fresh gap gets its own pre-rendered aside (one per window).
                            workingWarm = null
                            main.postDelayed({ prewarmWorkingLine(gen) }, ErFillers.LAG_AFTER_MS)
                        }
                        main.post { listener?.onLog("◆ tool: $name ${args.take(80)}"); listener?.onTool(name, args) }
                    }
                    "function_call_output" -> {
                        turnToolOutputs++
                        val raw = e.optString("output")
                        val out = raw.replace("\n", " ")
                        main.post { listener?.onLog("◆ tool · ${out.take(120)}"); listener?.onToolOutput(raw) }
                    }
                }
                "response.output_text.delta" -> {
                    val d = e.optString("delta")
                    if (d.isNotBlank()) {
                        val now = android.os.SystemClock.uptimeMillis()
                        // Post-tool text ends the gap window: the reply is the voice again.
                        if (toolGap.text()) {
                            erPresence.endToolGap("reply")
                            workingAnchor.reset()
                        }
                        workingAnchor.textLanded(now)
                        // C4 K1: push firstTEXT once per turn (time from launch to the first
                        // text delta) — the OLD firstAudio site was a lie (it measured text).
                        // firstAudio now lives at the real-audio seam in the streaming worker.
                        if (!firstTextLatch) {
                            firstTextAtMs = now
                            firstTextLatch = true; LatencyStats.pushFirstText(firstTextAtMs - t0)
                            // Phase 1: the same instant, from the end of speech. This is the
                            // first field D18's 700 ms is about (the caller is already waiting).
                            val se = turnSpeechEndAt
                            if (se > 0L && firstTextAtMs > se) LatencyStats.pushSpeechToText(firstTextAtMs - se)
                            erPresence.endCadence("reply")   // the reply is the voice now: no more mid-run asides
                        }
                        streamFeed(d, gen)   // start speaking as it streams
                        main.post { listener?.onDelta(d); bumpSpeakLevel() }
                    }
                }
                // Mid-turn commentary (phase=commentary): the entity narrating its progress.
                // The connector never puts it in `delta`, so it is not the answer.
                // F8 (2026-11-04 review): it IS the best working line there is — grounded, in the
                // agent's own voice, free — so it is spoken through the glue funnel (claim guard,
                // repeat guard, arbiter and transcript all apply) instead of being thrown away
                // while a 2B rendered guesses about what the mind was doing.
                "response.output_item.done" -> {
                    val c = e.optString("commentary")
                    if (c.isNotBlank()) main.post {
                        listener?.onLog("// entity: ${c.replace("\n", " ").take(160)}")
                        speakCommentary(c, gen)
                    }
                }
                "response.completed" -> {
                    runEnded = true
                    main.post { listener?.onLog("// response completed") }
                }
                "response.failed", "error", "response.incomplete" -> runEnded = true
                // L3 (#413 second pass): a reattach could not replay everything it missed. The
                // reader replaces the gapped text with the run's final answer (or fails the
                // turn); this says so where the user and a field report can see it.
                "replay.truncated" -> {
                    VoxLog.w("event=stream-replay-truncated gen=$gen oldest=${e.optString("output").ifEmpty { "-" }}")
                    main.post { listener?.onLog(REPLAY_TRUNCATED_LINE) }
                }
                "approval.request" -> {
                    val request = approvalFrom(e)
                    if (request == null) {
                        VoxLog.w("event=approval ignored reason=unreadable-event gen=$gen")
                    } else {
                        approvalArrived(request, runAlive = !runEnded, fromTurn = true)
                    }
                }
            }
        }
    }

    /** #282: the canonical approval view carried by the core stream (`approval` map). */
    private fun approvalFrom(e: JSONObject): ApprovalRequest? {
        val a = e.optJSONObject("approval") ?: return null
        val arr = a.optJSONArray("choices")
        val choices = if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { i ->
            arr.optString(i).takeIf { it.isNotBlank() }
        }
        val runId = a.optString("run_id")
        val requestId = a.optString("request_id")
        if (runId.isBlank() && requestId.isBlank()) return null
        return ApprovalRequest(
            runId = runId,
            requestId = requestId,
            command = a.optString("command"),
            description = a.optString("description"),
            reason = a.optString("reason"),
            choices = choices,
            // Null when absent: echo the fence only if the gateway actually sent one.
            executionGeneration = if (a.has("execution_generation")) a.optInt("execution_generation") else null,
        )
    }

    /**
     * #240 rule 1: the ONE end event for [gen]. Every terminal path calls this — cancel,
     * natural stream retirement, a spoken one-shot reply, and the paths with no playable
     * audio (text-only, empty reply, stream error). [ReplyLedger.end] is the once-only
     * latch, so a cancel racing a natural completion still produces exactly one line.
     */
    private fun endReply(gen: Long, how: ReplyLedger.End, cause: String = "") {
        if (gen < 0L) return
        if (!replies.end(gen, how)) return
        val env = speechEnvFields("gen$gen")
        when (how) {
            ReplyLedger.End.CANCELLED -> VoxLog.d("event=reply-end gen=$gen reason=cancelled cause=$cause$env")
            ReplyLedger.End.DONE -> VoxLog.d("event=reply-end gen=$gen reason=done$env")
            ReplyLedger.End.FAILED -> VoxLog.d("event=reply-end gen=$gen reason=failed cause=$cause$env")
        }
    }

    private fun settleReply(finalText: String, gen: Long) {
        listener?.onLog("// agent → ${finalText.take(120)}")
        listener?.onReply(finalText)
        // 0.4.0.4 ghost re-speak: `streamed` alone was the wrong branch key. A hush that
        // lands in the millisecond before done=true has already run stopStreaming()
        // (which CLEARS streamed) and released this gen's gate, so a half-spoken,
        // cancelled reply fell through to `else if (shouldSpeak()) -> speak(finalText)`
        // and re-synthesized the WHOLE reply. The witnesses are the gate and the turn's
        // first-audio latch; the rule itself is pure + unit-proven (ReplySettleRule).
        // 0.6.2 HOLD-drop fix: an er-barge-hold ALSO releases the gate (the mic must
        // reopen while the mind keeps streaming). A released-by-hold gate is not a
        // cancelled turn — the reply that lands afterward is the answer the user is
        // waiting for and must SPEAK normally (the streaming leg was never affected:
        // `streamed` stays open through a hold and retires via RETIRE_STREAM). The
        // witness is keyed to the gen so a genuinely-cancelled later turn is unaffected.
        val holdAlive = gen == erHoldReleasedGen && gen == turnGen
        if (holdAlive) { erHoldReleasedGen = -1L }   // consume the witness exactly once
        val cancelled = (gen != turnGen || voiceState.released()) && !holdAlive
        val streamingEngine = tts?.supportsStreaming == true
        val settle = ReplySettleRule.decide(
            streamed = streamed,
            streamingEngine = streamingEngine,
            genSpokeAudio = firstAudioPushed,
            gateReleased = cancelled,
            speakAllowed = shouldSpeak(),
            hasText = finalText.isNotBlank(),
        )
        // #538: the witness for a reply whose engine was replaced mid-stream. Before, this
        // shape was a DROP that left the stream worker waiting and the turn "working".
        if (settle == ReplySettle.RETIRE_STREAM && !streamingEngine)
            VoxLog.w("event=settle-retire gen=$gen reason=engine-swapped " +
                "engine=${ttsHost?.state?.engine?.ifBlank { "-" } ?: "-"} ready=${ttsHost?.state?.speaking == true}")
        when (settle) {
            // STREAMED reply (R1 single-owner retirement): the text/settle side is NO
            // LONGER an owner of "done". It only marks the queue final (sFinal) + wakes
            // the worker; the streaming worker drains every queued sentence, then on its
            // NATURAL exit closes the stream and posts the single canonical gate release.
            // No finishStreaming/stopStreaming/releaseTurnGate runs from here (#60). The
            // realtime loop's TURN_GATE_TIMEOUT_MS stays as the backstop.
            ReplySettle.RETIRE_STREAM -> streamFinish(gen)
            ReplySettle.SPEAK -> speak(finalText, gen)
            ReplySettle.SILENT_SETTLE -> {
                endReply(gen, ReplyLedger.End.DONE)   // #240: every begun id gets its one end
                stopStreaming(); listener?.onState("idle"); releaseTurnGate(gen, "text-only")
            }
            // Cancelled (hush/barge/hangup/stale gen) or already audible: the text is
            // rendered above, but no speech starts and the gate is NOT re-released —
            // the cancel path already owns this turn's release and its own state.
            ReplySettle.DROP -> VoxLog.d(
                "event=settle-drop gen=$gen reason=${if (cancelled) "cancelled" else "already-spoken"} chars=${finalText.length}")
        }
    }

    /**
     * F8 (2026-11-04 review): speak the mind's own progress narration as the working line.
     *
     * The gateway streams `phase=commentary` text — the mind saying in its own words what it is
     * doing — and it used to go to the dev console only, while the soul rendered a guess about
     * the same tool from a name and 60 characters of arguments. This is the line that is both
     * true and free.
     *
     * It goes through [speakGlue], so everything the glue already guarantees holds: the
     * false-action-claim guard (the mind's own commentary is still unbacked text on the glue
     * lane), the same-text guard, the arbiter, the transcript, and the rule that a reply which
     * has started speaking owns the floor. Shape is repaired with the same bound as a soul line
     * ([ErSoulTurn.fitToBound]); a sentence that will not fit is logged and not spoken.
     */
    private fun speakCommentary(commentary: String, gen: Long) {
        if (gen != turnGen || !turnInFlight || genCancelled) return
        // The narration register owns whether the phone narrates at all: `silent` means motion
        // only, and the mind's line is still narration.
        if (!erPresenceOn || erPresence.voiceMode == "silent") return
        if (firstTextLatch) {
            VoxLog.er("event=er-glue-reject reason=reply-live source=$SOURCE_COMMENTARY")
            return
        }
        val fitted = ErSoulTurn.commentaryLine(commentary)
        if (fitted == null) {
            VoxLog.er("event=er-glue-reject reason=too-long source=$SOURCE_COMMENTARY")
            return
        }
        // The soul's later asides must not repeat what the mind itself just said.
        synchronized(workingSaid) { workingSaid.add(fitted) }
        speakGlue(fitted, source = SOURCE_COMMENTARY)
    }

    /**
     * F9 (2026-11-04 review): in a voice call every turn ends audibly.
     *
     * An empty reply, a lost stream or a failed turn used to end with `onState("idle")` — no
     * sound, no words, and a pill nobody driving can read. The caller was left to work out
     * whether they had been heard. This speaks the repair instead, on the authoritative path
     * ([speak], not glue): it owns the floor, the mic does not reopen into the middle of it, and
     * the gate releases from its completion callback exactly like an ordinary reply.
     *
     * Returns true when the repair owns this turn's ending. A cut turn is NOT a failed one — a
     * barge, hush or hangup means the caller stopped it on purpose, so nothing is said.
     */
    private fun speakRepair(gen: Long, reason: String): Boolean {
        if (!TurnRepair.speaks(
                cancelled = genCancelled, stopped = stopped, listening = listening,
                voiceOn = shouldSpeak(), sameTurn = gen == turnGen)) return false
        val workStarted = turnToolCalls > 0
        VoxLog.er("event=repair reason=$reason gen=$gen workStarted=$workStarted")
        speak(TurnRepair.line(reason, workStarted, AppLocale.current(context)), gen)
        return true
    }

    /**
     * #6: deliver a failed stream's assembled text through the SAME path a completed
     * reply uses — listener.onReply (transcript) + settleReply (TTS + turn settlement).
     * Called at most once per turn: [StreamTurnTerminal] has already latched FALLBACK,
     * so a late chunk or a second failure cannot reach here again.
     */
    private fun deliverFallback(action: StreamAction.Fallback, gen: Long) {
        VoxLog.w("event=stream-fallback gen=$gen reason=${action.reason} chars=${action.chars}")
        main.post { settleReply(action.text, gen) }
    }

    // ---- Streaming TTS engine ----
    @Volatile private var streamed = false
    // #240: the reply id THIS streaming stream is serving. Every frame (delta -> sentence
    // chunk) is stamped with the id of the turn that produced it, never with whatever
    // `replyGen` happens to be when the worker gets to it. That is what lets a frame that
    // was already on the wire be rejected by id instead of playing into the next turn.
    @Volatile private var streamReplyGen = -1L
    @Volatile private var streamUtteranceId = "u0"
    private fun speechEnv(utterance: String, chunkIdx: Int = 0): SpeechEnv {
        val cur = tts
        val hostEngine = ttsHost?.state?.engine?.ifBlank { null }
        val engine = cur?.speechEngine ?: hostEngine ?: "none"
        val voice = cur?.speechVoice ?: engine
        val mood = (cur as? SherpaTts)?.mood ?: VoiceMood.WARM
        return SpeechEnvCollect.capture(
            context = context, profile = cur?.profile, engine = engine, voice = voice, mood = mood,
            appliedRate = cur?.appliedRate,
            utteranceId = utterance, chunkIdx = chunkIdx,
            chunkId = if (chunkIdx > 0) "$utterance-c$chunkIdx" else "",
        )
    }
    /** Failure-isolated env fields for verdict-critical lines (never let logging break a turn). */
    private fun speechEnvFields(utterance: String, chunkIdx: Int = 0): String =
        try {
            speechEnv(utterance, chunkIdx).fields()
        } catch (_: Throwable) {
            SpeechEnv.fallback("none", "none").withIds(utterance, chunkIdx).fields()
        }
    private fun streamBegin(gen: Long = replyGen) {
        // #240 rule 3: an id that is already dead may not start a stream, even if a frame
        // for it is still on the wire. This is the "late frame cannot reopen it" gate.
        if (!replies.accepts(gen)) {
            VoxLog.d("event=tts-drop reason=reply-ended gen=$gen source=begin")
            return
        }
        streamed = false   // clear before arming a new streaming turn
        streamReplyGen = gen
        replyFloor.streamBegin()
        streamWorkerBusy = false
        if (sRunning && sClosed) sRunning = false   // re-arm a drained worker (stuck sRunning) so this new turn can start
        synchronized(sLock) {
            sAccum.setLength(0); sQueue.clear(); sQueued = 0; sClosed = false; sFinal = false
            val chunkProfile = TtsProfiles.chunkProfileFor(tts)
            sChunkProfile = chunkProfile
            if (chunkProfile != null) sChunker.use(chunkProfile) else sChunker.reset()
        }
        streamed = true
        sDone = java.util.concurrent.CountDownLatch(1)
        resetSegmentTrackClock()
        streamUtteranceId = "gen$gen"
        try { tts?.setUtteranceId(streamUtteranceId) } catch (_: Throwable) {}
        try { VoxLog.d(speechEnv(streamUtteranceId).envLine()) } catch (_: Throwable) {}
        try { (tts as? SherpaTts)?.startStreaming() } catch (_: Throwable) {}
        if (!sRunning) {
            sRunning = true
            // H3: guard the streaming-TTS worker submit. streamBegin runs on the MAIN
            // thread (runStreamedTurn <- main.post), so an unguarded execute() racing
            // stop()'s shutdown threw RejectedExecutionException straight out of the
            // runnable — the 0.5.0.1 process crash. On rejection, undo sRunning (set just
            // above) so a later turn can re-arm the worker; nothing awaits sDone, so
            // bailing here is safe (the turn's own guard bails too).
            if (!execSubmit {
                // R1 single-owner retirement: after EVERY sentence is handed to the engine
                // and played, THIS worker is the only party that closes the stream. The
                // text/settle side only marks sFinal; the exit condition is
                // sClosed || (sFinal && queue empty), decided by StreamRetirementState so
                // the rule is testable off-device. RETIRE (final && drained) is the natural
                // close; ABORT (sClosed) is the barge/hush/stop/error fence.
                val start = android.os.SystemClock.uptimeMillis()
                // Phase 1: this worker owns ONE turn's audio, so it takes the turn's
                // speech-end anchor now — a barge that starts the next segment while this
                // tail plays out must not move the number this worker is about to report.
                val speechEndForRender = turnSpeechEndAt
                var chunkIdx = 0   // #D1: # chunks already handed to the engine
                var wroteCount = 0 // path 5: # chunks that actually wrote audio (RetireWitness)
                var retiring = false
                try {
                    while (true) {
                        // #D1 immediate silence: a stop (barge/hush/hangup) must cut the
                        // reply NOW. Check the cancel flags BEFORE each chunk so the worker
                        // breaks out instead of synthesizing queued sentences the user already
                        // cut in on (that still-running loop used to resurrect playback after
                        // every stop). The SherpaTts fence is the backstop for a stop that
                        // lands mid-chunk.
                        if (genCancelled || sClosed) { VoxLog.d("event=tts-stop gen=$turnGen worker-break chunkIdx=$chunkIdx" + speechEnv("gen$turnGen", chunkIdx).fields()); break }
                        val chunk = synchronized(sLock) {
                            var c = sQueue.poll()
                            while (c == null && StreamRetirementState.decide(sFinal, sClosed, queueEmpty = true) == Retirement.WAIT) {
                                streamWorkerBusy = false
                                try { sLock.wait(200) } catch (_: Throwable) {}; c = sQueue.poll()
                            }
                            if (c != null) streamWorkerBusy = true
                            if (c == null) retiring = StreamRetirementState.decide(sFinal, sClosed, queueEmpty = true) == Retirement.RETIRE
                            c
                        }
                        if (chunk == null) { streamWorkerBusy = false; break }            // final+drained (RETIRE) or closed (ABORT)
                        // #240: a sentence of a reply that already ended (cut, or done) never plays.
                        if (!replies.accepts(chunk.gen)) { VoxLog.d("event=tts-drop reason=reply-ended gen=${chunk.gen} source=queue current=$replyGen"); continue }
                        // Race rule: a barge/hush/stop that landed while the previous chunk
                        // was synthesizing still wins BEFORE the next chunk starts.
                        if (genCancelled || sClosed) { VoxLog.d("event=tts-stop gen=$turnGen worker-break chunkIdx=$chunkIdx" + speechEnv("gen$turnGen", chunkIdx).fields()); break }
                        chunkIdx++
                        lastActivityAt = android.os.SystemClock.uptimeMillis()   // T2: a dequeued TTS chunk is turn activity
                        // Play EVERY chunk: gate on the engine, NOT on !speaking. (The earlier
                        // keep-speaking-true change made speaking stuck true so only the first
                        // chunk played and the rest was drained silently -> "small chunks".)
                        if (tts?.supportsStreaming == true) {
                            // THE HANDOFF (Miles rules #2/#4): the mind's audio (P1) owns the track
                            // over the soul's beat (P3). A glue one-shot replaces the stream track,
                            // so a chunk written while a beat plays used to be LOST — and with the
                            // beat on every turn that would be the first words of most answers. A
                            // beat is a few trailing words: let it land (bounded), cut it if it
                            // runs long, then re-open the stream so this chunk plays whole. A
                            // mid-run aside is filler about the wait that just ended: cut at once.
                            // Naturalness (2026-11-05): so is a beat the caller has not heard yet —
                            // one still synthesizing when the answer is ready is abandoned cleanly
                            // (nothing of it was audible), instead of holding the reply's first
                            // audio for up to HANDOFF_WAIT_MS while it renders and plays.
                            if (glueSpeaking) {
                                val t0h = android.os.SystemClock.uptimeMillis()
                                val heard = glueAudible
                                while (glueSpeaking && heard && !glueCutAtHandoff && !genCancelled && !sClosed &&
                                    android.os.SystemClock.uptimeMillis() - t0h < HANDOFF_WAIT_MS) {
                                    try { Thread.sleep(20) } catch (_: InterruptedException) { break }
                                }
                                val cut = glueSpeaking
                                if (cut) { stopTts(); glueSpeaking = false }
                                if (genCancelled || sClosed) { VoxLog.d("event=tts-stop gen=$turnGen worker-break chunkIdx=$chunkIdx" + speechEnv("gen$turnGen", chunkIdx).fields()); break }
                                resetSegmentTrackClock()
                                try { (tts as? SherpaTts)?.startStreaming() } catch (_: Throwable) {}
                                streamUtteranceId = "gen$turnGen"
                                try { tts?.setUtteranceId(streamUtteranceId) } catch (_: Throwable) {}
                                VoxLog.er("event=er-audio-handoff gen=$turnGen waitedMs=${android.os.SystemClock.uptimeMillis() - t0h} cut=$cut heard=$heard chunkIdx=$chunkIdx")
                            }
                            replyFloor.replyChunk()   // from here a glue's late reopen must not reset the track
                            speaking = true
                            // B1 single-capture: no watch to arm — the capture loop's drain
                            // is already running on the SAME recorder and takes over the
                            // barge check the instant `speaking` flips true (playback mode,
                            // past the grace window).
                            // C4 K1 firstAudio seam (controller-side flag, no SherpaTts<->controller
                            // callback churn): SherpaTts.streamChunk() returns WROTE only after it
                            // synthesized the chunk AND completed the first blocking write to the
                            // persistent playback AudioTrack — which buildStreamTrack() has already
                            // put into PLAYING state before the write — so true == the first real
                            // AUDIBLE write of the turn is on the wire, not merely a text delta.
                            // firstAudioPushed (reset per turn in runStreamedTurn) makes the push
                            // exactly-once; the timestamp is measured from the same t0 (turnStartedAt)
                            // as firstByte/firstText, keeping the fields comparable within a version.
                            fun chunkOnce(): ChunkResult = try {
                                (tts as? SherpaTts)?.streamChunk(chunk.text) ?: ChunkResult.NO_ENGINE
                            } catch (_: Throwable) { ChunkResult.ERROR }
                            var result = chunkOnce()
                            // #538: the host replaced the engine under this reply (re-warm or
                            // degradation). Its fence was never opened, so every chunk read as
                            // a failure and one bad phrase spent the whole voice budget. The
                            // stream adopts the new engine and the phrase is tried once on it.
                            if (StreamSynthResult.adopt(result, genCancelled, sClosed)) {
                                VoxLog.w("event=tts-stream-adopt engine=${ttsHost?.state?.engine ?: "-"} gen=$turnGen chunkIdx=$chunkIdx" + speechEnv("gen$turnGen", chunkIdx).fields())
                                resetSegmentTrackClock()
                                try { (tts as? SherpaTts)?.startStreaming() } catch (_: Throwable) {}
                                streamUtteranceId = "gen$turnGen"
                                try { tts?.setUtteranceId(streamUtteranceId) } catch (_: Throwable) {}
                                VoxLog.d(speechEnv(streamUtteranceId).envLine())
                                // #651 engine adoption resets the chunker schedule (short first piece again).
                                synchronized(sLock) {
                                    val chunkProfile = TtsProfiles.chunkProfileFor(tts)
                                    sChunkProfile = chunkProfile
                                    if (chunkProfile != null) sChunker.use(chunkProfile) else sChunker.reset()
                                }
                                result = chunkOnce()
                            }
                            val wrote = result == ChunkResult.WROTE
                            if (wrote) wroteCount++
                            val failure = StreamSynthResult.failureCode(result, genCancelled, sClosed)
                            if (failure != null) {
                                // A streaming synth that returned no audio is an engine failure,
                                // not a cut — and not the end of the reply. The phrase is lost,
                                // the turn keeps draining, and the host runs the same bounded
                                // lifecycle the one-shot path uses: one re-warm, one degradation,
                                // then a stated reason. A track failure is named but costs nothing.
                                ttsHost?.noteFailure(failure)
                            } else if (!wrote && !genCancelled && !sClosed) {
                                VoxLog.d("event=tts-drop reason=${result.name.lowercase()} source=stream gen=$turnGen chunkIdx=$chunkIdx")
                            }
                            if (wrote && !firstAudioPushed) {
                                firstAudioPushed = true
                                noteFirstSound("reply")
                                val audioAt = android.os.SystemClock.uptimeMillis()
                                LatencyStats.pushFirstAudio(audioAt - turnStartedAt)
                                // Phase 1: and the number the conversational target is written in.
                                val se = turnSpeechEndAt
                                if (se > 0L && audioAt > se) LatencyStats.pushSpeechToAudio(audioAt - se)
                            }
                            // speaking stays true for the whole reply (UI state + barge-in mode)
                        }
                    }
                } finally {
                    speaking = false
                    streamWorkerBusy = false
                    if (retiring) {
                        // Natural exit: this worker waits for the playback head of the LAST
                        // written chunk (the whole tail plays out — no premature close mid
                        // synth gap), THEN releases the track.
                        try { (tts as? SherpaTts)?.finishStreaming() } catch (_: Throwable) {}
                        try { (tts as? SherpaTts)?.stopStreaming() } catch (_: Throwable) {}
                        // Phase 1 "render done": every audio sample of the reply has played.
                        // Measured from the end of speech, so it is the whole cost of waiting
                        // the caller actually experienced — not just the path to first audio.
                        val doneAt = android.os.SystemClock.uptimeMillis()
                        if (speechEndForRender > 0L && doneAt > speechEndForRender)
                            LatencyStats.pushSpeechToRender(doneAt - speechEndForRender)
                    } else {
                        // Abort/cancel/error — unchanged fence: the cancel path already
                        // released the track (stopTts); finishStreaming() waits any tail
                        // out and releases, matching the pre-R1 behavior on these exits.
                        try { (tts as? SherpaTts)?.finishStreaming() } catch (_: Throwable) {}
                    }
                    sRunning = false
                }
                sDone.countDown()
                if (retiring) {
                    val queued = synchronized(sLock) { sQueued }
                    VoxLog.d("event=tts-retire gen=$turnGen chunks=$chunkIdx ms=${android.os.SystemClock.uptimeMillis() - start} " +
                        RetireWitness.fields(chunkIdx, queued, wroteCount) +
                        speechEnv("gen$turnGen", chunkIdx).fields())
                    val rg = streamReplyGen
                    endReply(rg, ReplyLedger.End.DONE)
                    // Re-check sClosed AFTER finishStreaming so a late barge that landed
                    // during the tail drain still wins: it already called stopStreaming +
                    // released the gate on the cancel path. The releaseTurnGate
                    // duplicate-guard is the backstop for the race.
                    if (!synchronized(sLock) { sClosed }) {
                        main.post {
                            if (synchronized(sLock) { sClosed }) return@post
                            listener?.onState("idle")
                            releaseTurnGate(turnGen, "stream-done")
                        }
                    }
                }
            }) { sRunning = false; return }   // H3: submit rejected (teardown race) — undo sRunning; nothing awaits sDone
        }
    }
    private fun streamFeed(delta: String, gen: Long) {
        if (delta.isBlank()) return
        // #240 rule 2/3: a frame stamped with an id that already ended (or left the ring)
        // is discarded HERE, before it can enter the sentence queue and start a stream. The
        // id is the turn that produced the text, not whatever reply is current.
        if (!replies.accepts(gen)) {
            VoxLog.d("event=tts-drop reason=reply-ended gen=$gen source=delta chars=${delta.length}")
            return
        }
        if (!streamed || sClosed || sFinal) return   // not active, stream closed, or the queue is final
        if (tts?.supportsStreaming != true) return   // non-streaming TTS -> full-text fallback, no queue
        synchronized(sLock) {
            sAccum.append(delta)
            // Cut on sentence/clause boundaries: #651 SpeechChunker for chunk-profiled engines,
            // legacy 12+/30-char StreamTextChunker for the rest. Both read the accumulated text
            // only — never the clock, never where a delta ended — so the same reply chunks
            // identically however the network packs it.
            val chunkerProfile = sChunkProfile
            if (chunkerProfile != null) {
                sChunker.drain(sAccum) { sQueue.add(Chunk(gen, it)); sQueued++ }
            } else {
                StreamTextChunker.drain(sAccum) { sQueue.add(Chunk(gen, it)); sQueued++ }
            }
            sLock.notifyAll()
        }
    }
    /**
     * A text/tool boundary inside a live reply (a `function_call` event): flush the chunker's
     * held pre-tool tail into the TTS queue as a NON-final boundary — the stream stays open,
     * sFinal untouched, the reply continues into the post-tool text. A boundary with no
     * buffered text (a tool before any text) is a no-op, including the chunker schedule.
     */
    private fun streamBoundary(gen: Long) {
        if (!replies.accepts(gen)) return
        if (!streamed || sClosed || sFinal) return
        if (tts?.supportsStreaming != true) return
        synchronized(sLock) {
            if (sAccum.isBlank()) return
            val tails = if (sChunkProfile != null) sChunker.flushBoundary(sAccum)
            else StreamTextChunker.flushBoundary(sAccum)
            for (tail in tails) { sQueue.add(Chunk(gen, tail)); sQueued++ }
            sLock.notifyAll()
        }
    }
    private fun streamFinish(gen: Long) {
        // R1: natural end of a streamed reply (done=true, ok text). Flush any leftover
        // tail into the queue, then mark it FINAL — NOT closed. This only says "no more
        // chunks will arrive" and wakes the worker; it does NOT stop the track or release
        // the gate. The worker owns the close on its natural (final && drained) exit.
        // #240: an already-ended reply takes no more text, so its tail cannot be queued.
        if (!replies.accepts(gen)) {
            VoxLog.d("event=tts-drop reason=reply-ended gen=$gen source=finish")
            return
        }
        streamed = false
        synchronized(sLock) {
            // The end-of-turn flush: a genuine trailing full stop (held back because a
            // buffer-end dot is not a sentence end) and the short tail are spoken here.
            val tails = if (sChunkProfile != null) sChunker.flush(sAccum)
            else StreamTextChunker.flush(sAccum)
            for (tail in tails) { sQueue.add(Chunk(gen, tail)); sQueued++ }
            sFinal = true
            sLock.notifyAll()
        }
    }
    private fun stopStreaming() {
        streamed = false
        streamWorkerBusy = false
        replyFloor.streamAborted()
        synchronized(sLock) {
            sQueue.clear(); sQueued = 0; sClosed = true; sFinal = false; sAccum.setLength(0)
            sChunker.reset(); sChunkProfile = null
            sLock.notifyAll()
        }
    }

    // ---- 0.5.0-previewA: speech-locked transcript (display only) ----
    // The transcript used to be driven by DELTA ARRIVAL (MainActivity.onDelta appended
    // every SSE delta the instant it landed) while TTS renders the same text to audio
    // over 8-15s — so the crawl ran sentences ahead of the voice. These fields account
    // for what the ENGINE has been given, in playback order, so the display can be paced
    // by the playback head instead. Nothing in the audio/turn path reads them.
    private val cursorLock = Object()
    private val chunkStats = ArrayList<Pair<Int, Int>>()   // (textLen, samples), playback order
    private val spokenSb = StringBuilder()                 // the cursor's index space
    @Volatile private var frozenChars: Int? = null         // set at a cancel; the tail stays unspoken
    @Volatile private var audioStartedAt = 0L              // uptime of the first phrase handed over
    @Volatile private var headEverMoved = false            // has playbackHeadPosition ever advanced
    @Volatile private var revealedChars = 0                // monotonic within a turn
    @Volatile private var gapHoldLogged = false            // one reveal-hold line per gap

    /** New turn: a fresh cursor (and an un-frozen one). */
    private fun armTranscript() {
        synchronized(cursorLock) { chunkStats.clear(); spokenSb.setLength(0); segmentSamplesOnTrack = 0 }
        frozenChars = null; audioStartedAt = 0L; headEverMoved = false; revealedChars = 0
    }

    /** The playback track was recreated: audio offsets count from 0 again. */
    private fun resetSegmentTrackClock() {
        synchronized(cursorLock) { segmentSamplesOnTrack = 0 }
    }

    /** A phrase is next on the playback track (called from the engine thread, before its
     *  first write). Presence glue is NOT the reply and never enters the transcript. The
     *  inter-phrase space is charged to the phrase that follows it, so the cursor's index
     *  space is exactly [spokenSb] — no drift against the rendered string. */
    private fun recordAudioSegment(text: String, samples: Int) {
        if (glueSpeaking) return
        // 0.6.4 crash guard: the segment walk assumes sane inputs. A corrupt or
        // zero/negative sample count (an engine race under teardown) would send
        // SpeechCursor.of into a division by segSamples==0 → ArithmeticException
        // → the crash the maintainer saw when the reply rendered. Guard: refuse the
        // segment, keep the cursor honest with what has already been registered.
        if (samples <= 0 || text.isEmpty()) return
        // G0.1/G0.2: one reply speech segment (SherpaTts only — onAudioSegment is wired
        // only on that engine, so a system/fallback voice reports segs=0). The engine
        // reports the phrase before its blocking write, which on the persistent streaming
        // track can be up to a ~4 s buffer ahead of playback: convert registration time
        // to audible start using the buffered lead (samples already on the track minus
        // the playback head). Duration comes from the live stream's actual sample rate.
        val sherpa = tts as? SherpaTts
        val sr = sherpa?.streamSampleRate ?: 0
        val now = android.os.SystemClock.uptimeMillis()
        val played = try { sherpa?.playedSamples() ?: 0 } catch (_: Throwable) { 0 }
        val audibleAt: Long
        val durationMs: Long
        synchronized(cursorLock) {
            audibleAt = LatencyStats.audibleSegmentStart(now, segmentSamplesOnTrack, played, sr)
            durationMs = if (sr > 0) samples * 1000L / sr else 0L
            segmentSamplesOnTrack += samples
            val sep = if (spokenSb.isNotEmpty()) 1 else 0
            chunkStats.add(Pair(text.length + sep, samples))
            if (sep == 1) spokenSb.append(' ')
            spokenSb.append(text)
        }
        LatencyStats.pushSpeechSegment(audibleAt, durationMs, turnSpeechEndAt)
        if (audioStartedAt == 0L) audioStartedAt = now
    }

    /** The transcript in the cursor's index space: every phrase already handed to the
     *  voice, plus the tail that is still accumulating toward its sentence boundary
     *  (the display dims everything at/after [speechCursor], so the tail reads as
     *  "coming, not yet said"). */
    fun transcriptText(): String {
        val head = synchronized(cursorLock) { spokenSb.toString() }
        val tail = synchronized(sLock) { sAccum.toString() }.trim()
        return when {
            tail.isEmpty() -> head
            head.isEmpty() -> tail
            else -> "$head $tail"
        }
    }

    /** Chars of [transcriptText] the voice has ACTUALLY uttered.
     *  -1 = no speech lock available (a non-sample-accounted engine, i.e. system TTS):
     *  the display falls back to showing the text plainly, as it always has. */
    fun speechCursor(): Int {
        if (tts !is SherpaTts) return -1
        frozenChars?.let { return it }
        // Nothing has reached the voice yet (still thinking / tool-calling, or a
        // text-only settle that never speaks): no lock, so the display keeps painting
        // plainly exactly as it always has. Once the voice HAS said something this
        // turn, hold that position instead of handing the surface back — a momentary
        // "no active utterance" is not permission to reveal the whole reply.
        if (audioStartedAt == 0L) return if (revealedChars > 0) revealedChars else -1
        return liveCursor()
    }

    /** Sample the playback head and run it through the pure cursor. */
    private fun liveCursor(): Int {
        val engine = tts as? SherpaTts ?: return revealedChars
        val head = try { engine.playedSamples() } catch (_: Throwable) { 0 }
        if (head > 0) headEverMoved = true
        val since = if (audioStartedAt == 0L) 0L else android.os.SystemClock.uptimeMillis() - audioStartedAt
        // PlaybackClock: trust the head; only a head that has NEVER advanced falls back
        // to the wall clock (some HALs report 0 for the life of a short track).
        val samples = PlaybackClock.samples(head, headEverMoved, since, engine.streamSampleRate)
        val cursor = synchronized(cursorLock) { SpeechCursor.of(chunkStats) }
        // 0.9.0 FIELD: a synthesis gap is not speech. Between chunks the head keeps
        // advancing while nothing new is registered, so `charsSpoken` answers "past the
        // end = everything registered" — and because revealedChars is monotonic, one
        // such tick pinned the reveal to the end of the reply for the rest of it: the
        // text jumped, the tracer had nothing left to trace, and the audio carried on
        // correctly underneath (field 2026-10-20). Hold the last honest position and
        // wait for the next chunk to be registered.
        if (cursor.isOverrun(samples)) {
            if (!gapHoldLogged) { gapHoldLogged = true; VoxLog.d("event=reveal-hold reason=synthesis-gap samples=$samples of=${cursor.totalSamples}") }
            return revealedChars
        }
        gapHoldLogged = false
        val chars = cursor.charsSpoken(samples)
        if (chars > revealedChars) revealedChars = chars   // monotonic: the reveal never rewinds
        return revealedChars
    }

    /** 0.5.0-previewB: the REAL voice amplitude right now (playback-head RMS, 0..1).
     *  0 for engines with no sample accounting (system TTS) and whenever nothing is
     *  playing — the presence motion then simply has no amplitude to dance to, which
     *  is the truth, rather than the hardcoded level it used to be given. */
    fun speechLevel(): Float {
        val engine = tts as? SherpaTts ?: return 0f
        return try { engine.speechLevel() } catch (_: Throwable) { 0f }
    }

    /** true once a cancel (hush/barge/stop) froze the reveal — the tail was never said,
     *  so the display must leave it dim instead of completing the sentence for the entity. */
    fun speechFrozen(): Boolean = frozenChars != null

    /** #243: the reply as a record — the assembled text of the live turn and whether it was done. */
    @Volatile private var liveReply: Pair<Long, String> = 0L to ""
    @Volatile private var liveReplyDone = 0L
    private val resumeSlot = Resume.Slot()

    /** #223: the transcript keeps what was heard. Only when the voice was the channel and a
     *  reply was live: a cut with speech off leaves the written reply as what was "said". */
    private fun reportCut() {
        if (!AlphaGate.allows(context, AlphaGate.FeatureSet.PRESENCE)) return   // new behaviour: Alpha only
        if (!speakEnabled() || !(turnInFlight || speaking || frozenChars != null)) return
        val heard = frozenChars?.let { n -> synchronized(cursorLock) { spokenSb.toString() }.take(n) }.orEmpty()
        main.post { listener?.onReplyCut(heard) }
    }

    /** #243: a voice barge leaves a mark the next voice turn picks up; anything else clears it. */
    private fun markInterruption(reason: String) {
        if (reason !in Resume.BARGE_REASONS || !AlphaGate.allows(context, AlphaGate.FeatureSet.PRESENCE)) {
            resumeSlot.clear(); return
        }
        val (gen, assembled) = liveReply
        val spoken = synchronized(cursorLock) { spokenSb.toString() }
        val heardChars = frozenChars ?: 0
        val mark = Resume.mark(spoken, heardChars, if (gen == replyGen) assembled else "",
            liveReplyDone == replyGen, android.os.SystemClock.uptimeMillis())
        resumeSlot.put(mark)
        if (mark != null) VoxLog.d("event=resume-mark reason=$reason heardChars=${mark.heard.length} " +
            "unsaidChars=${mark.unsaid.length} finished=${mark.finished}" +
            (if (logTranscripts()) " cut=\"…${mark.heard.takeLast(40)}\"" else ""))
    }

    /** Cancel (hush/barge/stop): capture where the voice actually got to and hold it. */
    private fun freezeCursor(reason: String) {
        if (frozenChars != null) return
        if (audioStartedAt == 0L) return   // cut before a single word was voiced: no lock to hold
        val at = liveCursor()
        frozenChars = at
        // #202: one of the three lines that decide a truncation report, so it is in the shared
        // log by default — it was dd(), so the exported log the issue asks for never had it.
        VoxLog.d("event=reveal-freeze gen=$replyGen reason=$reason chars=$at of=${synchronized(cursorLock) { spokenSb.length }}" +
            speechEnvFields("gen$replyGen"))
    }

    private fun bumpSpeakLevel() {
        // The avatar's speaking level follows real deltas; armed briefly for the voice animation.
        speakerPulse = 1f
        main.postDelayed({ speakerPulse = 0.5f }, 220)
    }
    @Volatile private var speakerPulse = 0f

    @Volatile private var glueSpeaking = false
    // 0.9.1: the capture loop drops frames while glue plays and for [erEchoSkipMs] after
    // it ends. The ER greeting plays before any turn exists, so the half-duplex gate is
    // not yet closed and the loop would otherwise transcribe the being's own greeting.
    private val glueWindow = GlueWindow()
    /** The glue playing is a mid-run aside: the reply's first audio cuts it without waiting. */
    @Volatile private var glueCutAtHandoff = false
    /** The glue line has reached the speaker (its TTS start callback fired). A beat that is
     *  still synthesizing when the reply is ready is abandoned, not waited for. */
    @Volatile private var glueAudible = false
    /** How long the mind's first audio waits for a soul beat to finish before cutting it. */
    private val HANDOFF_WAIT_MS = 1200L
    // Streaming TTS: speak the reply as it streams (sync with the crawl), not after the
    // whole response lands. A worker plays sentence-chunks sequentially.
    private val sAccum = StringBuilder()
    /** #651: the sentence-aware chunker for chunk-profiled engines (Supertonic). Legacy
     *  [StreamTextChunker] remains for Piper until its own profile lane lands. */
    private val sChunker = SpeechChunker(TtsProfiles.SUPERTONIC)
    private var sChunkProfile: TtsProfile? = null
    /** #240: a queued sentence, stamped with the reply it belongs to. */
    private class Chunk(val gen: Long, val text: String)
    private val sQueue = java.util.ArrayDeque<Chunk>()
    /** Regression path 5 ([RetireWitness]): chunks queued for this stream since it began. Under sLock,
     *  and reset **wherever `sQueue` is cleared** — the start of a stream and the close path both do,
     *  and a counter that survives one of them reports a cut reply as a lost phrase. */
    private var sQueued = 0
    private val sLock = Object()
    @Volatile private var sClosed = false
    // R1 single-owner retirement: done=true with ok text marks the queue FINAL (no
    // more chunks arrive) WITHOUT closing anything. The worker drains what remains
    // and — only on the natural (sFinal && queue empty) exit — closes the stream
    // itself. sClosed stays the abort/cancel semantics. Both mutated only under sLock.
    @Volatile private var sFinal = false
    private var sDone = java.util.concurrent.CountDownLatch(1)
    @Volatile private var sRunning = false
    // #44's time-based partial flush is gone: the 30-char cap emits punctuation-light
    // text without waiting for a terminator, and a wall-clock cut made the boundaries
    // depend on delta arrival again (the bug class StreamTextChunker removes).

    /** The streaming-reply guard condition, in ONE place: a glue one-shot is forbidden
     *  only once the reply has actually BEGUN producing output, because that is when a
     *  glue's play() would replace streamTrack and reset streamWritten mid-reply (the
     *  0.6.5 note in [speakGlue]).
     *
     *  0.8/M3 narrowing: this used to be `streamed && !sClosed && (sRunning || sFinal)`
     *  alone — but streamBegin() runs at turn SUBMIT, before a single token exists, so
     *  the guard read "the reply is live" for the ENTIRE mind-work window. The 09-10
     *  field log shows that window at 10.5s in a normal turn and 79s in the stalled one,
     *  and the soul was silent for all of it: `er-glue-reject reason=streaming-reply-live`
     *  fired five times in one tool-heavy turn. firstTextLatch is the honest edge — it is
     *  set on the first text delta, immediately before the text reaches the stream.
     *
     *  Residual risk, stated rather than hidden: a glue that starts within a tick of the
     *  first delta can still be playing when chunk 1 is handed to the track, which drops
     *  that chunk. The blast radius is the first chunk — the 0.6.5 fence-reopen recovers
     *  the rest — and clips (the default presence mode) were never affected at all
     *  because ErClips owns a private track and touches neither the fence nor streamWritten. */
    private fun streamingReplyLive() =
        streamed && !sClosed && (sRunning || sFinal) && firstTextLatch && !toolGapAllowsGlue()

    /** Presence may speak at all right now: enabled, voice on, live voice turn, no card/cancel. */
    private fun presenceGateOpen(): Boolean =
        presenceSpeechAllowed() && erActive && erMindLive

    /** The host's narration guard: Presence on, voice on, turn live, not cancelled, no card. */
    fun presenceSpeechAllowed(): Boolean =
        erPresenceOn && turnInFlight && !genCancelled && !approvalPending() && shouldSpeak()

    /** True while pre-tool reply audio or a queued/synthesizing reply chunk still owns the floor. */
    private fun replyFloorBusy(): Boolean {
        if (streamWorkerBusy) return true
        if (synchronized(sLock) { sQueue.isNotEmpty() }) return true
        if (!speaking) return false
        if (!streamed) return true
        return (tts as? SherpaTts)?.streamAudible() == true
    }

    /**
     * May a Presence line take the floor in the current tool gap? One pure rule: open gap,
     * Presence/voice on, live uncancelled turn, no approval card, and the pre-tool reply
     * chunk finished (not queued, synthesizing, or audible).
     */
    private fun toolGapAllowsGlue(): Boolean = toolGap.deliveryAllowed(
        presenceOn = erPresenceOn,
        voiceOn = shouldSpeak(),
        turnLive = turnInFlight && erActive && erMindLive,
        cancelled = genCancelled,
        approvalWaiting = approvalPending(),
        replyBusy = replyFloorBusy(),
    )

    /** The live gate handed to [ErPresence] (tick clips, fillers and cadence). */
    private fun presenceMaySpeak(): Boolean =
        presenceGateOpen() && !(toolGap.isOpen() && replyFloorBusy())

    /** Re-open the streaming reply's fence/track after a glue line when no reply chunk claimed it. */
    private fun reopenReplyStreamAfterGlue() {
        if (!streamed || sClosed) return
        resetSegmentTrackClock()
        try { (tts as? SherpaTts)?.startStreaming() } catch (_: Throwable) {}
        VoxLog.er("event=er-fence-reopen after-glue")
    }

    /**
     * 0.8/M2.2: would [speakGlue] reject a non-critical glue right now?
     *
     * Exposed so a caller can avoid GENERATING narration that the guard will only
     * throw away. From the 09-10 field log: an email turn fired five tool events,
     * each spawning a full Gemma render (uncontended cost ~2.2-3.2s, serialized on
     * one engine, measured at 18221ms and 24401ms wall time) — and every one of them
     * was rejected here because the reply was already live. The generations were pure
     * waste: GPU time, battery, and contention with the being's own render loop.
     *
     * Mirrors [speakGlue]'s guards exactly — one condition, not a second copy.
     */
    fun glueBlocked(): Boolean =
        !shouldSpeak() || (speaking && !toolGapAllowsGlue()) || streamingReplyLive()

    /**
     * #156: will this turn be voiced? The cue layer asks before playing the
     * "reply ready" cue — when speech follows, the voice IS the signal, and a cue must
     * never run into TTS (D7). Read-only; it changes no turn behaviour.
     */
    fun voiceWillSpeak(): Boolean = shouldSpeak()

    /** Speak low-priority Gemma "phone-call glue" (acknowledgment/narration).
     *  Preempted by the authoritative Hermes reply (see speak). If the controller
     *  isn't in a reply, this just voices the presence glue. */
    fun speakGlue(raw: String, critical: Boolean = false, source: String = "unspecified",
                  onPlayed: (() -> Unit)? = null, onDone: (() -> Unit)? = null) {
        // Field-2: the boundary. A mood marker (`<<CALM>>`, `{calm}`, `[CALM]`, …) leading any
        // line never reaches TTS or the transcript — everything below sees the cleaned words.
        val text = VoiceMood.clean(raw).second.trim()
        if (text.isBlank()) return
        // 0.8/M3: RECORD the glue text and its source. The 09-10 field session produced a
        // 60-character spoken line during the mind-work window that matched no ErFillers
        // entry, and the log could not say who had spoken it — the text was never written.
        // That turned a bug into a mystery. One line here turns "something spoke" into
        // "this spoke, from here". L5 (0.9.1 review): the text is NOT only app-generated —
        // Gemma's acknowledgements and narration are written from the caller's words
        // ("checking your bank balance") — so it rides the log_transcripts backstop like
        // every other line that carries what was said. Source and length always log.
        if (text != raw.trim()) VoxLog.er("event=er-glue-marker stripped source=$source")
        VoxLog.er("event=er-glue source=$source critical=$critical chars=${text.length} " +
            "text=${if (logTranscripts()) text.take(120) else "<hidden>"}")
        // M2 (0.9.1 review): D29's false-action-claim guard, on EVERY lane. It used to run
        // only in the working lane and the beat opener, so the tool narration ("I've deleted
        // that for you", rendered the moment a tool starts), the soul's own answer and the
        // greeting were spoken unchecked. Every Presence line funnels through here, so the
        // guard sits once, before the repeat guard and the arbiter. Nothing the glue says is
        // backed by the mind, so no lane — critical included — may claim a result.
        if (ErSoulTurn.claimsResult(text)) {
            VoxLog.er("event=er-glue-reject reason=result-unbacked source=$source")
            return
        }
        // 0.8/M3c: the SAME-TEXT guard. The 09-10 field session spoke ONE sentence seven times
        // in thirty-nine seconds through the per-tool-event narration path. The defect was never
        // the count of utterances — a person says three different things while working — it was
        // that they were identical and blind to time. Critical (safety/clarify) lines bypass it.
        val nowGlue = android.os.SystemClock.uptimeMillis()
        synchronized(recentGlue) {
            recentGlue.removeAll { nowGlue - it.second > ErSoulTurn.REPEAT_WINDOW_MS }
            if (!critical && ErSoulTurn.isRepeat(text, recentGlue, nowGlue)) {
                VoxLog.er("event=er-glue-reject reason=repeat source=$source")
                return
            }
            recentGlue.add(text to nowGlue)
        }
        if (!shouldSpeak()) return   // voice channel closed (or voice toggle off)
        // The authoritative reply has precedence — never talk over active reply audio. A tool
        // gap is the exception once the pre-tool chunk has finished and the worker is waiting.
        if (speaking && !toolGapAllowsGlue()) return
        // 0.6.5 (the field silence bug): while the streaming worker is actively
        // writing the reply's chunks, a glue one-shot is FORBIDDEN — SherpaTts
        // one-shot play() REPLACES streamTrack and resets streamWritten mid-reply,
        // which loses the playback head: the reply's remaining chunks write into
        // a corrupted track and the answer is silent (text renders, no audio).
        // The fillers must yield to a reply that has STARTED being voiced. The
        // one-shot speak() of the reply (non-streaming leg) sets speaking=true
        // first, which already blocks glue above; this covers the streaming leg.
        val streamingReplyLive = streamingReplyLive()
        if (streamingReplyLive && !critical) {
            VoxLog.er("event=er-glue-reject reason=streaming-reply-live")
            return
        }
        // ER Phase 6: the arbiter owns the P3 admission (and P2's preempt of a
        // P3). Non-ER or plain glue keeps today's behavior: stopTts + play.
        val erOn = presenceActive
        if (erOn) {
            val current = if (glueSpeaking) ErArbiter.Priority.P3_FILLER else null
            val request = if (critical) ErArbiter.Priority.P2_SOUL_CRITICAL else ErArbiter.Priority.P3_FILLER
            val d = ErArbiter.arbitrate(current, request)
            ErTelemetry.arbiter(d)   // Phase 8: the double-talk watch
            VoxLog.er("event=er-arbiter current=${current ?: "silence"} request=$request outcome=${ErArbiter.outcomeOf(d)}")
            when (d) {
                is ErArbiter.Decision.Reject -> return
                is ErArbiter.Decision.Preempt -> stopTts()   // cut the P3, play below
                is ErArbiter.Decision.Play -> {}
            }
        } else {
            // One voice at a time (pre-ER behavior): stop any in-flight glue
            // before the new one so we never get two concurrent TTS.
            stopTts()
        }
        // A tool-gap line may replace the reply's idle track. Record the ownership handoff so
        // the glue's completion re-opens the stream if no reply chunk arrives first.
        val detachReplyTrack = replyFloor.glueStarted()
        if (detachReplyTrack) {
            stopTts()
            VoxLog.er("event=er-audio-detach reason=tool-gap-glue source=$source")
        }
        glueSpeaking = true
        glueAudible = false
        glueSource = source
        glueCutAtHandoff = source == SOURCE_WORKING || source == SOURCE_WAIT || toolGap.isOpen()
        // #223: every line the presence layer actually voices is conversation, in the
        // order it was said. This is the one funnel all of them pass through (soul answer,
        // beat, working aside, filler, greeting, tool narration), so the transcript cannot
        // drift from what the caller heard. State changes never come through here — and
        // must not: the transcript records speech, it does not narrate states.
        main.post { listener?.onPresenceSpoke(text, source) }
        main.post {
            val seq = speakSeq.incrementAndGet()
            // D30: [onPlayed] fires from the TTS start callback — the line is audible — so a line
            // dropped anywhere after this point (a stop during synthesis, no engine) is never
            // recorded as heard.
            val took = ttsHost?.speak(text, {
                // B1: the caller can hear it now, so the mind may be told about it.
                lastHeardLine = text
                lastHeardSource = source
                if (speakSeq.get() == seq) glueAudible = true
                noteFirstSound("glue:$source")
                try { onPlayed?.invoke() } catch (_: Throwable) {}
            }) { _ ->
                // The utterance is over (spoken, or cut). This is when a handoff that must
                // not cut the line may tear down; TTS start is too early (H1).
                try { onDone?.invoke() } catch (_: Throwable) {}
                if (speakSeq.get() == seq) {
                    glueSpeaking = false
                    if (source == SOURCE_WAIT) waitLineTailUntil = android.os.SystemClock.uptimeMillis() + WAIT_LINE_TAIL_MS
                    // 0.6.5: the REOPEN. A glue's stopTts() (arbiter Preempt / the
                    // one-voice rule) closes the fence, which is the reply's
                    // streamChunk gate. When a glue ends and a streamed reply is
                    // still open, re-open the fence — the reply owns the track
                    // between fillers.
                    // ReplyFloor says whether a reply chunk already claimed the track: once the
                    // worker's handoff wrote a chunk, a late glue completion must not reset it.
                    if (replyFloor.glueFinished()) reopenReplyStreamAfterGlue()
                }
            } ?: false
            if (!took) {
                // #373: nothing could speak the line (the host logged which engine and why).
                // Release the glue latch so the next line is not refused by our own gate.
                glueSpeaking = false
                // There is no utterance to finish; settle the caller's continuation now
                // rather than making a handoff wait for the fallback bound.
                try { onDone?.invoke() } catch (_: Throwable) {}
                if (replyFloor.glueFinished()) reopenReplyStreamAfterGlue()
                VoxLog.er("event=er-glue-skip source=$source reason=no-engine")
            }
        }
    }

    /**
     * The first sound the caller could hear since they stopped talking, from any source — the
     * thinking cue (the host calls this when the cue went to the speaker, not as a vibration),
     * a glue line at its TTS start, the reply's first audible write. Once per turn, and only
     * while the turn is live, so a later aside never reports against an old anchor.
     */
    fun noteFirstSound(by: String) {
        if (firstSoundPushed || !(turnInFlight || speaking)) return
        val se = turnSpeechEndAt
        val now = android.os.SystemClock.uptimeMillis()
        firstSoundPushed = true
        if (se > 0L && now > se) LatencyStats.pushSpeechToFirstSound(now - se, by)
    }

    private fun speak(text: String, gen: Long) {
        val host = ttsHost
        // #373: a stale completion (an utterance this speak replaced) must not clear the
        // state of the one that is playing now — that race is how a live reply ends up
        // with `speaking=false` and the mic gate reopened mid-sentence.
        val seq = speakSeq.incrementAndGet()
        glueSpeaking = false      // Hermes preempts Gemma
        stopTts()                 // cut any in-flight glue so the reply isn't truncated
        // 0.6.5: the one-shot speak() REPLACES streamTrack + resets streamWritten.
        // If a streamed turn is open (its worker will keep writing chunks into
        // the OLD track object), that's the silent-reply corruption. Close the
        // stream first so the worker exits cleanly; the one-shot owns the floor.
        if (streamed) stopStreaming()
        resetSegmentTrackClock()
        speaking = true
        listener?.onState("speaking")
        val took = host?.speak(text, { noteFirstSound("reply-oneshot") }) { _ ->
            if (speakSeq.get() == seq) {
                speaking = false
                // #28: the TTS completion callback runs on the engine thread; the
                // listener must be dispatched on the main thread per the contract.
                main.post {
                    listener?.onState("idle")
                    endReply(gen, ReplyLedger.End.DONE)   // #240: the one-shot reply's end event
                    releaseTurnGate(gen, "speak-done")   // release the realtime loop's speak-gate after speech finishes
                }
            }
        } ?: false
        if (!took) {
            // #373: no engine can speak this reply (reported by the host with its reason).
            // The call continues text-only — never hang the "speaking" state (#330).
            speaking = false
            listener?.onState("idle")
            endReply(gen, ReplyLedger.End.DONE)   // #240 rule 1: a completed reply still ends once
            releaseTurnGate(gen, "no-engine")   // no speech will run -> release the loop's speak-gate
        }
        // B1: barge-in needs no delayed arm here — the capture loop's single-capture
        // drain is already running and starts its checks after the playback grace
        // window (barge_grace_ms) once `speaking` flips true.
    }

    private fun bargeIn() {
        // #B1.5: never interrupt when no turn/speech is actually live — closes the
        // race where a playback watch fired barge-in while speaking had already gone
        // false (a duplicate release that chopped the NEXT listen).
        if (!turnInFlight && !speaking) {
            VoxLog.d("event=barge-in ignored reason=state turnInFlight=$turnInFlight speaking=$speaking")
            return
        }
        speaking = false
        listener?.onLog(CUT_BARGE)
        listener?.onState("listening")
        // ER Phase 4: a barge cuts the presence loop with everything else —
        // the user's voice outranks the soul's fillers too.
        if (erActive) { erActive = false; erPresence.stop("barge") }
        if (!erMindLive) {
            // Presence off (or a non-voice turn): today's behavior, unchanged.
            genCancelled = true
            // #D1: ONE synchronous silence path — the gate release lands here, on main,
            // immediately after the barge decision (not queued behind TTS callbacks).
            silenceAll("barge-in")
            return
        }
        // ER Phase 5 (semantic barge scope): the FILLER and the PLAYBACK cut
        // above (presence.stop + this silence of the speaking path). Whether the
        // MIND's stream also cancels is semantic — fire-and-hold: transcribe the
        // interrupting speech (already captured by the drain into erBargeSeg),
        // classify, THEN decide. The physical cut was instant; the semantic
        // decision follows on the executor (the mind keeps streaming meanwhile —
        // its deltas just have nowhere to play, which is exactly the design).
        // 0.6.2: erSemanticBarge=false (Settings) restores the pre-ER always-cancel.
        if (!erSemanticBarge) {
            VoxLog.er("event=er-barge verdict=cancel_mind reason=semantic-toggle-off")
            genCancelled = true
            silenceAll("er-barge-toggle-off")
            return
        }
        val segSnapshot = synchronized(erBargeSeg) {
            val snap = erBargeSeg.toFloatArray()
            erBargeSeg.clear()
            snap
        }
        val myGen = turnGen
        VoxLog.er("event=er-barge-fire hold=staged frames=${segSnapshot.size} gen=$myGen")
        execSubmit barge@{
            val raw = try {
                if (segSnapshot.size >= 16000 * 300 / 1000) stt?.transcribeWhole(segSnapshot, 16000)?.trim() else null
            } catch (_: Throwable) { null }
            // Fix 2: the classifier reads a validated transcript too — a hallucinated
            // "(buzzing)" / looped phrase is no utterance (null → HOLD, the safe side).
            // speechMs unknown here (-1): only the text-shape rules apply.
            val said = raw?.let { (TranscriptValidator.validate(it, -1L, -1L) as? TranscriptValidator.Verdict.Accept)?.text }
            val verdict = ErBargeGate.decide(said, AppLocale.current(context))
            ErTelemetry.barge(verdict)   // Phase 8: the false-cancel rate
            VoxLog.er("event=er-barge-verdict gen=$myGen text=${if (logTranscripts()) (said ?: "").take(80) else "<hidden>"} verdict=$verdict")
            main.post {
                // Re-check the turn is still live and un-superceded before acting.
                if (myGen != turnGen || !turnInFlight) return@post
                when (verdict) {
                    ErBargeGate.Verdict.CANCEL_MIND -> {
                        genCancelled = true
                        silenceAll("er-barge-cancel")
                    }
                    ErBargeGate.Verdict.HOLD_MIND -> {
                        // The mind keeps working. The soul acknowledges in-register
                        // (P3, cuttable by a real barge); the gate returns to listening.
                        // 0.6.2: witness the release as a HOLD so the reply's settle
                        // doesn't mistake it for a cancel (the HOLD-drop fix).
                        erHoldReleasedGen = myGen
                        // F3 (2026-11-04 review): a hold with WORDS is not a backchannel. The
                        // reviewer's field case — a re-ask, a correction, a follow-up spoken
                        // during a 20-second lookup — used to be discarded here. It is queued
                        // as the next turn instead; only the patient caller ("mm-hm") is
                        // absorbed, which is what a hold is for.
                        if (ErBargeGate.carries(said, AppLocale.current(context))) {
                            val queued = pendingTurn.offer(said, android.os.SystemClock.uptimeMillis())
                            VoxLog.er("event=er-pending gen=$myGen queued=$queued reason=hold chars=${said?.length ?: 0}")
                        } else if (erPresenceOn) {
                            erPresence.onUserUtterance(said ?: "okay", android.os.SystemClock.uptimeMillis(), AppLocale.current(context))
                        }
                        releaseTurnGate(myGen, "er-barge-hold")
                    }
                }
            }
        }
    }

    /** #D1 ONE silence path for every cut (bargeIn / hush / endCall-stop):
     *  stopTts() -> stopStreaming() -> cancelStream -> releaseTurnGate(gen, reason),
     *  all SYNCHRONOUS on the caller's thread. stopTts() closes the SherpaTts fence
     *  so streamChunk() returns false and the stream worker breaks out (no playback
     *  resurrection); stopStreaming() closes the worker's queue; cancelStream aborts
     *  the SSE turn. msSinceBarge is the main-queue latency from the barge decision
     *  (event=barge-in) to this cut — the gate release must land <150ms after it. */
    private fun silenceAll(reason: String) {
        // #240: the cancel is ISSUED here; the stop signal is this call, not any later ack.
        // Measure from the instant the cancel is issued to the instant the track is paused.
        val cancelAt = android.os.SystemClock.uptimeMillis()
        val bargeAt = bargeDecisionAt
        bargeDecisionAt = 0L
        // 0.5.0-A: hold the reveal at what the voice ACTUALLY said before the cut —
        // read the playback head while the track is still alive (stopTts tears it
        // down). The unspoken tail is never revealed: you don't show words the entity
        // was interrupted before saying.
        freezeCursor(reason)
        markInterruption(reason)
        reportCut()
        stopTts()
        // #240: playback stops HERE, at the cancel — the track is paused inside stopTts — not
        // at any later acknowledgement; this is the cancel-to-silence figure.
        val silentMs = android.os.SystemClock.uptimeMillis() - cancelAt
        stopStreaming()
        currentStream?.let { try { session.cancelStream(it) } catch (_: Exception) {} }
        currentStream = null
        endReply(replyGen, ReplyLedger.End.CANCELLED, reason)
        VoxLog.d("event=tts-stop reason=$reason msSinceBarge=${if (bargeAt > 0L) android.os.SystemClock.uptimeMillis() - bargeAt else 0L} cancelToSilenceMs=$silentMs gen=$replyGen" +
            speechEnvFields("gen$replyGen"))
        releaseTurnGate(turnGen, reason)
    }

    /** #235: end utterance [segId] on the live stream with only the audio the partial worker
     *  has not fed. The worker hands a slice over before it feeds it, so wait (bounded) for
     *  it to land first; if it does not, or the stream cannot finish, decode the clip whole —
     *  the old path, slower but never wrong. */
    private fun finishLive(live: LiveStt, segId: Long, seg: List<Float>, fed: Int, sr: Int): String? {
        val until = android.os.SystemClock.uptimeMillis() + 2_000L
        while (partialRunning && android.os.SystemClock.uptimeMillis() < until) android.os.SystemClock.sleep(5L)
        val text = if (partialRunning) null
            else try { live.finishLive(segId, seg.subList(fed, seg.size).toFloatArray(), sr) } catch (e: Throwable) { VoxLog.e("transcribe: ${e.message}"); null }
        if (text != null) return text
        VoxLog.w("event=stt-live-fallback seg=$segId reason=${if (partialRunning) "worker-busy" else "finish-failed"}")
        return try { stt?.transcribeWhole(seg.toFloatArray(), sr) } catch (e: Throwable) { VoxLog.e("transcribe: ${e.message}"); null }
    }

    private fun releaseTurnGate(gen: Long, reason: String) {
        if (gen != turnGen) { VoxLog.w("event=gate-release result=stale gen=$gen current=$turnGen reason=$reason"); return }
        // Not a warning. On hangup the turn has usually released the gate already, so a duplicate
        // is the expected path, not an anomaly. This was logging at W on every hangup — noise in
        // exactly the logs we read for field evidence.
        if (!voiceState.release()) { VoxLog.d("event=gate-release result=duplicate gen=$gen reason=$reason"); return }
        try { turnDone.countDown() } catch (_: Throwable) {}
        VoxLog.d("event=gate-release gen=$gen reason=$reason")          // (audit's epoch= dropped — private)
        // T3 phantom-turn guard (log honesty): a mid-generation endCall/hangup releases
        // with outcome=stop, and stop()'s voiceState.reset() clears the duplicate latch —
        // so the stream abort's reply-error/stream-error settle for the SAME gate epoch
        // could otherwise re-emit a second event=turn (session_turns double-count) for a
        // turn the user never heard. Exactly one event=turn per settled epoch, so
        // session_turns keeps counting real completed or interrupted turns only.
        val settledEpoch = voiceState.epoch()
        if (settledEpoch == lastTurnLoggedEpoch) { VoxLog.dd("event=turn-skip gen=$gen epoch=$settledEpoch reason=$reason (already settled)"); return }
        lastTurnLoggedEpoch = settledEpoch
        LatencyStats.log("turn", reason, gen)
        // 0.8/M1: the presence counters, every N turns while the layer runs. Before
        // this the Phase-8 instrumentation had ZERO emit sites — every claim about
        // Presence was an impression. This is the line that makes the delta falsifiable.
        if (presenceActive && ErTelemetry.shouldEmit()) VoxLog.er(ErTelemetry.line())
        // F3: this turn is over for the caller. If words were queued while it ran, they are the
        // next turn — posted, so they start after this release is complete on every path.
        main.post { runPendingTurn() }
    }

    /**
     * F3 (2026-11-04 review): submit the queued utterance, if any, now that the previous turn
     * has settled. Called from [releaseTurnGate] (the moment the floor is free) and never while
     * a turn is still in flight: the words wait for the mind to finish, they do not interrupt it.
     *
     * The queue is one slot and [PendingTurn] expires it, so a long stall cannot make the phone
     * answer a question the caller has forgotten. A turn the caller starts themselves clears
     * the slot first — their own words are newer than the queued echo (see runStreamedTurn).
     */
    private fun runPendingTurn() {
        if (stopped || !listening) return
        // The floor must be free in BOTH senses: no mind turn, and no voice still playing (the
        // HOLD path releases the gate while the mind keeps working, and the reply's tail outlives
        // the stream loop). Retry shortly rather than dropping the words; the slot expires itself.
        if (!PendingTurn.floorFree(turnInFlight, speaking, glueSpeaking, streamed && !sClosed)) {
            if (pendingTurn.pending() && !pendingFlushScheduled) {
                pendingFlushScheduled = true
                main.postDelayed({ pendingFlushScheduled = false; runPendingTurn() }, PENDING_RETRY_MS)
            }
            return
        }
        val queued = pendingTurn.take(android.os.SystemClock.uptimeMillis()) ?: return
        VoxLog.er("event=er-pending gen=$turnGen submitted=true chars=${queued.length}")
        runStreamedTurn(queued, turnGen, fromVoice = true)
    }

    private fun stopTts() { try { tts?.stop() } catch (_: Exception) {} }

    /** User "hush": stop the current reply + cancel the stream; the half-duplex
     *  loop is released back to listening. Bound to the presence tap (tap = STOP). */
    fun hush() {
        speaking = false
        // ER Phase 4: hush cuts the presence loop with everything else (tap = STOP
        // outranks the soul's fillers, exactly like a barge does).
        if (erActive) { erActive = false; erPresence.stop("hush") }
        // #D1: the same single silence path as barge/endCall (fence + worker break
        // + synchronous gate release).
        silenceAll("hush")
        listener?.onLog(CUT_HUSH)
        if (listening) listener?.onState("listening")
    }

    /** C3 focus-loss pause (owner: MainActivity — its AUDIOFOCUS_LOSS hook). Silences
     *  the current reply/stream through silenceAll (the ONE cancel path — not new stop
     *  logic) and parks the mic: the capture loop holds closed until the flag clears.
     *  The foreground service + call are NOT stopped (the user can re-accept the call
     *  later with one tap; an interrupted reply is NOT auto-resumed on GAIN). */
    fun pauseForFocusLoss() {
        focusPause = true
        silenceAll("focus-loss")
    }

    /** C3 focus-loss resume (owner: MainActivity — its AUDIOFOCUS_GAIN hook). Clears
     *  the pause so the armed loop re-opens the mic for a FRESH turn window. The old
     *  reply was already cut by pauseForFocusLoss's silenceAll and stays cut. */
    fun resumeFromFocusLoss() {
        focusPause = false
        if (listening) listener?.onState("listening")
    }

    private fun speakEnabled() = context.getSharedPreferences("hv", android.content.Context.MODE_PRIVATE).getBoolean("speak_responses", true)

    /** WS4a: open/close the voice channel. The host drives it: a call / live voice
     *  line opens it (true); no call closes it (false) so replies are text-only. */
    fun setVoiceChannelOpen(open: Boolean) { voiceChannelOpen = open }
    private fun shouldSpeak(): Boolean = voiceChannelOpen && speakEnabled()


    /**
     * K1 (0.5.2) — THE ROOT CAUSE OF THE FALSE 401.
     *
     * The gateway key is stored ENCRYPTED at rest (SecureStore, AES/GCM: the pref
     * value is "ivB64:ctB64"), and every LIVE path resolves it before use —
     * MainActivity.storedKey(), the Settings test, onboarding, all of them go
     * through GatewayKey.resolve(stored, SecureStore::decrypt) and hand the
     * session the PLAINTEXT key.
     *
     * The conn-test probe did not. It read the raw pref and sent
     * `Authorization: Bearer ivB64:ctB64` — ciphertext as a credential. The gateway
     * answered 401, correctly, to a request no live turn ever makes. That is the
     * field log's `conn-test: verdict=auth ping=401 stream=-1` followed by turns
     * that stream perfectly: two different credentials, one of them never valid.
     *
     * So the probe now resolves the key exactly like the live path does. One
     * source of truth for the credential; the probe and the stream can no longer
     * disagree about WHAT they are sending.
     */
    private fun gatewayKey(): String =
        GatewayKey.resolve(prefString("key", ""), SecureStore::decrypt)

    /**
     * ONE probe of the gateway, as two legs: a GET /v1/models ping and (optionally) a
     * POST /v1/responses stream-off probe (no input — M2: the probe never makes the
     * entity generate). Returns the classified outcome — reachable and
     * ready, reachable and cold, reachable and rejecting the key, or genuinely
     * unreachable — instead of a bare boolean pair.
     *
     * BLOCKING, and it must be: HTTP on the caller's thread. Every caller in the app
     * goes through [testConnectionAsync], which is the actual 0.5.1 fix — the old
     * Settings path called this work straight from the click handler, so Android threw
     * NetworkOnMainThreadException before a byte moved, and because that exception
     * carries no message the log said `ping=false(unknown) stream=false(unknown)`: a
     * failure verdict for a test that never ran.
     *
     * [includeStream] = false is the light dial the main screen uses (ping only).
     * The heavy dial adds the POST leg — but neither dial ever fires a real model
     * turn (M2): the POST is a stream-off, no-input probe, reachability + auth only.
     */
    fun probeConnection(includeStream: Boolean): ConnectionPhase.Probe {
        // Capture the profile and connection generation ONCE, at probe start. Both legs
        // below present only this profile's certificate and are fenced if a profile switch
        // lands before they open: the old URL/key must never meet the new profile's cert.
        // Generation first, so a switch between the two reads is caught as stale.
        val probePrefs = context.getSharedPreferences("hv", Context.MODE_PRIVATE)
        val probeGeneration = com.hermesvox.core.MtlsConfig.generation()
        val probeProfileId = Profiles.activeId { probePrefs.getString(it, "").orEmpty() }
        // The DECRYPTED key — the same credential the live stream sends. See
        // [gatewayKey]: sending the stored ciphertext here is what produced the
        // field log's false 401.
        val u = prefString("url", ""); val k = gatewayKey()
        if (u.isBlank() || k.isBlank()) return ConnectionPhase.Probe.NOT_TESTED
        var pingCode = ConnectionPhase.NO_RESPONSE; var pingRe = ""; var pingBody = ""
        val ping = com.hermesvox.core.GatewayProbe.ping(
            u.trimEnd('/') + "/v1/models", k, probePrefs, probeProfileId, probeGeneration)
        pingCode = ping.code; pingRe = ping.error; pingBody = ping.body
        if (!ping.fenced) {
            // A 200 here is the proof that clears "the host has no profile called <name>";
            // the missing-profile 404 records it. Other answers leave the state alone.
            if (pingCode == 200) ProfileReach.clearedByModels(u.trimEnd('/') + "/v1/models")
            else ProfileReach.observe(pingCode, pingBody, u.trimEnd('/'), StreamRoute.currentProfile())
        }
        var streamCode = ConnectionPhase.NOT_RUN; var streamRe = ""
        var fenced = ping.fenced
        if (includeStream && !fenced) {
            val stream = com.hermesvox.core.GatewayProbe.stream(
                u.trimEnd('/') + "/v1/responses", k, probePrefs, probeProfileId, probeGeneration)
            streamCode = stream.code; streamRe = stream.error
            fenced = stream.fenced
            if (!fenced) ProfileReach.observe(streamCode, stream.body, u.trimEnd('/'), StreamRoute.currentProfile())
        }
        // The host's missing-profile 404 is its own state — not a bad route, key or network.
        val raw = if (fenced) ConnectionPhase.Probe.BLOCKED
            else if (ProfileReach.isMissingAnswer(pingCode, pingBody)) ConnectionPhase.Probe.PROFILE_MISSING
            else ConnectionPhase.classify(pingCode, pingRe, streamCode, streamRe)
        // ...and the second half of the fix: the one-shot probe never gets the last
        // word on auth. If the LIVE voice channel has authorized (a real stream
        // delivered events over this same session), an `auth` verdict from a
        // synthetic HTTP shot is overruled — and vice versa.
        val live = liveAuthState()
        val probe = ConnectionPhase.reconcile(raw, live)
        lastProbeDebug = listOfNotNull(
            if (pingRe.isNotBlank()) "ping: $pingRe" else if (pingCode != 200) "ping: HTTP $pingCode" else null,
            if (streamRe.isNotBlank()) "stream: $streamRe"
            // A 400-class answer from the stream leg is the expected reply to a probe
            // that sends no input, and it reads as a fault unless it says so.
            else if (streamCode in 400..499 && streamCode != 404) "stream: HTTP $streamCode (expected — the probe sends no input)"
            else if (streamCode != ConnectionPhase.NOT_RUN && (streamCode < 200 || streamCode >= 400)) "stream: HTTP $streamCode"
            else null
        ).joinToString(" · ")
        // SECRETS: codes and exception classes only — the key never reaches the log.
        VoxLog.d("conn-test: verdict=${ConnectionPhase.token(probe)}" +
            (if (probe != raw) " raw=${ConnectionPhase.token(raw)}" else "") +
            " live=${live.name.lowercase()}" +
            " ping=$pingCode${if (pingRe.isBlank()) "" else "($pingRe)"} " +
            "stream=$streamCode${if (streamRe.isBlank()) "" else "($streamRe)"}")
        return probe
    }

    // ---- K1 (0.5.2): what the LIVE channel has actually observed about auth -----
    // The stream is the only witness that moves real bytes with real credentials, so
    // it — not a synthetic one-shot probe — is the source of truth for "is our key
    // accepted". Timestamps (elapsedRealtime) so a stale observation ages out instead
    // of vouching for a session that has since changed key/endpoint.
    @Volatile private var liveAuthorizedAt = 0L
    @Volatile private var liveRejectedAt = 0L

    /** A live turn produced real gateway events (or completed cleanly): our
     *  credential was accepted, whatever any probe says. */
    private fun noteLiveAuthorized() {
        liveAuthorizedAt = android.os.SystemClock.elapsedRealtime()
        liveRejectedAt = 0L
    }

    /** A live turn failed. Only a GENUINE auth rejection counts (a timeout or a
     *  provider error says nothing about the key) — see ConnectionPhase.authFailure. */
    private fun noteLiveFailure(msg: String?) {
        if (msg.isNullOrBlank() || !ConnectionPhase.authFailure(msg)) return
        liveRejectedAt = android.os.SystemClock.elapsedRealtime()
        liveAuthorizedAt = 0L
    }

    /** The live channel's observed auth state, or UNKNOWN once the observation has
     *  aged past [LIVE_AUTH_TTL_MS]. */
    fun liveAuthState(): ConnectionPhase.Live {
        val now = android.os.SystemClock.elapsedRealtime()
        if (liveRejectedAt > 0L && now - liveRejectedAt <= LIVE_AUTH_TTL_MS) return ConnectionPhase.Live.REJECTED
        if (liveAuthorizedAt > 0L && now - liveAuthorizedAt <= LIVE_AUTH_TTL_MS) return ConnectionPhase.Live.AUTHORIZED
        return ConnectionPhase.Live.UNKNOWN
    }

    /** The debug tail of the last [probeConnection] — codes/exception classes, no key. */
    @Volatile private var lastProbeDebug = ""
    fun lastProbeDebug(): String = lastProbeDebug

    /**
     * The connection test as every caller should run it: OFF the UI thread, with the
     * result delivered back ON it. [cb] gets the classified outcome and the ready-made
     * human copy.
     */
    fun testConnectionAsync(includeStream: Boolean, cb: (ConnectionPhase.Probe, String) -> Unit) {
        val u = prefString("url", ""); val k = gatewayKey()
        if (u.isBlank()) {
            cb(ConnectionPhase.Probe.NOT_TESTED,
                ConnectionPhase.copy(ConnectionPhase.Probe.UNREACHABLE, "no endpoint set")); return
        }
        // C0: no user-entered key stored -> the clear Settings prompt (wording only),
        // never a misleading "can't reach" after an empty-auth 401.
        if (k.isBlank()) {
            cb(ConnectionPhase.Probe.AUTH, GatewayKey.MISSING_KEY_PROMPT + " before testing the connection."); return
        }
        Thread {
            val probe = probeConnection(includeStream)
            val msg = ConnectionPhase.copy(probe, lastProbeDebug)
            main.post { cb(probe, msg) }
        }.start()
    }

    /** Plain-language connection test (WS3): success/failure copy + the raw reason
     *  in small debug text. Same entity url/key and TLS choices as [probeConnection].
     *  BLOCKING — [testConnectionAsync] is the entry the UI uses. */
    fun testConnectionHuman(): String {
        val u = prefString("url", "")
        if (u.isBlank()) return ConnectionPhase.copy(ConnectionPhase.Probe.UNREACHABLE, "no endpoint set")
        if (gatewayKey().isBlank()) return GatewayKey.MISSING_KEY_PROMPT + " before testing the connection."
        val probe = probeConnection(true)
        return ConnectionPhase.copy(probe, lastProbeDebug)
    }

    /** Settings "Log spoken transcript" (default OFF): when false, the user's words are
     *  NOT written to the runtime log or dev console (a genuine privacy backstop). */
    private fun logTranscripts(): Boolean =
        context.getSharedPreferences("hv", android.content.Context.MODE_PRIVATE).getBoolean("log_transcripts", false)

    private fun micInt(k: String, d: Int): Int =
        context.getSharedPreferences("hv", android.content.Context.MODE_PRIVATE).getInt(k, d)
    private fun micFloat(k: String, d: Float): Float =
        context.getSharedPreferences("hv", android.content.Context.MODE_PRIVATE).getFloat(k, d)
    private fun micBool(k: String, d: Boolean): Boolean =
        context.getSharedPreferences("hv", android.content.Context.MODE_PRIVATE).getBoolean(k, d)

    private fun prefString(k: String, d: String) =
        context.getSharedPreferences("hv", Context.MODE_PRIVATE).getString(k, d) ?: d

    companion object {
        const val RMS_THRESHOLD = 0.09f
        private class PendingSample(
            val context: Context,
            val build: String,
            val gate: String,
            val turns: Long,
            val outcome: String,
        )
        private val sampleLock = Any()
        // The snapshot carried from a line a route rebuild replaced, handed to the next
        // controller for this same live call until one opens listening or the call ends.
        @Volatile private var carriedSample: PendingSample? = null
        private fun writeSample(p: PendingSample) {
            try {
                SampleStore.recordCall(p.context, p.build, p.gate, p.turns, p.outcome)
            } catch (t: Throwable) { VoxLog.w("event=sample-failed reason=${t.javaClass.simpleName}") }
        }
        /** ENDED arrived with no live controller (the route-rebuild window after REPLACED):
         *  write the carried snapshot once under [sampleLock] and clear it, so a later
         *  never-started line cannot inherit a stale call's sample. Idempotent. */
        fun flushCarriedSample() {
            try {
                val toWrite = synchronized(sampleLock) {
                    val (next, write) = SampleStore.endCarried(carriedSample)
                    carriedSample = next
                    write
                }
                if (toWrite != null) writeSample(toWrite)
            } catch (t: Throwable) { VoxLog.w("event=sample-failed reason=${t.javaClass.simpleName}") }
        }
        /** The glue source of a mid-run soul line (PresenceCadence) — the field log's tag, and
         *  the mark that lets the reply's first audio cut it without the beat's wait. */
        const val SOURCE_WORKING = "soul-working"
        /** The glue source of a [TurnWait] check-in — the app's own line while the mind is slow. */
        const val SOURCE_WAIT = "wait"
        /** How long the barge drain holds after a wait line ends (its echo tail). */
        const val WAIT_LINE_TAIL_MS = 300L
        /** F3: how often the queued turn is retried while the floor is busy. */
        const val PENDING_RETRY_MS = 400L
        /** 0.9.1 soak: the once-per-card "say approve or no". */
        const val SOURCE_APPROVAL_PROMPT = "approval-prompt"
        /** 0.11: the locked-phone refusal reason, spoken during a call. */
        const val SOURCE_APPROVAL_LOCKED = "approval-locked"
        /** F8: the mind's own progress narration, spoken as the working line. */
        const val SOURCE_COMMENTARY = "mind-commentary"
        /** L3: the transcript line for a truncated reattach replay. */
        const val REPLAY_TRUNCATED_LINE =
            "// reconnected, but part of the reply was lost in transit — the run's final answer replaces it"
        /** How long a LIVE auth observation vouches for the connection (K1). Long
         *  enough to cover a whole conversation, short enough that a key/endpoint
         *  change is not underwritten by yesterday's success. */
        const val LIVE_AUTH_TTL_MS = 10 * 60 * 1000L
        // previewB: the stream-console markers the presence layer reads. Prefixed with
        // "// " like every other console line, so they render as ordinary log text and
        // an older display that does not know them simply prints them.
        const val STREAM_STALL = "// stream-stall"
        const val STREAM_RESUME = "// stream-resume"
        // The two existing cut markers, named so the presence layer can read them
        // instead of matching loose strings across files. Both reach the display
        // through the SAME silenceAll path a barge/hush/stop already takes.
        const val CUT_BARGE = "// (interrupted)"
        const val CUT_HUSH = "// (stopped)"
    }
}

/** Pure: the STT leg to build from the stored backend + remote-URL pref + model
 *  installed state. PRIVACY HARD GATE: `remote` is chosen ONLY when the user
 *  saved a genuine http(s) URL (sttBaseUrl normalizes — a scheme-less/blank
 *  value is "not configured", so audio never leaves the device by default).
 *  Otherwise the sovereignty chain is preserved: on-device Whisper when its
 *  model is installed, else platform. */
internal fun resolveSttLeg(backend: String?, remoteUrlPref: String?, onDeviceInstalled: Boolean): String {
    val base = sttBaseUrl(remoteUrlPref)
    return when (backend) {
        ModelCatalog.BACKEND_PLATFORM -> ModelCatalog.BACKEND_PLATFORM
        ModelCatalog.BACKEND_REMOTE ->
            if (base.isNotBlank()) ModelCatalog.BACKEND_REMOTE
            else if (onDeviceInstalled) ModelCatalog.BACKEND_ONDEVICE
            else ModelCatalog.BACKEND_PLATFORM
        else -> if (onDeviceInstalled) ModelCatalog.BACKEND_ONDEVICE else ModelCatalog.BACKEND_PLATFORM
    }
}

/** What the selected streaming STT model is doing, for [pickOnDeviceStt]. */
internal enum class StreamSttStatus { READY, ABSENT, DOWNLOADING, INIT_FAILED }

/** The on-device STT model to load ([modelId], null = none: platform) and, when the
 *  selected streaming arm could not be used, why ([fallbackReason], for event=stt-fallback). */
internal data class OnDeviceSttPick(val modelId: String?, val fallbackReason: String?)

/** Pure: the streaming arm when it is selected and ready; otherwise the selected SHIPPED
 *  model (Whisper or Parakeet, the existing path) when installed, else none. Never another
 *  recogniser: the fallback is what the user had before choosing the streaming arm. */
internal fun pickOnDeviceStt(streamPref: String?, streamStatus: StreamSttStatus,
                             shippedModel: String, shippedInstalled: Boolean): OnDeviceSttPick {
    val shipped = shippedModel.takeIf { shippedInstalled }
    if (!ModelCatalog.isStreamingStt(streamPref)) return OnDeviceSttPick(shipped, null)
    if (streamStatus == StreamSttStatus.READY) return OnDeviceSttPick(streamPref, null)
    return OnDeviceSttPick(shipped, streamStatus.name.lowercase().replace('_', '-'))
}

/** #18: a bounded FIFO ring of float samples — an O(1) append/overwrite sliding
 *  window used for the ~250ms capture pre-roll. The old `ArrayList<Float>` did
 *  add() + removeAt(0) per sample (an O(n) arraycopy under the loop + a Float box
 *  per sample, every read). Fixed capacity = the pre-roll window (sr/4 @16kHz).
 *  Pure JVM — unit-testable, no Android deps. */
internal class FloatRing(capacity: Int) {
    private val buf = FloatArray(capacity.coerceAtLeast(1))
    private var head = 0
    private var count = 0

    /** Current number of samples buffered (<= capacity). */
    val size: Int get() = count

    fun add(batch: FloatArray) {
        for (v in batch) {
            if (count == buf.size) {
                buf[head] = v                      // ring full: overwrite the oldest
                head = (head + 1) % buf.size
            } else {
                buf[(head + count) % buf.size] = v
                count++
            }
        }
    }

    /** Append the buffered samples in order to dst, then reset (drain-once). */
    fun drainInto(dst: MutableList<Float>) {
        for (i in 0 until count) dst.add(buf[(head + i) % buf.size])
        head = 0
        count = 0
    }

    fun clear() {
        head = 0
        count = 0
    }
}
