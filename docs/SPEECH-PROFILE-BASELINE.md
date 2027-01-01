# Speech profile baseline — #651 Lane 0

**Scope.** A reproducible, checked-in measurement/model harness and baseline for
sentence-aware chunking and a per-provider `TtsProfile` in 0.11 (#651, D63).
This document changes no product behaviour: `StreamTextChunker`, the TTS
engines and the UI are untouched. The acceptance is still the owner's listening
pass (D7 / D69); the numbers here are recorded evidence, not a hard numeric
gate.

## Method

`scripts/speech_profile_bench.py` computes the baseline from checked-in data and
explicitly declared conservative bounds. It needs no phone, model or network.

```sh
python3 scripts/speech_profile_bench.py                 # Markdown summary
python3 scripts/speech_profile_bench.py --json PATH     # full machine-readable report
python3 scripts/speech_profile_bench.py --report PATH   # Markdown report hook
python3 scripts/speech_profile_bench.py --selftest
python3 scripts/test_speech_profile_bench.py
```

The model is:

- `effective_speed = Delivery register × mood speed × user speech_rate`
- `worst_audio_s = max(1.1 s, chars / (conservative chars/s × effective_speed))`
- `headroom_ratio = 4.0 s / worst_audio_s`
- required track for the 1.5× headroom target = `worst_audio_s × 1.5`

The 1.1 s floor is the measured device floor for 3–5 character fragments in
`StreamTextChunker.kt`; applying it to every chunk is conservative for the
profiles here. A profile's `max_chunk` is used for the worst-case duration (the
hard cap); `first_chunk_target` and `growth` describe the schedule envelope and
are also reported. The model deliberately does not pretend to predict sentence
cuts, punctuation or `silenceScale` pauses; those are unmeasured inputs.

## Inputs and where every number came from

| Input | Value | Kind | Source |
|---|---:|---|---|
| AudioTrack buffer | 4.0 s | live code | `SherpaTts.STREAM_BUFFER_SECS` (`SherpaTts.kt:672`) |
| Headroom target | 1.5× | declared from live code comment | `SherpaTts.kt` / `StreamTextChunker.kt`: "~1.5–2× headroom in the 4 s track" |
| Fragment floor | 1.1 s | measured on device (Supertonic) | `StreamTextChunker.kt` comment: 3–5 char fragments, 11 real chunks |
| Live chunks | min 12, cap 30, flat | live code | `StreamTextChunker.MIN_CHUNK_CHARS = 12`, `CHUNK_CAP_CHARS = 30` |
| Supertonic English | 13.79 chars/s point; **12.00 conservative** | measured | computed from `results/tts-fidelity/sweep-v3.json` 1-piece rows: 582 chars / 42.19 s; lower bound from `StreamTextChunker.kt` device range 12–16 chars/s (mean 14.2) |
| Piper English | 20.91 chars/s point; **17.59 conservative** | measured | `results/tts-fidelity/sweep-v3.json` control `vits-piper-en_US-libritts_r-medium` 1-piece rows: 582 chars / 27.83 s; bound is its slowest single sentence |
| Supertonic French / Spanish | **9.60 conservative** | unavailable measurement; **declared bound** | no checked-in fr/es render measurement; 0.80 × 12.00; Supertonic 3 supports fr/es |
| Piper French | **14.07 conservative** | unavailable measurement; **declared bound** | no checked-in fr render measurement; 0.80 × 17.59; `piper-siwis`/`piper-tom`/`piper-upmc` ship |
| Piper Spanish | unavailable | unavailable | no Spanish Piper voice ships in `ModelCatalog.kt` |
| Delivery registers | Baseline modeled Natural 1.0, Bright 1.0, Deep 0.9 (shipped 0.11 axis: Natural 1.0, Bright 1.1, Deep 0.9) | declared #388 context | `SpeechRate.kt` presets; this Lane 0 baseline kept its originally declared Bright 1.0 / Deep 0.9 |
| Moods | CALM 0.94, WARM 1.0, LIVELY 1.06, TENSE 0.92 | live code | `VoiceMood.kt` speed multipliers |
| User speech rate | 0.7–2.0, step 0.1 (14 values) | declared #388 context | `BRIEF.md` #388 |

**Notes on provenance.** `sweep-v3.json` is rendered audio duration from the
host bench (`scripts/tts-fidelity.py`), not a new phone measurement; its
`seconds` field is audio length, so chars/seconds is an effective speech rate.
The 13.79/20.91 computed here differs slightly from the prose values 14.5/20.5
quoted in D48/`docs/TTS-FIDELITY.md`; the checked-in JSON is used directly so the
baseline is reproducible. The English conservative bounds are deliberately lower
than the point values: 12.0 is the bottom of the measured device range for
Supertonic, and 17.59 is the slowest measured Piper sentence.

