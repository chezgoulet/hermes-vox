# 0.11 speech evidence, report and listener triage (#202 / #635)

Outcome: make speech cut-off and loudness reports triageable from the app's own log and from
a bounded, copyable speech report, and provide the matching RMS/gain handoff bench for the
#651 exported chunk schedule. Version/release stays 0.10.1.

Context: #528 localisation foundation/coverage already merged at base (30d405e2 and earlier);
this lane does not redo it. #202 needs the truncation triage to read one verdict contract in
Kotlin and Python, and #635 needs evidence fields that identify the utterance, profile,
engine, voice, applied rate, output route, stream volume, Presence gate and speech-active
level without inventing device measurements.

Do:
1. Add the structured speech environment (`event=speech-env` plus per-line fields) and attach
   it to speech events/chunks, using the engine's actually applied rate where available.
2. Add a bounded, copyable speech report (speech lines only, header, line/byte bounds,
   `truncated=` marker) wired into Settings → Debug so it is reachable without scrolling the
   full log.
3. Define one verdict precedence contract, mirrored by `SpeechVerdicts` in Kotlin and
   `scripts/truncation-triage.py` in Python, and pin both implementations against the same
   synthetic legacy fixtures.
4. Add the speech-active RMS/gain recipe and Python bench handoff consuming the Kotlin
   `SpeechScheduleExport` schedule; record numeric results as evidence, with owner listening
   as the acceptance (D7/D69), and check the checked-in results for drift in the gate.
5. Keep claims honest: no device/listening results invented, no Piper measurement claimed
   (owned by #653), and no real redacted field log claimed where fixtures are synthetic.
6. Add focused tests and update doc-truth/skill claims; keep the full gate green.

Out of scope: localisation contract/resolver/ratchet (#528), piper-restore (#653), fixes to the
device S24 reports not reproduced here.

Acceptance: focused Python/Kotlin tests pass, `bash scripts/gate.sh` is green, and
`docs/evidence/0.11-speech-evidence.md` records the evidence, numeric results and missing-device
checks honestly. Acceptance decision remains `pending-owner-listening`.
