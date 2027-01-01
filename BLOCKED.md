# BLOCKED — 0.11 truth pass and release preparation

What safely stands and is committed on this branch:

- The docs/skill/ROADMAP truth sweep: no current document promotes Phone tools, uses the
  multi-set Presence alpha panel or stale 0.9.x plan numbers; Piper and Supertonic 3 are both
  supported; the rolling/candidate channel process is reflected in the process docs.
- The 0.11 release preparation: `versionCode` 154 / `versionName` 0.11.0, the in-app 154 release
  note in en/fr/es resources, `fastlane/.../changelogs/154.txt`, and
  `docs/RELEASE-0.11.0.md` with the landed evidence and the owner/device checks left open.
- The full gate result is recorded in `docs/RELEASE-0.11.0.md` and in the branch report.

**Blocked:** the 0.11 roadmap unit **“Locked phone, no approval”** is not implemented on this
tree. `ROADMAP.md` (0.11.0) requires a spoken yes to the agent's own approval request to be
refused while the phone is locked, with the app saying why; `SECURITY.md` still records that a
spoken or tapped yes counts while the phone is locked, and the approval path in
`VoiceController.kt` has no keyguard check. This lane is a truth pass and release preparation,
so it records the gap honestly instead of claiming the unit shipped.

**What must happen before a stable cut:** either land the locked-phone approval refusal with its
tests and localised copy (and update the docs/skill claims to match), or have the owner explicitly
descope that roadmap unit in `ROADMAP.md` and the cut tracker. Also still pending are the owner's
public note posting (`docs/NOTE-0.11-PHONE-TOOLS.md` is a draft), the CI rename of the rolling
channel's legacy nightly filenames/tag prefix, and every device/owner check in `docs/RELEASE-0.11.0.md`
§2 and §5. No tag or publication was made.