**Delivery caveat.** Lane 0 modeled #388's originally declared presets (Bright 1.0 / Deep 0.9)
before the policy landed. The shipped 0.11 `SpeechRate` axis is Bright 1.1 / Deep 0.9 with the
legacy 0.10 register fallback (Bright 1.12 → 1.1, Deep 0.88 → 0.9). The compiled `TtsProfile`
still sizes the track with the stricter legacy Deep 0.88, so the slowest effective speed is
0.5667 rather than this baseline model's 0.5796 (about 2.3 % more audio); the overflow
conclusions are unchanged, and the Settings speed slider edits this same axis.

**Unavailable inputs.** There is no checked-in French or Spanish chars/s
measurement, no Spanish Piper voice, no device measurement of `silenceScale`
effects, and no speech-rate measurement at the #388 slider extremes. These are
labelled as unavailable/declared bounds in the script and report, never as
measurements.

## Effective chars/sec

| Provider | Language | Measured point | Conservative bound | Basis |
|---|---|---:|---:|---|
| Supertonic 3 | en | 13.79 | 12.00 | measured (`sweep-v3` + device lower bound) |
| Supertonic 3 | fr | n/a | 9.60 | declared bound (0.80 × 12.00), measurement unavailable |
| Supertonic 3 | es | n/a | 9.60 | declared bound (0.80 × 12.00), measurement unavailable |
| Piper | en | 20.91 | 17.59 | measured (`sweep-v3` point + slowest sentence) |
| Piper | fr | n/a | 14.07 | declared bound (0.80 × 17.59), measurement unavailable |
| Piper | es | n/a | n/a | unavailable (no shipped voice) |

## Effective speed matrix (Delivery × mood × speech_rate)

There are **168** combinations: 3 Delivery registers × 4 moods × 14 rates.

| Delivery | Factor | Slowest effective | Fastest effective |
|---|---:|---:|---:|
| natural | 1.0 | 0.6440 (TENSE, 0.7) | 2.1200 (LIVELY, 2.0) |
| bright | 1.0 | 0.6440 (TENSE, 0.7) | 2.1200 (LIVELY, 2.0) |
| deep | 0.9 | **0.5796** (TENSE, 0.7) | 1.9080 (LIVELY, 2.0) |

The overall worst case is **0.5796** (Deep × TENSE × speech_rate 0.7); the
overall fastest is **2.12** (Natural/Bright × LIVELY × 2.0). The full 168-row
grid is in the JSON report (`"speed_matrix"`).

## Chunk schedule × provider profile matrix

Three modeled schedules are carried so Lane 1 can see both the live envelope and
the planned shaped-growth envelope; none is a shipped profile declaration:

| Schedule | First target | Min | Max | Growth | Source |
|---|---:|---:|---:|---:|---|
| `live-0.10-flat` | 12 | 12 | 30 | 1.0 | live `StreamTextChunker`: earliest seam after 12, hard cap 30, no shaped growth |
| `0.11-shaped-30` | 20 | 0 | 30 | 3.0 | archive/PLAN-MVP §5 / REVIEW-KYLLENE 2c shape, keeping the live cap 30 (modeled candidate) |
| `0.11-shaped-45` | 20 | 0 | 45 | 3.0 | same shape at D48's 45-char default-speed ceiling (modeled candidate) |

Worst-case predictions use the conservative chars/s for that language and the
slowest effective speed, **0.5796**:

