# Hermes Vox — Roadmap

**Adopted by the owner, 2026-12-21 (D58–D60).** Replaces the G0/R1–R5/P/C series of 2026-11-19. The old
series stays in git.

---

## What Vox is

**The best open, self-hosted voice for your own Hermes agent on Android, with no closed cloud
needed.** Hearing, speech and turn-taking run on the phone. Reasoning, tools and memory stay with the
agent.

- **Who it is for:** the owner's household first, and the community that has formed around the app.
- **What it is not:** a general Hermes client, a phone-automation tool, or a front end for a closed
  voice service.
- **Presence** is the lab, and the feature that sets the app apart.

**Why this needed restating.** Nous Research released an official app, Hermes Mobile, on 2026-12-16.
It connects to self-hosted gateways and has a live voice mode. Vox competes on voice quality,
privacy and openness, and not on chat, files or session management.

**When to change course.** Every three months, compare the two on the same phone. If the official app
has good on-device voice, Vox becomes the Presence lab and offers its voice work upstream.

---

## Rules for the series

1. **One release, one promise.** Each release is one sentence a user could say. It ships when that
   promise is met and waits for no other thread.
2. **Four threads at most:** release, Presence, languages, small fixes.
3. **The order is fixed.** A new idea joins the end of the list or replaces something on it.
4. **Versions:** 0.11.0, 0.12.0 and so on; patches as 0.11.1 (D56).
5. **Two channels (amends D47):**
   - **Rolling** (formerly nightly/testing): every push to `testing`.
   - **Stable**: first published as a candidate. It ships when three testers on different phones
     approve, or after seven days, whichever comes first. With no reports, the note says *not
     independently tested*. Urgent fixes skip the wait.
6. **Every fixed defect lands with the smallest test that would have caught it.**
7. **The default setup is the product.** Measurements are taken on what a new user gets.

---

## Release thread

### 0.10.0 — *"Nothing on the alpha panel is a switch that does nothing."*

Shipped as v0.10.0 (`versionCode` 152); patched as 0.10.1 (`versionCode` 153, Piper voices restored).

### 0.11.0 — *"It does one job, and it says who made it."*

| Unit | Done when |
|---|---|
| Phone tools removed | The set, its server, settings and permissions used by nothing else are gone. File sharing and the agent's own approval requests still work. The code is kept on a tagged branch. |
| Public note before removal | Posted before the candidate, as D45 requires when a capability is removed |
| Disclaimer | "Independent app. Not made by or affiliated with Nous Research." on the first screen, in About and in the store text. |
| Rolling and candidate channels | The names are changed, and one candidate has gone through the new process |
| Locked phone, no approval | A spoken yes to the agent's own approval request is refused while the phone is locked, and the app says why. Only phone tools had this rule. |
| Truth pass | No current document promotes phone tools or uses the 0.9.x plan numbers; Piper support matches the 0.10.1 restore |
| Sentence-aware chunking and provider profile | Replies are cut on sentence-aware boundaries, and each speech provider has its own chunk profile (D63, 2026-12-30) |
| Localisation foundations | The string contract, the literal-count ratchet, extraction/resolver, and preliminary comprehensive French and Spanish coverage land in 0.11 (D65, 2026-12-30) |

**Size of the removal:** about 14,500 lines of app code by file name, plus their tests. Eleven other
source files refer to it.

**Not included:** a second app for phone tools.

**Also here, if capacity allows:** `#629`'s bespoke clear-on-address-edit implementation targets
0.11 if capacity allows, otherwise 0.12; PR #648 is not taken as-is (D66, 2026-12-30).

### 0.12.0 — *"It starts talking sooner."*

**The number:** from the agent's text arriving to audible speech, **under 1 second** at the median on
a capable phone. The only spoken bench suggests about 2.7 s today, but it used played clips with echo
cancellation off, so the first unit is a real measurement.

| Unit | Done when |
|---|---|
| Real baseline | At least 30 spoken turns, default settings, a person talking, build named |
| First phrase | The 0.11 sentence-aware chunker and provider profile are tuned on the real baseline, and the first-piece distribution is recorded (D63) |
| Synthesis ahead | The next piece is rendered while the current one plays |
| Before and after | Both distributions in the release note, along with the gap between phrases; the numbers are recorded evidence, and the owner's listening pass is the acceptance (D69) |

