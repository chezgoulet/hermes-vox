# BRIEF — hermes-vox M1b: Supertonic 3 bundle + doc audit

Repo: `chezgoulet/hermes-vox`. Worktree: `/home/c/big/git/hermes-vox-wt/m1b`, branch `feat-m1b` off
`origin/testing` (M1a and G0 are in testing now). Commit locally on this branch; do NOT push, do NOT open
a PR.

Read first: `docs/DECISIONS.md` D48 (lines 1397–1436: Supertonic stays experimental; the fragment word loss
is model-specific — **Supertonic 3** `sherpa-onnx-supertonic-3-tts-int8-2026-05-11` reads 1.7 / 0.8 / 0.8 /
5.1 % where v1.6 read 3.4 / 11.0 / 22.9 / 15.3 %), `docs/TTS-FIDELITY.md`, `results/tts-fidelity/*.json`,
`android/app/src/main/java/com/hermesvox/ModelCatalog.kt` (the `supertonic` ModelSpec at ~line 60: filename
`sherpa-onnx-supertonic-tts-int8-2026-03-06.tar.bz2`, size 84.7 MB, release URL, required-file list at
~line 260), `SherpaTts.kt` (SUPERTONIC enum), `SettingsActivity.kt` voice labels, `scripts/gate.sh`,
`docs/DOC-TRUTH.yml`, `skills/hermes-vox-app/SKILL.md`.

Goal (M1b of the MIT migration's M1 milestone, #589 folded in): ship Supertonic 3 as the Supertonic model
bundle in the catalogue and make every doc/claim about the Supertonic word-loss numbers and file names
true again.

## 1. Model catalogue row: Supertonic 3

- Confirm the release asset name and files for Supertonic 3 on k2-fsa/sherpa-onnx's tts-models releases
  (`sherpa-onnx-supertonic-3-tts-int8-2026-05-11.tar.bz2` per D48; check the release's actual asset name,
  size, and the files it contains — do not invent a checksum or a file list: download it on the build
  host, list the archive, fill the required-file list at `ModelCatalog.kt` ~line 260 from what the archive
  really has, and record the real size).
- Update the `supertonic` ModelSpec row: filename, size, URL (release tag `tts-models`), and the display
  label/voice count if the model's voices changed (check the archive's sidecar/files; keep the label
  truthful). Keep the model id `supertonic` and the ten-voices UX unless the model itself changes it.
- If `ModelCatalog` validates sizes/URLs in a test, update the test fixture numbers to the real values.
- Do not change the default voice (D48: Supertonic stays an option) and do not change chunking caps.

## 2. Audit the claims that name the Supertonic numbers

- Grep the live docs (not `docs/archive/**`) for Supertonic, v1.6 and the old numbers
  (`13–27%`, `84.7 MB`, `2026-03-06`, `ten voices`, `0.8–5.1`): `docs/TTS-FIDELITY.md` (add the v3 row/data
  reference if the results JSON exists: `results/tts-fidelity/sweep-v3.json`), `docs/PLAN-MVP.md`,
  `docs/ARCHITECTURE.md`, `docs/BASELINE.md`, `docs/DECISIONS.md` D48 (leave the decision history intact;
  only fix statements that are now false about what ships), `skills/hermes-vox-app/SKILL.md` and
  `docs/DOC-TRUTH.yml` where a claim literal your change breaks. Historical release notes stay untouched.
- If a live claim quotes the old model filename or size, update it to Supertonic 3's; if a claim quotes the
  bench numbers, they must match `results/tts-fidelity/sweep-v3.json` (or state the source path).

## Files you may touch

`android/app/src/main/java/com/hermesvox/ModelCatalog.kt`, `SherpaTts.kt` / `SettingsActivity.kt` only if
the model's voices/label truly change, tests under `android/app/src/test/java/com/hermesvox/**`,
`docs/TTS-FIDELITY.md`, `docs/DOC-TRUTH.yml`, `skills/hermes-vox-app/SKILL.md`, other live docs named above
only where a sentence becomes false. Nothing else — no release/CLA/version files, no new runtime, no
chunking changes.

## Acceptance (the controller re-runs these in a fresh checkout; they must pass there)

1. `bash scripts/gate.sh` — exit 0, last line `GATE-GREEN`, docs count and literal count lines present.
2. The `supertonic` catalogue row names the verified Supertonic 3 archive URL/size, and the required-file
   list matches the real archive; a unit test pins the row's filename and required files.

## Report

Files changed, the verified asset facts (URL, size, file list from `ls`/`tar -tf` output), commands with
output tails, `git diff --stat`, anything not closed with the exact reason.

## Do-not list

- No push, no PR, no issue/comment, no message anywhere else.
- No default-voice change, no chunk-cap change, no binary committed; no changes under `docs/archive/**`.
