# Hermes Vox 0.11.0 — Smaller and honest

`versionCode` **154**. *"It does one job, and it says who made it."*

This preparation turns the landed 0.11 work into the release candidate: Phone tools is removed
and the app says it is independent, Alpha features has one Presence set, the interface speaks
English, French and Spanish, Supertonic 3 uses sentence-aware chunks and one speech-rate axis,
and a private CA or pinned server certificate can be trusted per HTTPS origin. The tag, release
build, publication and owner/device pass stay outside this lane; 0.10.0 and earlier release
history are untouched.

## What changed

- **Phone tools is removed (D59, #653's sibling removal lane).** The phone MCP server, its
  grants, screens, settings and permissions are gone. An upgrade deletes the old token, per-group
  choices, audit history and folder access, and keeps notes the agent saved
  (`PhoneToolsRetired.kt`, `PhoneToolsRetiredTest`). File sharing and the agent's own approval
  cards still work.
- **Independent app.** "Independent app. Not made by or affiliated with Nous Research." appears on
  the first screen, in About and in the store text.
- **One Presence toggle (D62).** Alpha features keeps one set, Presence. Continuous listening and
  turn-taking keep their entries in Hearing but have no alpha toggles of their own; the old
  dependency rule is structural (`AlphaGateTest`, `SettingsAlphaBlockTest`).
- **Localisation foundation and French/Spanish coverage (D65/#528).** One `app_language` source
  (`auto` plus en/fr/es), resource-backed UI copy, per-locale speech-intent lists, recogniser and
  voice-capability checks; preliminary French and Spanish coverage with full L4 native approval
  still pending (`LocalisationTest`, `LocalisationCoverageTest`, `docs/LOCALISATION.md`, literal
  ratchet unchanged at 1813 Kotlin sentence literals).
- **Sentence-aware speech, speed control and per-provider profile (D63/#651/#388).** Supertonic 3
  replies use `SpeechChunker` and the compiled `TtsProfiles.SUPERTONIC` profile (24-char first
  piece, bounded growth to 60 chars, 17 s track); Piper stays on the legacy `StreamTextChunker`
  until a measured Piper profile lands. `SpeechRate` is the single per-profile `speech_rate` axis
  (0.7–2.0 in 0.1 steps, default 1.0; Delivery presets Natural 1.0 / Bright 1.1 / Deep 0.9),
  applied by Supertonic, Piper and System TTS; Settings → Voice & sounds shows the same axis as
  the **Speech playback speed** slider (localised label/a11y, release and non-touch preview,
  Delivery resync)
  (`SpeechChunkerTest`, `TtsProfileTest`, `SpeechRateTest`, `SpeechRateWiringTest`,
  `SpeechRateUiTest`, `scripts/speech_profile_bench.py --check`).
- **Per-origin server certificate trust (#629, D66).** A private CA or pinned leaf certificate can
  be approved for one HTTPS origin by SHA-256, fails closed, keeps host-name/validity checks, and
  clears on address edit (`ServerTrustTest` 32 cases; `docs/SERVER-CERTIFICATE.md`).
- **Profile honesty and per-origin mTLS.** Profile refresh probes with saved keys, keeps the
  refused-key snapshot honest by address, and localises the switcher copy. Per-origin client
  certificates select the same origin's certificate for probes and live connections
  (`MtlsConfigTest`, `ProfilesAsk`/`ProfileSheet` tests).
- **Locked-phone approval refusal (Roadmap 0.11, D-unit).** A spoken or tapped yes to the agent's
  own approval request is refused while the phone is locked; the request stays pending and
  answerable after unlock, and the app says why in en/fr/es (`ApprovalLock`, `LockedApprovalTest`).
- **Presence bundle behind the gate (D68, #228/#229).** Continuous capture keeps one recorder
  session across turns; semantic endpointing keeps `PROVISIONAL` snapshots internal and commits
  once. The bundle remains default-off and experimental until the device evidence checklist in
  `docs/evidence/228-229-presence-bundle.md` is filled.
- **Truth pass.** Current docs, the app skill and the roadmap no longer promote Phone tools, the
  old multi-set alpha panel or stale 0.9.x plan numbers. Piper and Supertonic 3 are both supported;
  Supertonic 3 is the default on-device voice while experimental and the default once out of
  experimental. The rolling/candidate channel process is reflected in `docs/RELEASE-PROCESS.md`,
  `docs/GIT-FLOW.md`, `CONTRIBUTING.md` and `docs/GOVERNANCE.md`.
- **Release metadata.** `versionCode` 153 → **154**, `versionName` `0.10.1` → **`0.11.0`**, the
  in-app `ReleaseNote` for 154 (title/bullets in localised string resources),
  `fastlane/metadata/android/en-US/changelogs/154.txt`, and this document.

## Known limits and outstanding items before a stable cut

- **Locked-phone approval refusal is implemented in code, not device-verified.** The keyguard
  check refuses a spoken or tapped yes while locked, leaves the request pending, and says why in
  en/fr/es (`LockedApprovalTest`); no phone was used to exercise it in this lane.
- **Device and owner evidence is still pending** for the 0.11 units: the twelve regression paths,
  #208 matrix row, #209 baseline diff, F5 soak, F8 ten utterances, the locked-phone refusal device
  pass, Presence bundle device checklist (#228/#229), speech listening pass (#651/D69) and the
  approved-server-certificate device pass (#629). None is claimed as passed here.
- **The public removal note is still a draft.** `docs/NOTE-0.11-PHONE-TOOLS.md` is prepared for the
  owner to post before the candidate (D45); this lane cannot post it.
- **Channel names in CI still use the legacy nightly filenames/tag prefix.** The process documents
  describe the Rolling channel (formerly nightlies/testing) and the stable candidate gate; the
  workflow rename and a completed candidate pass are owner/CI work, not claimed here.

## 0. Scope — when the cut begins (2026-12-31)

- [x] Scope published: **what is in, and what is explicitly not in.** In: Phone tools removal and
  retirement cleanup, independence disclaimer, one Presence alpha set, localisation foundation and
  preliminary French/Spanish coverage, sentence-aware chunking and per-provider profile, one
  speech-rate axis, per-origin server certificate trust, profile honesty/per-origin mTLS,
  Presence bundle code behind the gate (default-off), locked-phone approval refusal, docs truth
  pass, and release metadata for 154 / 0.11.0. Explicitly not in: tag, release build, artifact
  publication, site dispatch, the owner/device pass, and any edit to 0.10.0 or earlier release
  notes/history.
- [x] **What does this touch that a phone can see?** Covered by **the regression path for every
  audio / lifecycle / network / UI change**: 1 (install over previous: settings migration, phone
  tools retirement, alpha selection, localisation), 3/4/5/6 (call, short/long replies, barge-in
  with the new chunker/rate), 7 (Presence bundle), 8/9 (profile refresh/switch and TLS/probe
  wiring), 10 (Settings during a call: one Presence toggle, French/Spanish copy). The
  approved-server-certificate device pass is in `DEVICE_VERIFY.md`; the Presence checklist is in
  `docs/evidence/228-229-presence-bundle.md`; the speech listening pass is in
  `docs/evidence/651-speech-chunking.md`. All are listed in §2 as pending.
- [x] **No transport, media or lifecycle change inside a release whose subject is something else**
  — answered **not claimed**: 0.11 is a multi-unit release whose declared subjects include a
  transport/trust change (per-origin server certificate), speech synthesis changes, UI
  localisation and the default-off Presence bundle. This release note states those changes rather
  than claiming they ride inside an unrelated release.

## 1. Build gate

- [x] `bash scripts/gate.sh` prints `GATE-GREEN` on this branch (based on `testing` @ `fb337c82`,
  with the 0.11 lanes including this speed-control branch): observed 2027-01-01 — pinned runtime
  fetched/verified, all instrument self-tests OK, `check-skill-claims` 459 claims (0 stale),
  `check-doc-truth` 76 invariants hold, docs tree 52 current / 130 archived / 0 stray (cap 60),
  literal ratchet OK (`1813/52/26/53`), debug APK `hermes-vox-0.11.0.apk` built, stream parity 17
  fixtures, `StreamParityTest` 2, `MtlsConfigTest` 11, `MtlsKeyManagerTest` 6, `MtlsHandshakeTest`
  3, `MtlsEntityTest` 2, `ServerTrustTest` 32, `LiveGatewayTest` 7, `LockedApprovalTest` 5, last
  line `GATE-GREEN`.
- [x] Every test that failed during the cut was investigated, not re-run. (No test failed in the
  gate run above; nothing was skipped, weakened or deleted.)
- [x] `bash scripts/check-version-code.sh --release` prints `a release may be cut` — observed:
  `check-version-code: 154 > v0.10.1 (153) — a release may be cut`.

## 2. Device

- [ ] RC cut, `versionCode` bumped, installed **over** the previous release. — pending owner/device
  pass; no APK was installed in this lane.
- [ ] `bash scripts/regression-smoke.sh start` / `finish`: which paths it proved, which it returned
  `UNKNOWN` for. — pending owner/device pass (no device in this environment).
- [ ] All twelve paths in `docs/REGRESSION.md` walked; the evidence line for each recorded in the
  release document. — pending owner/device pass.
- [ ] **#209 — the baseline row and the diff.** — pending owner/device pass (#209); no fresh row
  taken for this candidate.
- [ ] **F5 — the thirty-minute soak.** — pending owner/device pass (#624/#649); not run here.
- [ ] **F8 — the ten-utterance verdict.** — pending owner/device pass; not run here.
- [ ] **#208 — the behaviour matrix** (2a, below), one row per cut. — pending owner/device pass
  (#208); the 0.11.0 candidate row is blank in `docs/MATRIX.md`.
- [ ] **A human run**: named owner or volunteer — pending owner/device pass (D41). This lane is the
  preparation, not the run.
- [ ] **Presence bundle device evidence** — pending checklist in
  `docs/evidence/228-229-presence-bundle.md` (#228/#229); D68 keeps the bundle default-off.
- [ ] **Speech listening pass** — pending owner listening pass (#651, D69); no phone was used.
- [ ] **Approved server certificate device pass** — pending owner/device pass (#629;
  `DEVICE_VERIFY.md`).
- [ ] **Locked-phone approval refusal device check** — code and off-device tests landed
  (`LockedApprovalTest`); pending owner/device pass (locked refuses a yes and says why, unlocked
  still approves, the pending request survives).

### 2a. Behaviour matrix (#208)

One device, named once — D29 ruled one, because a matrix nobody can fill is not an instrument. A
second device adds a column; it does not add a second table.

`<device> · Android <version> · build 0.11.0 (versionCode 154)`

Every cell is the log line that proves it, or `not run — <why>`. Filled rows live in
`docs/BEHAVIOUR-MATRIX.md`; the first (2026-11-12, Pixel 7, `testing` `7d59e35`) is the pattern.

**Connect** — state × endpoint state:

| State | HTTPS gateway | cleartext refused | wrong key | unreachable |
|---|---|---|---|---|
| Presence off | pending owner/device pass | pending owner/device pass | pending owner/device pass | pending owner/device pass |
| Presence on | pending owner/device pass | pending owner/device pass | pending owner/device pass | pending owner/device pass |

**Behaviour on the working endpoint:**

| Behaviour | The line that proves it | Result |
|---|---|---|
| barge-in | `outcome=barge-in` | pending owner/device pass |
| greeting | | pending owner/device pass |
| Presence cadence | `event=er-soul` | pending owner/device pass |
| cues, across the ringer matrix | | pending owner/device pass |
| headset route | | pending owner/device pass |

## 3. Evidence

- [x] Every number in the release note is from the landed tree or its checked-in evidence; no
  number is quoted as a device measurement. The note quotes the literal baseline and the code
  constants that are pinned by tests.
- [x] Every quoted log number names the file, the counting rule, and the script that reproduces it
  — none is quoted in this note beyond fixture/rule names; the evidence files are named above.
- [x] No claim in the note that nobody can check: each bullet names landed code, a test, a gate
  check, or is listed as pending/blocked in this document.
- [x] Every defect fixed by the landed 0.11 lanes arrived with its catcher in the same lane:
  `PhoneToolsRetiredTest`, `AlphaGateTest`/`SettingsAlphaBlockTest`, `LocalisationTest`/
  `LocalisationCoverageTest`, `SpeechChunkerTest`/`TtsProfileTest`/`SpeechRateTest`/
  `SpeechRateWiringTest`/`SpeechRateUiTest`/`SettingsMicSeekBarTest`,
  `ServerTrustTest`, `ContinuousCaptureTest`/`FrenchEndpointBenchTest`, `LockedApprovalTest`,
  `ReleaseNotesTest`, and the existing profile/mTLS suites.

## 4. Record

- [x] No issue is claimed closed by this preparation; the cut closes each landed issue with its
  evidence line, and the outstanding device items stay open until their evidence exists.
- [ ] This checklist has no unticked line except those explicitly waived, with a reason and a
  linked issue. — **not yet true:** §2 and §5 carry the pending owner/device/cut items above; no
  waiver is invented for them.
- [x] `docs/RELEASE-0.11.0.md` exists in the tree (the release page reads it).
- [x] The previous APK stays published — v0.10.1 remains published; nothing is deleted or re-tagged.

## Candidate process

The stable release is first published as a **candidate** (ROADMAP rule 5, D60). It ships when
three testers on different phones approve, or after seven days, whichever comes first. With no
reports, the release note says *not independently tested*. Urgent fixes skip the wait. This lane
does not publish a candidate, does not tag, and does not claim either approval or a seven-day
window has elapsed.

## 5. Cut

- [ ] Release built from the SHA that will be tagged; verdict
  `reproducible — identical payloads` read from `compare.txt`. — pending owner/CI; not run here.
- [ ] Artifact verified: hash, badging, signer `8be7feed…`. — pending owner/CI; not run here.
- [ ] `python3 scripts/check-cut.py --issue <tracker>` prints `CUT-CHECK PASS`: no unanswered box,
  and no box waived without a reason and a linked issue. — pending owner/device pass; the tracker
  is **not** closed yet.
- [ ] Candidate published; three testers on different phones approved or seven days passed (or an
  urgent fix skipped the wait); with no reports the note says *not independently tested*. —
  pending owner/process.
- [ ] Tag and release published; site dispatch sent; installed on a phone and one live call made.
  — pending owner; this lane was instructed not to tag or publish.

## Waivers

| Line | Reason | Issue |
|---|---|---|
| none | No waiver is claimed in this preparation; every unrecorded device/owner/cut item stays open in §2/§5. | — |
