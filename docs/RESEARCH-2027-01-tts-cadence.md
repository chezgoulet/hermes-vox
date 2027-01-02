# External TTS cadence comparison: Kyllene's Read aloud vs Vox's on-device stream

Date: 2027-01-02. Research record; no product change in this commit. Companion to
`REVIEW-KYLLENE.md` (2026-11-13), which compared architecture and voice generally; this one
compares the speech-output logic specifically.

Sources read: Kyllene `Giton22/kyllene` @ `845a22f` (v0.25.0), Hermes Vox `origin/testing` at the
commit this branch was cut from, and the Hermes gateway's audio routes
(`hermes_cli/web_routers/audio.py`, `tools/tts_tool.py`, `speech/synthesis/openai_compatible.py`,
`speech/synthesis/delivery.py`).

## 1. The finding in one paragraph

Kyllene's Read aloud sounds organic because of a frontier cloud voice fed sentences, not because
its chunker is cleverer. Hermes Vox speaks on-device with Supertonic 3 or Piper and synthesises in
short pieces (24-character first chunk, 60-character cap in the 0.11 profile). A 172-character
sample becomes four Vox chunks (two mid-sentence seams, one right after a comma) and two Kyllene
pieces cut only at the sentence boundary. Across a long reply the ratio is roughly 30 chunks to
4. Every Vox chunk is a separate `generateWithConfig` call, so prosody resets at every seam, and a
trim plus a 30 ms gap makes the seam uniform. The gap is engine class and context per inference,
not seam bookkeeping.

## 2. Kyllene Read aloud (what it actually does)

- Read aloud acts on a **finished** reply after it is tapped (`VoiceController.readAloud`).
- `readAloudText` / `speakableText` (`core/voice/Speech.kt`): strips fenced code, table rules and
  rows, URLs, `MEDIA:` paths, emoji, headings, bullets and markup; markdown links become their
  label; inline code keeps its words; a line-final colon becomes a full stop; whitespace collapses.
  A `hasWordsToSay` check refuses text with no letter or digit.
- `speechChunks(text, maxChars = 1200, firstChars = 160, growth = 3.0)`: cuts only at sentence ends
  (`sentencePieces` handles quotes/closers, Arabic and Devanagari stops, unspaced CJK; a dot between
  digits or inside dotted names is not a sentence end). First piece up to 160 characters; each next
  piece up to 3x the length of the piece actually made, capped at 1200 (about 80 s of speech).
  A sentence longer than the current limit is filled word by word; no token is split;
  punctuation-only pieces are merged or dropped. Their note: a 1,750-character reply of ordinary
  sentences is four pieces.
- Synthesis: one `POST /api/audio/speak` per piece (120 s timeout), a `Channel` of capacity 1 so
  the next piece is synthesised while the current one plays. Takes are cached per reply and piece
  (last 5 replies, 1 day, file-backed on Android).
- Playback: each piece is a temp file played to completion by `MediaPlayer`; nothing is trimmed and
  no inter-piece gap is inserted — the seam pause is the one the TTS model made at the sentence end.
- Controls: a foreground `ReadAloudService` with a `MediaSession` (play/pause/stop in the shade and
  lock screen), `AUDIOFOCUS_GAIN_TRANSIENT` with `USAGE_ASSISTANT`/`CONTENT_TYPE_SPEECH`; pause is a
  hold, resume continues mid-clip. A `tts-lease` call warms the gateway's TTS engine.

### What the gateway serves on a standard config

The gateway's `/api/audio/speak` calls `tools.tts_tool.text_to_speech_tool`. `_get_provider`
returns `openai` whenever `tts.use_gateway: true`, whatever `tts.provider` says; the managed
`openai-audio` gateway then serves `gpt-4o-mini-tts` (default voice `marin` on that route). OpenAI's
per-request cap is 4096 characters (`delivery.py`), so each Kyllene piece is one synthesis call.
A gateway set up with the default `use_gateway: true` therefore has a cloud voice for this surface
even when `tts.provider: piper` is written in its config; its log lines name `provider: openai`.

## 3. Hermes Vox on-device stream (0.11 testing)

- `TtsProfiles.SUPERTONIC` (`TtsProfile.kt:116`): `firstChunkTarget = 24`, `minChunkChars = 12`,
  `maxChunkChars = 60`, `growth = 3.0`, `silenceScale = 0.2`, `leadTrimMs = 20`, `tailTrimMs = 30`,
  `seamGapMs = 30`, `audioTrackSeconds = 17.0`, 12.0 chars/s en (9.6 bound fr/es).
- `SpeechChunker` (`SpeechChunker.kt`) prefers a sentence seam, falls back to a clause seam or a
  word-boundary cap cut inside the 12-60-character window, never splits a token, holds a live
  buffer-end dot (`NEED_MORE`), and resets its schedule at stream begin/flush/stop/engine adoption.
- `AudioSeam.prepare` (`AudioSeam.kt`) trims silence to the profile's 20/30 ms margins and prepends
  the 30 ms gap to each streamed chunk after the first.
- Streaming deltas are drained through the chunker into a queue (`VoiceController.kt`); the worker
  synthesises each chunk and writes it into the persistent 17 s AudioTrack.
- `Piper` has no compiled profile yet (`TtsProfiles.forVoice` returns null), so it stays on the
  legacy 12-30-character `StreamTextChunker`. `System` is a whole-utterance profile.