| Profile | Lang | Nominal max s | First worst s | Worst audio s | Headroom s | Ratio | Fits 4 s | 1.5× target | Max fits worst | Max 1.5× worst |
|---|---|---:|---:|---:|---:|---:|---|---|---:|---:|
| supertonic/live-0.10-flat | en | 2.50 | 1.73 | 4.31 | -0.31 | 0.93 | NO | NO | 27 | 18 |
| supertonic/live-0.10-flat | fr | 3.12 | 2.16 | 5.39 | -1.39 | 0.74 | NO | NO | 22 | 14 |
| supertonic/live-0.10-flat | es | 3.12 | 2.16 | 5.39 | -1.39 | 0.74 | NO | NO | 22 | 14 |
| supertonic/0.11-shaped-30 | en | 2.50 | 2.88 | 4.31 | -0.31 | 0.93 | NO | NO | 27 | 18 |
| supertonic/0.11-shaped-30 | fr | 3.12 | 3.59 | 5.39 | -1.39 | 0.74 | NO | NO | 22 | 14 |
| supertonic/0.11-shaped-30 | es | 3.12 | 3.59 | 5.39 | -1.39 | 0.74 | NO | NO | 22 | 14 |
| supertonic/0.11-shaped-45 | en | 3.75 | 2.88 | 6.47 | -2.47 | 0.62 | NO | NO | 27 | 18 |
| supertonic/0.11-shaped-45 | fr | 4.69 | 3.59 | 8.09 | -4.09 | 0.49 | NO | NO | 22 | 14 |
| supertonic/0.11-shaped-45 | es | 4.69 | 3.59 | 8.09 | -4.09 | 0.49 | NO | NO | 22 | 14 |
| piper/live-0.10-flat | en | 1.71 | 1.18 | 2.94 | 1.06 | 1.36 | yes | NO | 40 | 27 |
| piper/live-0.10-flat | fr | 2.13 | 1.47 | 3.68 | 0.32 | 1.09 | yes | NO | 32 | 21 |
| piper/live-0.10-flat | es | unavailable | — | — | — | — | — | — | — | — |
| piper/0.11-shaped-30 | en | 1.71 | 1.96 | 2.94 | 1.06 | 1.36 | yes | NO | 40 | 27 |
| piper/0.11-shaped-30 | fr | 2.13 | 2.45 | 3.68 | 0.32 | 1.09 | yes | NO | 32 | 21 |
| piper/0.11-shaped-30 | es | unavailable | — | — | — | — | — | — | — | — |
| piper/0.11-shaped-45 | en | 2.56 | 1.96 | 4.41 | -0.41 | 0.91 | NO | NO | 40 | 27 |
| piper/0.11-shaped-45 | fr | 3.20 | 2.45 | 5.52 | -1.52 | 0.72 | NO | NO | 32 | 21 |
| piper/0.11-shaped-45 | es | unavailable | — | — | — | — | — | — | — | — |

`Nominal max s` is the max chunk at effective speed 1.0 with the same
conservative chars/s. `First worst s` is the first chunk target at worst speed.

### What the arithmetic says

- **At default speed** the live 30-char cap is 2.50 s for Supertonic English
  conservative (1.60× headroom), but already 3.12 s (1.28× headroom) at the
  declared French/Spanish bound. The 1.5× target is not universal even before
  the speech-rate slider.
- **At the worst #388 combination (0.5796×)** the live 30-char cap overflows
  the 4 s track for Supertonic in every language: 4.31 s English, 5.39 s
  French/Spanish. It still fits Piper but drops below the 1.5× headroom target
  (1.36× English, 1.09× French).
- **The 45-char candidate is not safe at worst speed** for either provider in
  any language; it overflows 4 s (6.47 s / 8.09 s Supertonic, 4.41 s / 5.52 s
  Piper). D48's 45-char ceiling was arithmetic at the default Supertonic rate
  (14.5 chars/s), not at the slowest #388 combination.
- **The first chunk target also matters** at slow speed: 20 chars is 2.88 s for
  Supertonic English and 3.59 s for French/Spanish, so a "short first piece" is
  only short in wall time when the rate is accounted for.

## What Lane 1 (#651 implementation) must enforce

1. **Make the profile per-provider and explicit.** `TtsProfile` carries
   `first_chunk_target`, `max_chunk`, `growth` and its provider's rate bounds;
   `StreamTextChunker` does not use one global 30-char cap. Keep Piper and
   future providers in the same matrix (the script's provider table is the
   extension point); do not drop Piper.
2. **Apply the effective speed when enforcing the cap.** The max chunk must be
   validated against `Delivery × mood × user speech_rate`, not only the default
   rate. On the current 4 s track and 1.5× headroom target, the worst-case
   ceilings are: Supertonic **18 chars** English, **14** French/Spanish; Piper
   **27** English, **21** French. Hard cap that fits at all (no 1.5× target):
   27 / 22 for Supertonic and 40 / 32 for Piper. If Lane 1 wants a larger cap
   (e.g. 45), it must raise the AudioTrack buffer in the same change and prove
   the device gaps, not silently shrink the headroom.
3. **Bound the first piece and the growth by the same track arithmetic.**
   `first_chunk_target` must fit the track at worst speed (20 chars is already
   2.88–3.59 s for Supertonic); `growth` changes chunk sizes but never overrides
   `max_chunk`. A flat cap is represented as growth 1.0.
4. **Keep the fragment floor visible.** Tiny first chunks can cost ~1.1 s on the
   device; a profile that cuts short to improve latency must still account for
   that floor and the engine's minimum fragment.