**Also here — the 0.12 scope:** the new name launch, full-screen display (`#608`), Presence model
bench (`#562`: a smaller model or no model for most lines, see the Presence thread), approvals
device proof (`#376`, severity high), indoor/outdoor audio environment modes (`#326`), Operations
device acceptance (`#281`), first-run onboarding (`#230`, including phone capability and the
battery/default recommendations from Discussion #369), runs-route device pass (`#404`), budget
re-measure with continuous capture (`#405`, battery and thermal), and recogniser pace/RTF on a real
device (`#569`).

**API gaps from the Voxolotl design review (implemented in 0.12):**

- `#679` one gateway client and a `/v1/capabilities` check on every connection;
- `#680` a restarting gateway gets a retry or an honest unknown outcome;
- `#681` chat pick-up across surfaces: only offer joinable sessions or branch a copy, explain a 409;
- `#682` parse `subagent.start`/`subagent.complete` and catch late helper results;
- `#683` show the agent's clarifying questions (a clarify is never an approval);
- `#684` store a key for each named agent and ask on 401;
- `#685` ask Hermes for a proper `GET /v1/profiles` route (keep the conversational fallback);
- `#686` support `if_busy: steer` where capabilities list it (the R3 turn-taking UI stays in 0.13).

The API-gap work is implemented in 0.12. `#685` is an upstream ask with the app's conversational
fallback kept, and `#686` ships the API support now while the R3 turn-taking UI stays in 0.13. No
second-backend abstraction is built yet; the one-client step is the foundation for one later.

If `#629`'s bespoke clear-on-address-edit implementation slips from 0.11, it lands here (D66).

**Concerns carried into 0.12:** the long-form listening report in Discussion `#630` / issue `#635`
(and `#202`) is re-checked in the spoken baseline and owner listening pass; the unanswered
battery/defaults question in Discussion `#369` goes through `#405`/`#230`/`#562`; noisy-environment
reports went to `#326`; the open real-time channel question (`#677`) remains a community decision,
not a release unit.

### 0.13.0 — *"I can interrupt it without losing anything."*

**Why it moved up.** The audit below found that the safer interruption code already exists, is locked
behind alpha, and drops real answers. This is mostly unlocking and repair.

| What you do | What happens |
|---|---|
| "Mm-hm" while it talks | It carries on from where it was, from the text the phone already holds, with no new request |
| Add information while tools run | The run is steered. If no tool step follows, the text comes back as `pending_steer` and becomes the next turn. |
| Talk over the answer | It stops, remembers what you did not hear, and takes the new turn |
| "Stop" or "cancel" | The run ends |
| Unclear | It goes quiet and listens, and the work keeps running |

| Unit | Done when |
|---|---|
| Fix the five defects in the audit | Each has a test that fails on today's code |
| Remove the hidden Presence dependency | All five rows above work with Presence off and no Presence model |
| Interruption memory on by default | The next turn says what was heard and what was not |
| Cancel needs a clear command | "What time does the bus stop" does not end the run |
| Recorded test set | Overlaps in three rooms, replayed through the real pipeline |

**Turn-taking leaves alpha here.** Listening sounds ("mm-hm" from the app) stay a separate, optional
setting until they have a test of their own.

### 0.14.0 — *"It picked the right setup for my phone."*

| Unit | Done when |
|---|---|
| Automatic setup | Vox checks the phone and chooses. Capable phones get streaming recognition; older ones keep Whisper. The choice can be changed. |
| Streaming recogniser review | Nemotron 3.5 (multilingual) is compared with the current English Nemotron and Whisper on the same phone and clips |
| Continuous listening dissolved | The faster partial rate becomes a property of the recogniser, measured on a long call. There is no separate switch and no Presence requirement. |
| Model cards | Every model has one (see below) |
| New models screen | Organised by what a person wants to do. Shows what suits this phone, what is in use, the space used, and how to switch or remove it. |

**Continuous listening leaves alpha here,** by ceasing to be a feature.

### After 0.14, in this order

1. **F-Droid**, listed once, under the final name.
2. **Profiles and sessions** improvements.
3. **New visual modes.**
4. **Wake word.** Last, because it needs a detector that does not exist here and an always-open
   microphone.

---

## Presence thread

**Aim:** the wait feels like a conversation, because the being knows what is happening and says so at
the right moment.

| Step | What | Done when |
|---|---|---|
| P1 | **Instant lines.** The agent writes them in its own voice; the phone voices them ahead of time | The first line is audible within 300 ms of being needed. No live model required. |
| P2 | **Better awareness.** Tool starts, tool previews and the agent's progress notes reach Presence as events | Each spoken line can be traced to an event in the log |
| P3 | **Live commentary** in longer waits | Speaks only about events it received. Never claims a result. Silent when nothing is new. |
| P4 | **Models sized to the phone** | Small models are tested against the 1.5 GB limit for the whole app. Larger ones are offered where the phone can hold them. |

**Leaves alpha when:** it fits the phone it is offered on, it is never late on a long call, and most
people who try it still have it on two weeks later (asked, not tracked).

**Default-off (D68, 2026-12-30).** The Presence bundle stays default-off until device evidence; the
A′ provisional snapshot is recorded as a provisional snapshot, not device evidence.

**Model reviews** happen at each three-month comparison, using the model cards.

---

## Languages thread

**0.11 scope (D65, 2026-12-30):** 0.11 localisation includes the string contract (`#528`), the
literal-count ratchet, extraction/resolver, and preliminary comprehensive French and Spanish
coverage. Full L4 approval still gates a complete language.

| Step | What | Done when |
|---|---|---|
| L1 | **Words out of the code** | No user-visible text outside string resources. On 2026-12-21 there were 23 string resources and 227 hard-coded texts in layouts, plus those in Kotlin. |
| L2 | **Hear and speak it** | Recognition and voice chosen together for a language. Supertonic 3 already covers 31. |
| L3 | **Take turns in it** | Each language has its own word lists for "mm-hm", "stop" and unfinished sentences. Today they are English only. |
| L4 | **French, complete** | A French speaker holds a full call and approves it. Then the next language. |

A language ships in whichever release is next when it passes L4. **L3 depends on 0.13.**

---

## Small-fixes thread

Continuous. Rough edges ship in the next release under *Also in this release*. Each defect still
needs its test.

**Carried over from the old series**, in this order:

1. A refused key, no network and a server error are three different spoken messages.
2. When the agent asks a question mid-task, it is shown and spoken. Today it is silently ignored.
3. The last few turns are kept on the phone, read-only, so an answer that never arrived does not look
   like silence.
4. The report of cut-off replies (`#202`) is closed or explained.

**Adopted 2026-12-30:** per-profile client certificates, with probes and live connections both
selecting them (D67); `#629` is a bespoke clear-on-address-edit implementation, not PR #648 as-is,
targeting 0.11 if capacity allows else 0.12 (D66).

---

## Alpha audit, 2026-12-21

Read from `testing` at `56977985`. Items marked **run** were confirmed by running the app's own
classes; the rest are from reading and need a phone.

### Verdicts

| Set | Verdict |
|---|---|
| **Turn-taking** | Not ready as it is, but it holds core behaviour that should be on for everyone. Fix and release in 0.13. |
| **Continuous listening** | Not really a feature. Dissolve it in 0.14. |
| **Presence** | Belongs in alpha. Its safer interruption logic does not, and moves out in 0.13. |
| **Phone tools** | Removed in 0.11. |

### Defects to fix in 0.13

1. **Short answers are thrown away (run).** With Turn-taking on, talking over the reply with "Paris",
   "tomorrow", "no" or "why?" sends nothing. `Overlap.classify` treats one or two words as "stop and
   listen".
2. **"Yes" is treated as "mm-hm" (run).** Say it as the question is finishing and it is dropped, or
   the agent is told you "asked nothing".
3. **Turn-taking silently needs Presence.** The note about what you missed is attached only when
   `voiceTurn` is true, and that requires `presenceActive`, so also the 2.6 GB model. Without it, the
   note is recorded and never sent, and "mm-hm" can reach the agent as a bare message. The panel does
   not mention this.
4. **Cancel words match inside sentences (run).** With Presence on, "what time does the bus stop" and
   "I can't wait to see it" cancel the agent's work.
5. **Interrupting may not stop the voice.** With Presence on, if the reply is playing while text is
   still arriving, the "hold" path in `bargeIn()` releases the turn without a call to `stopTts()`.
   Check this one on a phone first.

### Core behaviour locked behind alpha

- **Remembering an interruption.** With alpha off, the agent is never told which part you did not hear.
- **Protecting work in progress.** With Presence off, any sound that passes the interruption check
  cancels the run. The code that asks "was that really a stop?" runs only with Presence, although it
  does not need the model.
- **An honest transcript.** Marking where a reply was cut is limited to Presence and needs no model.

### Continuous listening

- On the default recogniser it does nothing: it needs a streaming one, and logs a skip.
- Its other benefit, keeping the microphone open between turns, is already mostly the default.
- What remains is reading partial results every 100 ms instead of 900 ms. That belongs to the
  recogniser.
- Smart endpointing stays off. Its own bench shows a gain of at most 100 ms, and its word list is
  English. Smart Turn is the first alternative to test.

---

## Model cards

No model enters the app without a one-page card:

1. **Licence**, and whether we may point people to it
2. **Size** on disk and in memory
3. **Speed** on a named phone, with the script that measured it
4. **Languages**
5. **What it offers:** end of turn, interruption, tone, streaming, cancelling mid-word
6. **What our own code does when it does not offer that**

**Our own turn-taking must be excellent alone.** A model's abilities may improve it and are never
required. A new model must beat the current one on the same test.

**First card:** Smart Turn v3 (8 MB, BSD-2, 23 languages). Test it on real conversation; one
independent study had it cutting people off more often than a plain 700 ms pause.

---

## The name

Nous publishes no guidance we could find on names for community apps, and has warned publicly about
apps that copy Hermes branding.

1. **Now:** ask Nous directly, and open community suggestions.
2. **Then:** the owner chooses from a shortlist checked for conflicts.
3. **0.12:** the new name launches. If Nous objects, this moves to the front.

**Never change** the app ID `com.hermesvox` or the signing key, so installs keep their settings and
updates.
