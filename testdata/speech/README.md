# Speech evidence fixtures (#202 / #635)

**No real redacted field export was available in this worktree.** Every `.log` file here is a
clearly labelled synthetic legacy fixture — constructed from the line shapes in
`VoiceController.kt`, `SherpaTts.kt`, `TtsEngineHost.kt` and `SettingsActivity.kt` — rather
than copied from a reporter's device. They are for the verdict precedence contract and the
Python/Kotlin parity tests, not for device claims.

- `legacy-user-cut.log` — barge / hush cut; verdict `user-cut`.
- `legacy-worker-break.log` — worker broke with no stop asked; verdict `retirement`.
- `retire-after-break.log` — the impossible/bug shape (worker-break followed by retire and
  `reply-end reason=done`); precedence keeps it `retirement`, never `heard-whole`.
- `reason-done.log` — natural `reply-end reason=done`, every chunk synthesized, drain played;
  verdict `heard-whole`.
- `legacy-drain-timeout.log` — drain result `timeout`; verdict `retirement`.
- `legacy-drop.log` — a dropped queued chunk; verdict `retirement`.
- `legacy-synth-failure.log` — explicit `tts-fail` stream-synth; verdict `synthesis`.
- `legacy-short-audio.log` — natural reply whose per-utterance duration is short against the
  effective-speed formula; verdict `synthesis`.
- `legacy-not-enough.log` — missing evidence; verdict `not-enough-log`.
- `enriched-env-cut.log` — the enriched `speech-env`/`utt=`/`chunk`/`rate` line shape as
  emitted by the controller/engine (header, chunk RMS fields, and `reply-end`/`tts-stop`/
  `reveal-freeze` env fields with `chunk=-` when there is no chunk id).
- `multi-utterance-retire.log` — two `utt=`-tagged utterances separated by `tts-retire` plus a
  new-`utt` chunk (first short-audio synthesis, second whole, no `reply-end` on the first);
  expected `[synthesis, heard-whole]` in both implementations.
- `freeze-complete-no-reply-end.log` — freeze at the end (`chars=30 of=30`) with a
  `tts-retire` but no `reply-end`; verdict `heard-whole` in both implementations.
- `freeze-short-no-retire.log` — froze short with a chunk line but no `tts-retire` witness;
  verdict `not-enough-log` (missing `tts-retire`) in both implementations.

No fixture claims an S24, a Piper measurement, or a listener result. Piper measurement and
acceptance belong to the piper-restore lane (#653); the reporter's S24 claims in #635 need
device/reporter evidence and are recorded as missing-device checks, not reproduced here.
