# Documentation index

**Rebuilt 2026-11-13.** Current documents only.

- **The plan:** `../ROADMAP.md`, the plan of record since 2026-12-21; the older reasoning about
  what the first good call needs is archived as `archive/PLAN-MVP.md`.
- **The record:** `../TRACKER-STATE.md`, `REGRESSION.md` (twelve paths), `BASELINE.md`,
  `BEHAVIOUR-MATRIX.md`, `TTS-FIDELITY.md`, `SPEECH-PROFILE-BASELINE.md`.
- **Release notes:** `RELEASE-0.11.0.md` (the preparation candidate, not yet tagged),
  `RELEASE-0.10.1.md` (the current published patch), `RELEASE-0.10.0.md` (The Reset Release),
  and the 0.9.1 series notes.
- **The research:** `RESEARCH-2026-10-voice-agents.md` (read as historical — it predates `Overlap` and
  `Resume`), `REVIEW-KYLLENE.md`, `RESEARCH-2027-01-tts-cadence.md`, `SECOND-OPINIONS-2026-11-13.md`.
- **The rules:** `../DECISIONS.md`, `GOVERNANCE.md`, `../SPRINT-PLAN.md` (superseded in sequence by the
  roadmap; still the description of how work is sequenced), `DOC-TRUTH.yml`, and `LOCALISATION.md`
  (the 0.11 localisation contract C1–C9).
- **The past:** `archive/`, 130 files, one line each in [`ARCHIVE.md`](ARCHIVE.md). Nothing there is a
  claim about the current build, and the gate does not check it.

**Two rules for adding a document.** If it describes the current build, it goes here and DOC-TRUTH can
check it. If it is a record of a decision, a build brief or a session, it goes to `archive/` and
`scripts/check-docs-tree.py` will insist on it.