- Turn prompt asks the entity for speech-ready text (`VoiceTurn.kt`: "no code, no markdown, no
  lists"); there is no markdown stripper on the TTS path.

## 4. Same text, both chunkers

Text (172 chars): "Hello there. This is a synthetic sentence with a comma, and it continues for a
little while so the chunker has to grow its target and settle a sentence seam before the end."

- **Kyllene:** 2 pieces — 12 and 159 chars, both ending at sentence boundaries.
- **Vox:** 4 chunks — 22, 32, 57, 58 chars (`testdata/speech/chunk-schedule.json`, `en-synthetic`):
  `"Hello there. This is a"` / `"synthetic sentence with a comma,"` /
  `"and it continues for a little while so the chunker has to"` /
  `"grow its target and settle a sentence seam before the end."`

## 5. Why the Vox cap is 60, and what bounds growth

- **The track arithmetic.** 60 characters at the conservative multilingual bound 9.6 chars/s, worst
  speed combination (TENSE 0.92 x Deep 0.88 x speech_rate 0.7 = 0.5667), is 11.03 s; x 1.5 headroom =
  16.54 s, rounded to the 17.0 s track (`docs/evidence/651-speech-chunking.md`,
  `docs/SPEECH-PROFILE-BASELINE.md`). Raising the cap without enlarging or decoupling the track is
  the same trap as the earlier 30-char cap coupled to a 4 s track.
- **The RTF bound.** An on-device engine at RTF 0.68-0.76 needs about 0.7 s of compute per second of
  audio. In a serial synth-then-play pipeline a chunk can only out-grow the one playing by about
  1.3-1.45x per step before the next chunk arrives late and leaves a synthesis gap. A cloud TTS
  round trip is far faster than real time per piece, which is why Kyllene's 3x growth steps hold.

## 6. What this contributes to the per-provider profile work

Owner ruling 2026-01-02 (D71, amended same day): the app does not configure direct connections to
cloud providers (no app-held provider credentials, no app-side cloud voice integration). A user whose
own Hermes instance is configured to use cloud APIs for voice is supported completely — the provider
configuration lives on the gateway, not in the app. The value proposition for Vox's own speech layer
is offloading as much of it as possible to the phone, through per-provider on-device profiles rather
than one global number. A user's system TTS voice may resolve to a cloud voice on their handset;
that is the user's choice.

Against `#651` (milestone/0.11), `#653` (Piper restore) and the 0.12 roadmap units:

1. **Later-chunk sizing is the cheap lever.** The first chunk must stay short for D18's latency
   target; chunks 3+ have playback cushion. A sentence-scale cap for later chunks (~160-240 chars)
   once the writer is decoupled from the synthesizer (`#651` scope item 3) is the on-device form of
   Kyllene's 160 -> 3x -> 1200 schedule. It needs the track resized by the same worst-case
   arithmetic and a device RTF measurement.
2. **Sentence-end seams should win outright above a threshold.** Today the clause/cap fallback
   fires as soon as the 60-character target is reached. A comma should almost never be a seam for a
   reply read at sentence scale; only an over-long sentence should be cut, and then at a comma.
3. **The seam cost is profile data.** The 20/30 ms trim and the 30 ms gap were sized for the short
   chunk regime; with sentence-end seams, keeping the engine's own tail pause (or a smaller gap)
   is a thing to measure, not assume (`#651` scope item 4).
4. **Synthesis ahead precedes larger chunks.** The 0.12 "synthesis ahead" unit (next piece rendered
   while the current one plays) is the prerequisite for growing chunks past what the RTF bound
   allows in a serial loop.
5. **Piper needs its own measured profile** (`#653`): `TtsProfiles.forVoice(PIPER) == null`, so it
   runs the legacy 12-30-character chunker today.
6. **System TTS stays whole-utterance and the user's own choice.** Its voice may be a network
   voice on some handsets; no rule is added (D71).

## 7. References

- Kyllene source (read at `Giton22/kyllene@845a22f`):
  `shared/core/src/commonMain/kotlin/dev/hermeskotlin/core/voice/Speech.kt` (speakableText,
  readAloudText, speechChunks, sentencePieces), `.../voice/AudioApi.kt` (speak, tts-lease),
  `.../voice/ReadAloudVoices.kt` (cache), `shared/ui/.../voice/VoiceController.kt` (readAloud,
  voice pipeline), `shared/core/src/androidMain/.../voice/AndroidVoice.kt` (MediaPlayer play),
  `androidApp/.../notify/ReadAloudService.kt` (foreground service, MediaSession, audio focus).
- Hermes gateway: `hermes_cli/web_routers/audio.py` (`speak_text`), `tools/tts_tool.py`
  (`_get_provider`: `use_gateway: true` -> openai), `speech/synthesis/openai_compatible.py`
  (default model `gpt-4o-mini-tts`, voice `marin`), `speech/synthesis/delivery.py` (provider caps,
  `_split_text_for_tts`).
- Hermes Vox: `android/app/src/main/java/com/hermesvox/TtsProfile.kt`, `SpeechChunker.kt`,
  `AudioSeam.kt`, `SherpaTts.kt`, `VoiceController.kt`, `VoiceTurn.kt`,
  `testdata/speech/chunk-schedule.json`, `docs/evidence/651-speech-chunking.md`,
  `docs/SPEECH-PROFILE-BASELINE.md`.
- Related: `REVIEW-KYLLENE.md`, `docs/DECISIONS.md` (D63, D69, D70, D71), `ROADMAP.md` (0.11, 0.12),
  issues `#651`, `#653`.
