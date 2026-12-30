# 0.11 localisation contract, ratchet and resolver (#528 LOC0–LOC2)

# 0.11 localisation foundation — #528 LOC0–LOC2

Outcome: the localisation contract and foundation before translation: one locale source, resource ownership, a ratchet/baseline, extraction/resolver, and the `auto` language sentinel. D3 = C: 0.11 also includes French and Spanish coverage, which lands in the follow-up coverage lane, not here.

Context: the tree has 24 `<string>` resources versus hundreds of literal `android:text` values and ~1,800 Kotlin sentence literals; `stt_language` is recogniser-only; `WarmTts` hardcodes `Locale.US`; a second platform recogniser `Locale.US` site exists. The 2026-12-16 disposition for #518/#537 was maintainer re-cut with credit under DCO; those old branches do not merge. Under D5/D3, add Spanish alongside French as a 0.11 target.

Do:
1. Write the localisation contract in `docs/` (C1–C9 shape): UI locale is the single source; supported set English + French + Spanish for 0.11; locale resolution from app language with explicit override; recognition follows locale; voice declares capability and only warns (the voice capability set must include Piper when the piper-restore lane lands, alongside Supertonic and system); all user-visible text in resources; speech-intent lists remain per-locale Kotlin; approval/wait are one surface; structural layout rules replace character caps.
2. Add the locale resolver and an `auto` sentinel with a migration path; do not break existing `stt_language` values. Cover API-level differences and the recogniser hard-coded locale sites.
3. Add a machine ratchet/baseline gate that fails on *new* hard-coded user-visible text while accepting the recorded baseline; do not try to translate all strings in this lane.
4. Add focused tests and update doc-truth/skill claims if needed. Keep the full gate green.

> Work only in this worktree and branch. Do not push, open a PR, merge, tag or publish; commit your work locally on the branch. Do not write the vault or use credentials/secrets. Keep unrelated behaviour and tests untouched; never weaken, skip or delete existing tests. Stop any Vite/Chrome/emulator/background processes before finishing. Run the full gate and report its real output plus focused evidence. If a requirement is blocked, write `BLOCKED.md`, commit what safely stands, and say so honestly rather than inventing a result.
