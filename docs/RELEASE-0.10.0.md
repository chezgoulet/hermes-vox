# Hermes Vox 0.10.0 — The Reset Release

`versionCode` **152**. The Reset Release: a little polish, a little cleanup, dusting off the cobwebs,
and getting development momentum rolling again. Versioning, governance and the roadmap are reset so
they make sense from here.

The R1 lane: the alpha panel and its switches tell the truth, and the
acknowledgement clips actually answer. *"Nothing on the alpha panel is a switch that does nothing,
and it answers me when it acknowledges."*

This preparation changes only the alpha gate and Settings presentation, one opt-in default, which
committed acknowledgement clip plays and how a failed play is logged, and version metadata. It
carries no transport, service-lifecycle or network change. The owner's device sitting, the tag and
the release stay outside this lane.

## Licence — GPL-3.0 stays

Hermes Vox remains GPL-3.0. The planned move to MIT (D55/D57) was withdrawn by the owner on 2026-12-21 (D61); no 0.10.0 artifact shipped under MIT. Prior releases also remain GPL-3.0 and are not re-tagged or deleted.

The runtime is sherpa-onnx 2.0.4 (Piper removed in M1). The M3 licence audit and the M4/M5 contributor-terms work remain: the CLA is replaced by the DCO check (`Signed-off-by`), while `LICENSE`, `NOTICE`, the living docs, F-Droid metadata and the app skill state GPL-3.0. The DCO, CLA retirement, M2 clean-room and M3 audit are kept.

## Also in this release

