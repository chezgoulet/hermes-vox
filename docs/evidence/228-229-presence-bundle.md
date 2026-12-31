# 0.11 Presence bundle — #228 continuous capture and #229 semantic endpointing

Status: code + pure benches landed; **device evidence is not recorded yet**. D68 keeps the
Presence bundle default-off in 0.11 until this checklist is filled on a handset. Nothing in this
file is a substitute for that run.

## What is verified off-device

- **#228 one mic session per call.** `VoiceController.listenOffline` constructs one `AudioRecord`;
  `MicSession` starts it once (`event=capture-mic action=start reason=open`) and leaves it
  recording across turns. Only the deliberate C3 focus-loss pause stops it and re-acquires the same
  recorder (`reason=reacquire`); the legacy per-turn path still stops/starts when continuous is off.
  The session summary counts a stop only when the recorder was actually recording (a loop-end after
  a legacy turn-end stop is `action=stop-skip`, not another stop).
  Pure tests: `ContinuousCaptureTest.continuousCaptureStartsTheRecorderOnceAndLeavesItRunningAcrossTurns`
  and `withoutContinuousCaptureTheRecorderStillStartsPerTurn`.
- **#229 A′ provisional snapshot.** `ProvisionalEndpoint` stores an internal `segId` → snapshot
  (segment id, audio-end sample, text, silence/stable clocks). On `PROVISIONAL` the capture loop
  starts a bounded tail decode on a **copy** of the segment audio (≤4 s; one copy decode in flight
  at a time). Any VAD-speech frame — including one inside the backchannel mute window — discards
  the snapshot, FINAL also refuses a snapshot whose audio end precedes the last speech sample, and
  a late decode is refused by `(segId, audioEndSample)`. Only `FINAL`, the semantic ceiling, or the
  fixed `EndpointRule` max/hard break consumes the snapshot and commits once under the same
  `segId`; the provisional text never goes to the mind. Internal-segId choice means no visible
  provisional caller block and no 4,000-character clamp path. With semantic endpointing on, the
  legacy partial early-start trigger is disabled so only FINAL/ceiling/max-hard closes the segment.
  The copy-decode bound is deliberate until device RTF evidence exists: longer segments use the
  ordinary live finish path, and no latency win is assumed.
- **Tests:** `ContinuousCaptureTest` (snapshot discarded on resumed speech, muted-resume wiring
  regression through the production `onSpeechFrame`/`resolveFinalFor` path, one commit, full
  French/Unicode utterance text; snapshot-ready-at-FINAL hit; bounded/serialized copy decode),
  `FrenchEndpointBenchTest` (constructed French/Unicode traces; resumed speech pause not cut
  early) and `StreamingTranscriberTest.tail_capture_covers_three_ten_and_thirty_second_utterances`.

## Log evidence to read in a call

```
event=capture-continuous on=true partialMs=100 semantic=balanced session=<id>
event=capture-mic action=open session=<id>
event=capture-mic action=start reason=open session=<id> starts=1 stops=0 ...
    (no reason=turn start between turns while continuous is on; loop-end with no
     active recording logs action=stop-skip and does not increment stops)
event=endpoint-provisional action=snapshot seg=<n> audioEndSample=<s> silenceMs=<ms> stableMs=<ms> textChars=<n>
event=endpoint-provisional action=skip seg=<n> reason=copy-budget|decode-busy|executor-stopped
event=stt-provisional seg=<n> accepted=true decodeMs=<ms> textChars=<n>
event=endpoint-provisional action=discard reason=resumed-speech seg=<n>
event=stt-provisional-result seg=<n> used=true|false decodeMs=<ms>
event=endpoint-commit seg=<n> chars=<n> source=provisional|partial|whole
event=stt-rtf seg=<n> audioMs=<ms> feedDecodeMs=<ms> finishMs=<ms> rtf=<ratio> feeds=<n> cadenceMs=100 reused=<bool>
```

`event=endpoint-commit` must appear exactly once per committed segment; an `action=discard
reason=resumed-speech` snapshot is not a commit, and the continuing segment still commits once
(with the full utterance) when FINAL/ceiling/max-hard closes it; a segment dropped without a turn
has no commit.