5. **Do not turn the baseline into a synthetic gate.** Per D7 / D69 these
   numbers are evidence; the owner listening pass is acceptance. Lane 1 should
   record its chosen profile, the formula/inputs, and before/after device
   numbers (including French/Spanish when measured) rather than asserting a
   numeric threshold the baseline does not have.
6. **Keep the declared bounds labelled.** When a real French/Spanish or Piper
   measurement arrives, replace the 0.80 declared bound in the script and this
   document with its path; until then, the script's
   `unavailable-measurement/declared-bound` label and Piper Spanish
   `unavailable` row stay truthful.

## Lane 1 implementation — #651 core (2026-12-30)

Lane 1 keeps the Lane 0 model above and compiles it into product code (no JSON loader, no
whole-reply synthesis):

- `TtsProfile.kt` compiles `TtsProfiles.SUPERTONIC` (chunked) and `TtsProfiles.SYSTEM`
  (whole utterance). `TtsProfiles.forVoice()` is the extension point; Piper remains on the
  legacy `StreamTextChunker` path until the piper-restore lane adds its own measured values.
- The shipped Supertonic profile uses the conservative rate **12.0 chars/s** (not the host
  14.5 prose point or 13.79 sweep point) and **9.6 chars/s** for the declared fr/es bound.
  Schedule: first **24**, min **12**, max **60**, growth **3.0×**, `silenceScale` **0.2**,
  lead trim **20 ms**, tail trim **30 ms**, seam gap **30 ms**.
- Worst-case track arithmetic uses the slowest shipped combination — Deep **0.88** (stricter
  than the baseline's modeled 0.9), TENSE **0.92**, user `speech_rate` **0.7** = **0.56672**:
  `max(1.1 s, 60 / (9.6 × 0.56672)) = 11.03 s`; × 1.5 headroom = **16.54 s**, rounded up to
  **17.0 s** (`audioTrackSeconds`). Actual headroom is **1.54×**. The stream track is built
  from this field, not a global 4 s constant.
- `SpeechChunker.kt` replaces the flat clause/cap cutter for Supertonic: short first chunk
  (complete sentence or first clause, else word-boundary at the target), sentence-preferred
  later chunks with bounded growth, clause fallback only when the target window is reached,
  explicit buffer-end dot handling (wait below target, settle word-final dot at target so
  there is no mid-reply stall), and `reset()` at stream begin/flush/stop/engine adoption.
- `AudioSeam.kt` trims lead/tail silence to the profile margins and prepends the seam gap
  between streamed chunks; one-shot `play()` uses the same trim (no gap). `SherpaTts` applies
  the user `speech_rate` (0.7–2.0/0.1) on top of Delivery × mood, and System TTS uses it too.
- `scripts/speech_profile_bench.py --check` now verifies the compiled `TtsProfile` constants
  against the baseline arithmetic and fails if the track/field drift. The full gate runs it.

The Lane 0 “live code” 4 s track and flat 30-char cap remain truthful for the legacy
`StreamTextChunker`/Piper path; the Supertonic path above is the 0.11 replacement. Evidence,
commands and the pending owner listening pass are recorded in
`docs/evidence/651-speech-chunking.md`.

## Verification

- `python3 scripts/speech_profile_bench.py --selftest` prints
  `speech-profile-bench self-test: OK` and checks the 168-row grid, extremes,
  schedule arithmetic, 1.1 s floor and headroom.
- `python3 scripts/speech_profile_bench.py --check` prints
  `speech-profile-bench --check: OK` and verifies the compiled `TtsProfile` constants and
  track headroom in `android/app/src/main/java/com/hermesvox/TtsProfile.kt`.
- `python3 scripts/test_speech_profile_bench.py` covers the arithmetic,
  measured-vs-declared rate separation, profile worst-case/caps, report hook
  (`--report`, `--json`), selftest and `--check` CLI; it runs in `scripts/gate.sh`.
- `bash scripts/gate.sh` remains the full gate, including the Kotlin unit suite
  (`SpeechChunkerTest`, `TtsProfileTest`) and `speech_profile_bench.py --check`.

## 0.11 speech evidence handoff — #202/#635 (2026-12-31)

`scripts/speech_rms_bench.py` consumes the chunk schedule exported by Kotlin from the real
`SpeechChunker` (`testdata/speech/chunk-schedule.json`, checked by
`SpeechScheduleExportTest`) and records the Supertonic profile's schedule/duration numbers
plus speech-active RMS/gain when rendered PCM/WAV is supplied. The checked-in numeric record
is `results/speech/0.11-profile-rms.json`; no device PCM was available, so RMS/gain is
recorded as missing-device-audio and the owner listening pass remains pending (D7/D69).
Evidence and missing-device checks are in `docs/evidence/0.11-speech-evidence.md`.