- **G0 — the gate instruments (#637).** Already in `testing`; no user-visible change. `event=turn`
  carries `route`, `segs` and `lastSound`, `baseline-diff.py` judges an `appGap` row, the success
  sampler keeps ten calls locally with build and gate stamps, `check-docs-tree.py` enforces the
  docs cap, and `count-literals.py` prints the three literal families.
- **M1a — sherpa-onnx 2.0.4 and Piper removed (#636).** Already in `testing`. The runtime is pinned
  to sherpa-onnx 2.0.4, the Piper voices are removed, and Supertonic is the on-device voice with the
  system voice as the fallback.
- **M1b — Supertonic 3 model bundle (#639).** Already in `testing`. The model catalogue ships the
  Supertonic 3 bundle and the fidelity docs record its measured word-loss numbers.
- **M3 — licence audit (#644).** Already in `testing`. `docs/LICENCE-AUDIT.md` audits the tree,
  dependency graph and pinned runtime; the legacy encrypted AAR blob is removed in M5.
- **M4/M5 — CLA to DCO; MIT flip withdrawn.** `.github/workflows/dco.yml` replaces the CLA check. The planned licence/document flip to MIT was withdrawn before release (D61); `LICENSE`, `NOTICE`, the living docs, F-Droid metadata and app skill state GPL-3.0. Prior releases remain GPL-3.0.

## 0. Scope — when the cut begins (2026-12-17)

- [x] Scope published: **what is in, and what is explicitly not in.** In: R1.1, the wake-word
      preview leaves (`WAKE_WORD` out of `FeatureSet`, enrolment screen, manifest/layout/settings
      registrations and false promise removed; live docs say it was removed in 0.10.0); R1.2,
      Digital assistant graduates out of `FeatureSet`/`AlphaBlock` and its ordinary Settings row
      works with the alpha master off; R1.3, `SemanticEndpoint.DEFAULT_ON = false`; R1.4, the warm
      acknowledgement rotation uses committed clips only with `ErClipsTest`; R1.5, the backchannel
      caller reports `reason=clip-missing` with the clip name and `BackchannelTest` pins it;
      versionCode 152 / 0.10.0 with the in-app note and store changelog. Explicitly not in: the
      owner's device sitting (screenshots, assistant tap, twelve paths, baseline/soak, F8, human
      run), tag, release build, artifact and publish; changes to Phone tools, continuous listening
      or Presence behaviour. Already in `testing` for this release: M1b and M3; M4/M5 land
      with this release.
- [x] **What does this touch that a phone can see?** For every change to audio, the service
      lifecycle, the network or the UI, the regression path: UI — Settings home loses the wake row,
      the assistant row leaves the alpha block and opens with the master off, the panel lists four
      sets, semantic endpointing defaults off — covered by path 10 (Settings during a live call)
      and path 1 (install over the previous release keeps settings); audio — which committed
      acknowledgement clip plays and the `reason=clip-missing` log on a failed play — covered by
      paths 3 (call reaches green), 4 (short reply speaks) and 6 (barge-in); the full twelve-path
      walk waits for the owner's device sitting. No network or service-lifecycle change.
- [x] No transport, media or lifecycle change inside a release whose subject is something else:
      the only audio change is selecting an existing committed clip for the acknowledgment and
      logging `reason=clip-missing` (with the clip name) when playback fails; no transport,
      service lifecycle, network path or media pipeline is changed here. M1a's runtime and Piper
      removal were already on `testing` before this lane.

## 1. Build gate

- [x] `bash scripts/gate.sh` prints `GATE-GREEN` on `testing` `5940bc8e` (81fb321 + the release-tracker commit; re-verified 2026-12-29), with every test pass and the parity/mTLS harnesses confirmed.
- [x] Every test that failed during the cut was investigated, not re-run. No test failed in the
      green gate run; the new R1 tests were added and passed.
- [x] `bash scripts/check-version-code.sh --release` prints `a release may be cut` for 152 / 0.10.0.

## 2. Device

- [x] RC cut, `versionCode` bumped, installed **over** the previous release — `versionCode` 152 / 0.10.0 candidate `5697798` installed over 0.9.1.4, then re-sit nightly `81fb321` installed over it on the Pixel 7; versionCode unchanged at 152.
- [ ] `bash scripts/regression-smoke.sh start` / `finish`: which paths it proved, which it returned
      `UNKNOWN` for. — waived: not run for 0.10.0; the two device sittings stand in; tracked in #649.
- [ ] All twelve paths in `docs/REGRESSION.md` walked; the evidence line for each recorded in the
      release document. — waived for this cut: the 2026-12-21 sitting walked R1 screens, behaviour matrix and call paths; the 2026-12-29 focused re-sit closed the Supertonic/Gemma/F8/barge-in failures; a fresh full twelve-path sheet was not re-recorded; tracked in #649.
- [ ] **#209 — the baseline row and the diff.** — waived: baseline-soak was dropped from the phone queue as a non-phone step; no fresh baseline diff was recorded for this candidate; tracked in #649.
- [ ] **F5 — the thirty-minute soak.** — waived: not run during either device sitting; instrument tracked in #624, waiver tracked in #649.
- [x] **F8 — the ten-utterance verdict.** — passed in the 2026-12-29 five-card re-sit on 81fb321: all ten utterances spoken with no dropped words.
- [ ] **#208 — the behaviour matrix** (2a, below), one row per cut. — waived: the owner passed the behaviour-matrix card in the 2026-12-21 sitting; no new row was written to `docs/BEHAVIOUR-MATRIX.md` for this cut; tracked in #208 and #649.
- [x] **A human run**: Christopher — Pixel 7, 2026-12-29 focused re-sit on `81fb321` plus the 2026-12-21 sitting; ordinary short and longer calls during the hands-on QA session; pass. Details withheld at the owner's request.

### 2a. Behaviour matrix (#208)

One device, named once — D29 ruled one, because a matrix nobody can fill is not an instrument. A
second device adds a column; it does not add a second table.

`Pixel 7 (2A091FDH200AJ1) · Android 14 · build 0.10.0-nightly-81fb321 (versionCode 152)`

Every cell is the log line that proves it, or `not run — <why>`. Filled rows live in
`docs/BEHAVIOUR-MATRIX.md`; the first (2026-11-12, Pixel 7, `testing` `7d59e35`) is the pattern.

**Connect** — mode × endpoint state:

| Mode | HTTPS gateway | cleartext refused | wrong key | unreachable |
|---|---|---|---|---|
| Realtime | not re-recorded — waived #649 | not re-recorded — waived #649 | not re-recorded — waived #649 | not re-recorded — waived #649 |
| Enhanced Realtime | not re-recorded — waived #649 | not re-recorded — waived #649 | not re-recorded — waived #649 | not re-recorded — waived #649 |

**Behaviour on the working endpoint:**

| Behaviour | The line that proves it | Result |
|---|---|---|
| barge-in | `outcome=barge-in` | not re-recorded — waived #649 |
| greeting | | not re-recorded — waived #649 |
| Presence cadence | `event=er-soul` | not re-recorded — waived #649 |
| cues, across the ringer matrix | | not re-recorded — waived #649 |
| headset route | | not re-recorded — waived #649 |

## 3. Evidence

- [x] Every number in the release note was measured on **this build**. The note quotes no measured
      numbers; its claims are the shipped-code changes verified by unit tests.
- [x] Every quoted log number names the file, the counting rule, and the script that reproduces it.
      No log number is quoted in the note.
- [x] No claim in the note that nobody can check. Each bullet names a code change pinned by the
      gate's unit tests or the version metadata in this tree.
- [x] Every defect fixed here landed with its catcher, in the same pull request: R1.1
      `AlphaGateTest`/`SettingsAlphaBlockTest`, R1.2 `AlphaGateTest`/`SettingsAlphaBlockTest`,
      R1.3 `SemanticEndpointTest`/`AlphaGateTest`, R1.4 `ErClipsTest`, R1.5 `BackchannelTest`.

## 4. Record

- [x] Every issue this release fixes is closed by it, with the evidence line — or it stays open and the note says so. No open issue is claimed fixed by this cut; #208 remains open and is waived below; the 0.10.0-sweep issues (#559, #589, #596 and the Phone Tools explorations) are already closed.
- [x] This checklist has no unticked line except those explicitly waived, with a reason and a linked issue (#649; #208/#624).
- [x] `docs/RELEASE-0.10.0.md` exists in the tree (the release page reads it).
- [x] The previous APK stays published — v0.9.1.4 remains published; nothing is deleted or re-tagged.

## 5. Cut

- [x] Release built from the SHA that will be tagged; verdict `reproducible — identical payloads` read from `compare.txt` — run 52653339866 built `cc9e7682f26655729c39c64d3f55b22270f896e1`; compare: `VERDICT: reproducible — identical payloads`.
- [x] Artifact verified: SHA-256 `a8a15d63056ee51aa6737abddb94ef910adddd17fed96ee0a9022211a44ad7bb`; badging `com.hermesvox` versionCode 152 versionName 0.10.0; signer `8be7feed8a6135d3d2df8fd51598517dabd4b14ea16a1a02b00c10ea4dcbbb19`.
- [x] `python3 scripts/check-cut.py --file docs/RELEASE-0.10.0.md` prints `CUT-CHECK PASS`: no unanswered box, and no box waived without a reason and a linked issue.
- [ ] Tag and release published; site dispatch sent; installed on a phone and one live call made. — tag `v0.10.0` and GitHub release published on `cc9e7682`, site dispatch sent (`site rebuild requested for v0.10.0`); owner made live calls on the code-identical testing build 81fb321 (versionCode 152); final release APK was not separately installed because the Pixel 7 was not on ADB at cut time — waived for #649.

## Waivers

| Line | Reason | Issue |
|---|---|---|
| §2 regression-smoke, twelve-path sheet, baseline row, F5 soak, #208 matrix row | Not re-recorded in the focused 0.10.0 re-sit; the two device sittings and the green gate stand in; follow up in the next cut | #649 |
