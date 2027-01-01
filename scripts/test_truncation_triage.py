#!/usr/bin/env python3
"""Self-test for truncation-triage.py: each cause, from the lines that decide it."""
import importlib.util
from pathlib import Path

spec = importlib.util.spec_from_file_location("tt", Path(__file__).with_name("truncation-triage.py"))
tt = importlib.util.module_from_spec(spec); spec.loader.exec_module(tt)

def v(log): return [x[0] for x in tt.triage(log.strip().splitlines())]

# The user cut in: not a truncation.
assert v("""
D supertonic chunk 44100 smp @44100Hz (20 ch)
D event=tts-stop reason=barge-in msSinceBarge=40 cancelToSilenceMs=3
D event=reveal-freeze reason=barge-in chars=10 of=60
D event=reply-end gen=4 reason=cancelled cause=barge-in
""") == ["user-cut"]

# The order #240 writes a cut in: reply-end first, then the stop, then the freeze; then the
# next reply starts. Two replies, the first a user cut, the second heard whole.
assert v("""
D supertonic chunk 44100 smp @44100Hz (20 ch)
D event=reply-end gen=4 reason=cancelled cause=hush
D event=tts-stop reason=hush msSinceBarge=0 cancelToSilenceMs=2
D event=reveal-freeze reason=hush chars=9 of=40
D supertonic chunk 88200 smp @44100Hz (30 ch)
D event=reveal-freeze reason=done chars=30 of=30
D event=tts-retire gen=5 chunks=1 ms=2100
""") == ["user-cut", "heard-whole"]

# A worker break nobody asked for: the retirement bug.
assert v("""
D supertonic chunk 44100 smp @44100Hz (20 ch)
D event=tts-stop gen=5 worker-break chunkIdx=2
D event=reveal-freeze reason=stop chars=20 of=60
D event=tts-retire gen=5 chunks=1 ms=900
""") == ["retirement"]

# Frozen short although every chunk was synthesized: the audio was cut.
assert v("""
D supertonic chunk 44100 smp @44100Hz (20 ch)
D supertonic chunk 44100 smp @44100Hz (20 ch)
D event=reveal-freeze reason=stop chars=22 of=40
D event=tts-retire gen=6 chunks=2 ms=2100
""") == ["retirement"]

# Heard whole.
assert v("""
D supertonic chunk 88200 smp @44100Hz (30 ch)
D event=reveal-freeze reason=done chars=30 of=30
D event=tts-retire gen=7 chunks=1 ms=2100
""") == ["heard-whole"]

# A chunk far too short for its text: the synthesizer.
assert v("""
D supertonic chunk 4410 smp @44100Hz (60 ch)
D event=tts-retire gen=8 chunks=1 ms=300
""") == ["synthesis"]

# Not enough to say.
assert v("""
D event=tts-stop gen=9 reason=stop-unknown
""")[0] in ("not-enough-log", "user-cut")

# ---- #202 verdict precedence contract and synthetic legacy fixtures ----------

assert tt.PRECEDENCE == (
    "user-cut", "worker-break", "drain", "drop", "synth-failure",
    "natural-completion", "not-enough-log",
)

# Precedence: user-cut beats worker-break, drain, drop, synth-failure and natural completion.
assert v("""
D supertonic chunk 4410 smp @44100Hz (60 ch)
D event=tts-stop gen=1 worker-break chunkIdx=2
D event=tts-drain result=timeout forced=false
D event=tts-drop reason=reply-ended gen=1 source=queue
D event=tts-fail engine=supertonic reason=stream code=stream-synth
D event=tts-retire gen=1 chunks=1 full=false
D event=reply-end gen=1 reason=cancelled cause=barge-in
""") == ["user-cut"]

# Precedence: worker-break beats drain/drop/synth/natural.
assert v("""
D supertonic chunk 4410 smp @44100Hz (60 ch)
D event=tts-stop gen=2 worker-break chunkIdx=2
D event=tts-drain result=timeout
D event=tts-drop reason=reply-ended gen=2 source=queue
D event=tts-fail engine=supertonic code=stream-synth
D event=tts-retire gen=2 chunks=1 full=true
D event=reply-end gen=2 reason=done
""") == ["retirement"]

