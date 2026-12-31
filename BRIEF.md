# 0.11 truth pass and release preparation

# 0.11 truth pass and release preparation (on deck until all 0.11 lanes land)

Outcome: the 0.11 release candidate is truthful and ready for the owner/device pass. This lane is ON DECK: queue it only after every 0.11 build lane has landed and its bead is closed.

Do:
1. Sweep docs/skills/ROADMAP for stale 0.9.x plan numbers, Phone tools advice, old Presence alpha toggles, and claims contradicted by 0.11 changes; fix them. Piper is restored in 0.11 (#653), so ensure docs state Piper and Supertonic 3 are both supported and that Supertonic is the default once out of experimental.
2. Prepare 0.11 release notes/tracker from the landed evidence; ensure the candidate process (rolling/candidate channels, locked-phone approval rule if owner includes it) is reflected; do not tag or publish.
3. Run `bash scripts/gate.sh`; report exact results and remaining owner/device checks. Do not touch 0.10.0 release notes/history.

> Work only in this worktree and branch. Do not push, open a PR, merge, tag or publish; commit your work locally on the branch. Do not write the vault or use credentials/secrets. Keep unrelated behaviour and tests untouched; never weaken, skip or delete existing tests. Stop any Vite/Chrome/emulator/background processes before finishing. Run the full gate and report its real output plus focused evidence. If a requirement is blocked, write `BLOCKED.md`, commit what safely stands, and say so honestly rather than inventing a result.
