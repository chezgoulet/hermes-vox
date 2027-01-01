# 0.11 — Locked-phone approval refusal

Outcome: a spoken or tapped yes to the agent's own approval request is refused while the phone is locked, and the app says why. This recovers the rule that lived only in Phone tools, which 0.11 removes (Roadmap 0.11, D-unit).

Do:
1. Add the locked-screen check at the approval entry points: voice approval (`approvalVoice`), tapped answer (`answerApproval`) and transcription path (`transcribeApproval`) in `VoiceController.kt` (and any shared approval helper they call). A refusal must not consume, approve, or degrade the pending request; it leaves the approval pending until the phone is unlocked.
2. Show a clear message saying the phone must be unlocked to approve; put every user-visible string in Android string resources (en/fr/es) — do not raise the literal ratchet.
3. Add the smallest tests that would catch a regression: locked + voice yes is refused; locked + tap yes is refused; unlocked still approves; pending request survives a locked refusal; the message path is covered. Keep all existing approval and Phone-tools-retirement tests passing.
4. Run `bash scripts/gate.sh`; require `GATE-GREEN`. Update only docs/claims genuinely affected (e.g. `SECURITY.md`, `docs/RELEASE-0.11.0.md` locked-phone limit) without claiming a device pass.
5. Do not tag, publish, push, merge or edit 0.10 history. Commit locally with sign-off; stop any background processes. If a product decision is required, write `BLOCKED.md`.