# Precedence: drain timeout beats drop/synth/natural.
assert v("""
D supertonic chunk 88200 smp @44100Hz (30 ch)
D event=tts-drain result=timeout
D event=tts-drop reason=reply-ended gen=3 source=queue
D event=tts-fail engine=supertonic code=stream-synth
D event=tts-retire gen=3 chunks=1 full=true
D event=reply-end gen=3 reason=done
""") == ["retirement"]

# Precedence: drop beats synth-failure and natural completion.
assert v("""
D supertonic chunk 88200 smp @44100Hz (30 ch)
D event=tts-drop reason=reply-ended gen=4 source=queue
D event=tts-fail engine=supertonic code=stream-synth
D event=tts-retire gen=4 chunks=1 full=true
D event=reply-end gen=4 reason=done
""") == ["retirement"]

# Per-utterance duration uses the effective-speed formula (rate from the chunk/env line).
short = v("""
D event=speech-env profile=supertonic rate=0.56672 utt=gen5
D supertonic chunk 22050 smp @44100Hz (60 ch) profile=supertonic rate=0.56672 utt=gen5
D event=tts-drain result=played utt=gen5
D event=tts-retire gen=5 chunks=1 full=true utt=gen5
D event=reply-end gen=5 reason=done utt=gen5
""")
assert short == ["synthesis"], short

# Same 0.5 s chunk at the default speed is still short? 60 chars at 9.6 cps expects
# 6.25 s, threshold 2.5 s; a long-enough 3 s clip is heard whole.
ok = v("""
D event=speech-env profile=supertonic rate=1.0 utt=gen6
D supertonic chunk 132300 smp @44100Hz (60 ch) profile=supertonic rate=1.0 utt=gen6
D event=tts-drain result=played utt=gen6
D event=tts-retire gen=6 chunks=1 full=true utt=gen6
D event=reply-end gen=6 reason=done utt=gen6
""")
assert ok == ["heard-whole"], ok

# The checked-in synthetic legacy fixtures (clearly labelled; no real export available).
from pathlib import Path

FIXTURES = Path(__file__).resolve().parent.parent / "testdata" / "speech"
EXPECTED = {
    "legacy-user-cut.log": "user-cut",
    "legacy-worker-break.log": "retirement",
    "retire-after-break.log": "retirement",
    "reason-done.log": "heard-whole",
    "legacy-drain-timeout.log": "retirement",
    "legacy-drop.log": "retirement",
    "legacy-synth-failure.log": "synthesis",
    "legacy-short-audio.log": "synthesis",
    "legacy-not-enough.log": "not-enough-log",
    "enriched-env-cut.log": "user-cut",
    "freeze-complete-no-reply-end.log": "heard-whole",
    "freeze-short-no-retire.log": "not-enough-log",
}
for name, want in EXPECTED.items():
    got = [x[0] for x in tt.triage((FIXTURES / name).read_text().splitlines())]
    assert got == [want], (name, got, want)

# Multi-utterance logs group by utt and by the retire boundary before the next chunk.
multi = (FIXTURES / "multi-utterance-retire.log").read_text().splitlines()
got = [x[0] for x in tt.triage(multi)]
assert got == ["synthesis", "heard-whole"], got

# The next chunk closes a retired group even when utt is unchanged.
retire_boundary = v("""
D supertonic chunk 4410 smp @44100Hz (60 ch)
D event=tts-retire gen=1 chunks=1 full=true
D supertonic chunk 88200 smp @44100Hz (30 ch)
D event=tts-retire gen=2 chunks=1 full=true
""")
assert retire_boundary == ["synthesis", "heard-whole"], retire_boundary

# A lone non-start event creates no reply group.
assert v("D event=tts-speak engine=supertonic reason=stream chars=20 utt=gen1") == []
print("truncation-triage self-test: OK")
