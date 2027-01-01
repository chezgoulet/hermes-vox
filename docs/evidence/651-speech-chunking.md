# #651 core — sentence-aware chunking and compiled TTS profiles

Date: 2026-12-30. Branch: `feat/0.11-speech-core` (local commit, not pushed).
Scope: 0.11 implementation built on Lane 0 (`docs/SPEECH-PROFILE-BASELINE.md`).
Version/release unchanged (`0.10.1`).

## Compiled profiles

| Profile | Chunked | Conservative chars/s | First / min / max | Growth | silenceScale | Lead / tail / gap | Track |
|---|---:|---:|---|---:|---:|---|---:|
| Supertonic (`TtsProfiles.SUPERTONIC`) | yes | 12.0 en; 9.6 fr/es bound | 24 / 12 / 60 | 3.0× | 0.2 | 20 / 30 / 30 ms | 17.0 s |
| System (`TtsProfiles.SYSTEM`) | no — whole utterance | n/a | n/a | n/a | 0.2 | n/a | n/a |

Piper is deliberately the contract extension point (`TtsProfiles.forVoice(PIPER) == null`)
until the separate piper-restore lane adds its measured profile; Piper stays on the legacy
`StreamTextChunker` path in this lane.

## Measurements and arithmetic

- English rate reconciliation: host prose 14.5 chars/s, sweep-v3 point 13.79 chars/s, phone
  measurement 12–16 chars/s (mean 14.2, 11 real chunks in `StreamTextChunker.kt`). The
  profile uses the conservative lower bound **12.0**, not the host point or the mean.
- French/Spanish rate: no checked-in render measurement; **9.6** is the Lane 0 declared bound
  (0.80 × 12.0), kept labelled as a bound, not a measurement.
- Effective speed for the conservative track sizing: pre-#388 Deep **0.88** (stricter than the
  shipped 0.9 and Lane 0's modeled 0.9) × mood TENSE **0.92** × user `speech_rate` **0.7** =
  **0.56672**. The shipped engines apply the one `SpeechRate` axis (Bright 1.1, Deep 0.9).
- Worst-case chunk audio: `max(1.1 s, 60 / (9.6 × 0.56672)) = 11.028 s`.
- Required track at 1.5× headroom: `11.028 × 1.5 = 16.543 s`; rounded up to **17.0 s**.
  Actual headroom: `17.0 / 11.028 = 1.54×`.
- First chunk worst audio: `max(1.1, 24 / (9.6 × 0.56672)) = 4.41 s` (headroom 3.85×).
- Single-token exception: `SpeechChunker` never splits a token, so a whitespace-delimited
  token longer than `maxChunkChars` (a URL or email) is emitted whole and can exceed the
  17.0 s envelope. `TtsProfile.worstChunkAudioSeconds` bounds normal chunks up to
  `maxChunkChars` (60), not unbounded single tokens; this exception is documented in code
  and pinned by `SpeechChunkerTest`.

## Chunker precedence

`SpeechChunker` may emit a settled complete sentence early (below the first target), but the
first-clause and word-boundary/cap fallbacks wait for the target window. Inside that window a
sentence seam always wins over an earlier clause comma, so whole-text `chunkAll()` and
char-by-char/random delta packing produce the same chunks (including
`Voici un texte, fin. Suite arrive ensuite ici.`). A live unsettled dot (`NEED_MORE`, kept
distinct from `NO_SEAM`) suppresses clause and cap fallbacks until the next delta or flush.

## Boundary sound

`AudioSeam.prepare()` removes only samples below the silence floor outside the first/last
voiced sample, keeps the profile's 20 ms lead / 30 ms tail margins with a ramp confined to the
kept silence (never touching voiced samples), and prepends the 30 ms seam gap to each streamed
chunk after the first so the speech cursor's phrase sample counts stay consistent. One-shot
`play()` and `speakBlocking()` use the same trim with no inter-chunk gap. `speech_rate` (pref
`speech_rate`, 0.7–2.0 in 0.1 steps, default 1.0) is read per synthesis for Supertonic/Piper
through `SpeechRate` (`user × mood × base` for Supertonic, `user × base` for Piper with its
base still the default 1.0 because no Piper profile exists yet) and System TTS (`user × base`
plus register pitch; mood never moves it). The Settings → Voice & sounds lane adds the visible
**Speech playback speed** slider with release and non-touch preview on this same axis;
this lane's fixture numbers still describe the chunker/profile path.

## Acceptance evidence paths

Commands run on the build host:

```sh
python3 scripts/speech_profile_bench.py --selftest
python3 scripts/speech_profile_bench.py --check
python3 scripts/test_speech_profile_bench.py
bash scripts/gate.sh
```

Recorded outputs:

- `python3 scripts/speech_profile_bench.py --check` →
  `speech-profile-bench self-test: OK`
  `speech-profile-bench --check: OK (compiled TtsProfile matches baseline arithmetic)`
- `python3 scripts/test_speech_profile_bench.py` → 10 tests OK (includes `--check` and a
  mutated-profile failure test).
- Focused JVM tests: `android/app/build/test-results/testDebugUnitTest/TEST-com.hermesvox.SpeechChunkerTest.xml`
  and `TEST-com.hermesvox.TtsProfileTest.xml` (plus the full gate report under
  `android/app/build/test-results/testDebugUnitTest/`).
- Baseline model/measurements: `docs/SPEECH-PROFILE-BASELINE.md`,
  `results/tts-fidelity/sweep-v3.json`.

## Owner listening pass (pending)

No phone/emulator listening pass was run in this worktree, so no listening result is claimed.
The acceptance remains the owner's listening pass (D7/D69). On device, the evidence to collect
is:

- `event=tts-track sr=… capacityMs=…` — Supertonic track should report ~17000 ms capacity.
- `event=tts-speak engine=supertonic reason=stream chars=…` — chunks should grow past 30
  chars toward 60 rather than stopping at the old flat 30 cap.
- `event=tts-retire … full=true` — no lost phrase on a full reply.
- A spot-check of replies in English, French and Spanish at Natural/WARM and Deep/TENSE/0.7
  to hear sentence flow and seam gaps without clipped words.