## Device evidence checklist — battery, thermal, RTF (+ tail capture)

Preconditions: JDK 17 + Android SDK, `bash scripts/gate.sh` green, debug APK installed, a phone
with 8 GB+ RAM and the Presence model/VOX.md profile ready. Open Alpha → Presence so the one
Presence toggle and its continuous-capture / semantic-endpoint settings are on (leave the bundle
default-off in shipped defaults). Capture the relevant log with:

```sh
adb logcat -c
adb logcat -v time -s HermesVox > presence-device.log
```

Record the build id, phone model, Android version, screen brightness, media volume and whether the
phone is on battery or USB (battery numbers are invalid on USB).

### 1. Battery (pending)

1. Unplug, set brightness/volume fixed, force-stop and clear logcat, start a 10-minute live call
   with continuous capture **off** (Presence on for the same call path); note `dumpsys battery`
   before/after and the call's turn count.
2. Repeat the identical 10-minute call with continuous capture **on** (semantic on/off recorded).
3. Record both `dumpsys battery` dumps (level %, voltage, temperature), screen-on duration, and
   `dumpsys batterystats` app wakelock/audio lines. Expected evidence: the on/off delta and the
   per-minute drain; a number is required, not a pass/fail guess.

### 2. Thermal (pending)

1. On the same unplugged handset, record `adb shell dumpsys thermalservice` and
   `adb shell dumpsys battery | grep -i temperature` before the call.
2. Run a 10-minute continuous-capture call with a few long turns; record both commands at minute 5
   and minute 10 plus any `thermal` throttling status/severity.
3. Expected evidence: temperature delta and whether Android reported throttling; note ambient
   room/starting temperature.

### 3. RTF (pending)

Run three voice turns of roughly 3 s, 10 s and 30 s (the last two with a natural mid-sentence
pause). For each `event=stt-rtf` line record `audioMs`, `feedDecodeMs`, `finishMs`, `rtf`,
`feeds`, `cadenceMs=100`, `reused`, `event=stt-provisional-result used=true|false`, the `used=true`
rate across the three turns, and the wall-clock speech-to-commit latency on each turn (especially
the 10 s and 30 s long utterances) from `event=endpoint-commit` / `event=stt-provisional-result`.
Expected evidence: RTF per length, speech-to-commit latency on long utterances, and whether the
provisional copy decode (`used=true`) reduced the tail wait — not assumed. Until that measurement
exists, segments over 4 s log `action=skip reason=copy-budget` and use the normal live finish;
keep the log lines.

### 4. 3/10/30 s tail capture procedure (pending)

1. Clear logcat, start a call with continuous capture **on** and semantic endpointing **on**.
2. Speak three utterances, pausing naturally after each: ~3 s ("what time is it in Paris"),
   ~10 s (a full sentence with a mid-sentence breath), ~30 s (a continuous long sentence).
   Do not tap the screen; let the endpointer close each segment.
3. For each turn check, in order:
   - `event=endpoint-provisional action=snapshot` appeared if the pause was provisional (or
     `action=skip reason=copy-budget` for a segment over 4 s / `reason=decode-busy` while one
     copy decode is in flight), then either `action=discard reason=resumed-speech` (if you resumed
     before FINAL, including inside a backchannel mute window) or `event=stt-provisional-result
     used=true|false` at FINAL;
   - exactly one `event=endpoint-commit` with the same `seg` and the full utterance text
     (transcript logging on only if consent is given; otherwise check `chars` against the heard
     line); the semantic ceiling and the fixed `EndpointRule` max/hard break also close/commit;
   - `event=stt-rtf` has `audioMs` matching 3/10/30 s and linear `feedDecodeMs` (no growth with
     length), `finishMs` bounded and `reused` as expected.
4. Fill the table below (or paste the raw log lines) with the observed 3 s / 10 s / 30 s rows. The
   off-device counterpart is `StreamingTranscriberTest.tail_capture_covers_three_ten_and_thirty_second_utterances`.
   No device row exists yet; this procedure is the remaining gate for #228/#229.
