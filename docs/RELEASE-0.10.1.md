# Hermes Vox 0.10.1 — Piper voices restored

`versionCode` **153**. A patch on the shipped 0.10.0 line that restores the Piper voices
alongside Supertonic 3 and the system voice, under GPL-3.0 (issue #653). Supertonic 3 remains
the default on-device voice while experimental when installed; Piper is selectable and the
fallback; the system voice remains the fallback when no on-device model is installed. A stored
user choice is never silently rewritten.

## Runtime finding — sherpa-onnx 2.0.4

`0ddc378` (#636) bumped sherpa-onnx to 2.0.4 and removed Piper because 2.x dropped its built-in
espeak-ng frontend. The actual pinned `sherpa-onnx-2.0.4.aar` still exposes the Piper VITS model
path (`OfflineTtsVitsModelConfig`, `RunVitsPiperOrCoqui`) but has no espeak-ng symbols or data;
its warning says to pass pre-phonemized Unicode codepoints through
`GenerationConfig.phonemeCodepoints` with an external phonemizer such as `piper_phonemize`.

So Piper runs **beside** the unchanged 2.0.4 runtime:

- `scripts/build-piper-phonemize.sh` builds the pinned GPL-3.0 espeak-ng fork
  (`csukuangfj/espeak-ng`, commit `ed530aa…`) and `piper-phonemize` (`f3ff95…`) with NDK r28c
  into `libpiper_phonemize.so` for `arm64-v8a` and `armeabi-v7a`. Both source archives are
  SHA-256 pinned; the script uses the same prefix map / `--build-id=none` reproducibility flags
  as the sherpa build.
- `PiperPhonemizer.kt` calls that library and returns sentence codepoints; `SherpaTts` loads the
  Piper VITS model on 2.0.4 and passes the codepoints in `GenerationConfig.phonemeCodepoints`.
  The Piper model archive supplies `espeak-ng-data`, so no extra download is needed.
- Supertonic 3, its files, its 2.0.4 runtime and the system voice path are unchanged.

## What changed

- **Model catalogue:** the pre-#636 Piper rows are restored with their pinned URLs, SHA-256
  checksums and sizes: `piper-lessac` (en-US LibriTTS-R medium, required/recommended),
  `piper-siwis` (fr-FR Siwis, CC BY 4.0), `piper-tom` (fr-FR Tom, AGPLv3) and `piper-upmc`
  (fr-FR UPMC, CC BY-SA 4.0, two speakers). Supertonic 3 stays at 128.8 MB; the earlier
  `gemma-e2b` pin is kept.
- **Defaults:** `TTS_DEFAULT_ORDER` resolves an unset `tts` pref as `supertonic` → the Piper
  voices → `system`. A stored `piper`, `piper-lessac`, `piper-siwis`, `piper-tom`,
  `piper-upmc`, `supertonic` or `system` token is read as-is, so an existing choice does not
  silently change. The 0.10.0 voice-release/chunking behaviour is preserved (#651 is 0.11 work).
- **Downloader:** Piper archives unpack `<voice>.onnx` as `model.onnx` beside `tokens.txt` and
  `espeak-ng-data`; existing pre-0.10 Piper model directories remain installed.
- **Settings and profiles:** the Voice & sounds text-to-speech picker lists Supertonic 3
  (experimental, default when installed), ``Piper · en-US (on-device, fallback)``, the three
  French voices and System, with a French preview sentence for the French models. The Speaker
  row and pickers are back (eight curated Piper voices plus numeric entry; UPMC's Jessica/Pierre
  names). `ProfileScope` owns all Piper speaker keys again, so profile switching migrations keep
  each engine's speaker separate (`Supertonic` id 7 vs `Piper` id 7).
- **Policy:** `TtsPolicy` maps `piper`/`piper-lessac` to `piper`, names the Piper voices
  honestly in fallback/refusal lines, and `TtsEngineHost` uses Piper as the fallback voice.
  `VoiceSpeakers` restores the Piper speaker counts and defaults.
- **Version and release metadata:** `versionCode` 152 → **153**, `versionName` `0.10.0` →
  **`0.10.1`**, a `ReleaseNote` for 153, `fastlane/metadata/android/en-US/changelogs/153.txt`,
  this document, and the living docs/index/status/fidelity/licence/privacy/F-Droid notes.
- **Licence:** Hermes Vox remains GPL-3.0. The side-by-side `libpiper_phonemize.so` statically
  links the GPL-3.0 espeak-ng fork; `NOTICE` lists espeak-ng, piper-phonemize (MIT wrapper logic)
  and the Piper model terms, including the French voices' full attribution. The 0.10.0 temporary
  Piper removal (M1a/#636) is recorded as history, not rewritten.

## What this does not claim

This patch carries no transport or lifecycle change and does not bring in 0.11 cleanups (Phone
tools stay in the 0.10 line as shipped); it does not change the chunker (#651 owns that), and does
not rewrite the 0.10.0 release note.

## 0. Scope — when the cut begins (2026-12-30)

- [x] Scope published: what is in, and what is explicitly not in. In: Piper model catalogue,
  downloader/install markers, settings rows and speaker pickers, TtsPolicy/TtsEngineHost/
  VoiceSpeakers/ProfileScope restoration, the side-by-side GPL-3.0 phonemizer, restored tests,
  and release metadata for 153 / 0.10.1. Explicitly not in: tag, release build, publish, a
  physical-device pass, 0.11 cleanups, Phone-tools removal, chunker changes (#651), and edits to
  0.10.0 or earlier release notes.
- [x] **What does this touch that a phone can see?** For every change to audio, the service
  lifecycle, the network or the UI: the regression path for every audio / lifecycle / network /
  UI change. Audio/UI: the Voice & sounds picker, Piper speaker row/pickers and French preview,
  engine selection/fallback. Covered by the restored
  and new unit tests (FrenchVoicesTest, PiperRestoreTest, TtsPolicyTest, TtsEngineHostTest,
  VoiceSpeakersTest, ProfileScopeTest, VoiceRecommendationTest) plus the pending device listening
  check in §2; no network or service-lifecycle change.
- [x] No transport, media or lifecycle change inside a release whose subject is something else —
  the release note says so in its first paragraph: the only change is Piper restoration and
  release metadata.

## 1. Build gate

- [x] `bash scripts/gate.sh` prints `GATE-GREEN` (all unit tests, stream parity and mTLS/live
  harnesses pass, with the restored Piper tests included).
- [x] `bash scripts/check-version-code.sh --release` prints `a release may be cut` for 153 /
  0.10.1.
- [x] `python3 scripts/check-doc-truth.py`, `check-skill-claims.py`, `check-docs-tree.py` pass.

## 2. Device

- [ ] Physical-device listening check of the restored Piper en-US and French voices (selection,
  install, migration from a stored Piper choice, and fallback/System order). — waived for this
  preparation: no physical Android device is available in this environment; it remains the
  required hardware pass for #653 before claiming a device verdict.
- [ ] `bash scripts/regression-smoke.sh start` / `finish` and the twelve paths. — waived for
  this preparation (not run; no device hardware here); tracked in #653.

## 3. Evidence

- [x] Focused unit tests cover Piper catalogue/checksums/sizes, voice selection and default
  order, speaker namespaces, `ProfileScope` keys and migrations, French voice
  licence metadata, and the existing Supertonic 3 + system voice behaviour; the full gate runs
  them all.
- [x] Every number/claim in this note is checkable in the tree (`ModelCatalog.kt`,
  `ModelCatalogSupertonicTest`, `ModelSizesTest`, `FrenchVoicesTest`, `VoiceRecommendationTest`,
  `TtsPolicyTest`, `TtsEngineHostTest`, `VoiceSpeakersTest`, `ProfileScopeTest`).

## 4. Record

- [x] Issue #653 is addressed in this patch; a physical-device listening pass remains open
  until hardware is available.
- [x] 0.10.0 and prior release notes/history are untouched.
