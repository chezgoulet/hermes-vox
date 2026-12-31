# Localisation contract (0.11 — #528 LOC0–LOC2)

Status: agreed foundation for 0.11. D65/D3 = C: this lane lands the contract, the resolver
and `auto` sentinel, the ratchet/baseline and focused tests. The full French and Spanish
coverage pass (and L4 approval) lands in the follow-up coverage lane; this document defines
the rules that pass must follow. The 2026-12-16 disposition for #518/#537 is a maintainer
re-cut with credit under DCO; those old branches do not merge.

The contract is nine clauses, C1–C9. Code references below are the implementation anchors;
`docs/DOC-TRUTH.yml` checks the important ones against the source on every gate run.

## C1 — UI locale is the single source

One resolved locale governs the UI resources, recognition, speech output and voice
capability checks. No screen, recogniser or engine invents its own language: everything
reads `AppLocale` (`android/app/src/main/java/com/hermesvox/AppLocale.kt`).

- The stored choice is the single preference `app_language`.
- The resolved code is `en`, `fr` or `es`; unsupported input falls back to English.
- `AppLocale.resolve(choice, deviceTags)` is the pure rule; `AppLocale.current(context)`
  and `AppLocale.apply(context, choice)` are the Android edges.

## C2 — Supported set for 0.11: English, French and Spanish

The supported set is **English, French and Spanish** (`en`, `fr`, `es`), with English as
the fallback. `AppLocale.SUPPORTED` is the machine-readable list; `res/xml/locales_config.xml`
declares the same three locales to Android 13+ per-app language settings. Adding a language
means adding its resources, its locale config entry, its per-locale speech-intent list and
updating the supported set — never a second resolver.

## C3 — Locale resolution: app language with an explicit override

`app_language` is a picker with four tokens: the `auto` sentinel (default) and explicit
`en`, `fr` and `es` overrides.

- `auto` follows the phone's ordered locale list (`Configuration.locales` on API 24+,
  `Locale.getDefault()` as the last resort): the first supported language wins; no
  supported device language resolves to English.
- An explicit override always wins over the phone.
- **Migration path.** `AppLocale.migrate` writes `auto` once for an install with no stored
  choice, normalises a region tag (`fr-FR` → `fr`), and resets a blank/unsupported value to
  `auto`. It is idempotent.
- **API-level differences.** On API 33+ the app sets locales through `LocaleManager`; below
  API 33 it uses AppCompat's `AppCompatDelegate.setApplicationLocales` backport. `auto`
  clears the per-app override so the phone's own locale list applies.

## C4 — Recognition follows locale

Recognition uses the same resolved locale unless the user made an explicit recogniser
choice. `stt_language` keeps every existing value: `""` is still Whisper's own auto-detect,
`fr`/`en`/`es`/`de`/`it` are unchanged, and the new `auto` sentinel follows the resolved UI
locale. An install with no `stt_language` key is migrated once to `auto`; a stored value is
never rewritten.

- **On-device multilingual Whisper** resolves `SttLanguage.effectiveCode(stored, appLocale)`
  before `ModelCatalog.whisperLanguage`; English-only `.en`, Parakeet and streaming
  Nemotron models still decode English only and keep the multilingual-model offer when the
  language cannot be honoured.
- **Platform recogniser** sets `RecognizerIntent.EXTRA_LANGUAGE` from
  `AppLocale.languageTag(context)` — the old hard-coded `Locale.US` site in
  `VoiceController.kt` is gone.
- **System TTS** asks for `AppLocale.locale(context)` instead of the old hard-coded
  `Locale.US` site in `WarmTts.kt`; if the installed engine lacks that language pack it
  warns and falls back to English rather than silently going mute.

## C5 — Voice declares capability and only warns

Every shipped voice family declares its languages; a mismatch with the resolved locale only
**warns** (Settings toast and an `event=voice-language-mismatch` log line). It never blocks a
call, rewrites the stored voice, or changes `TtsPolicy.plan`.

The voice capability set for 0.11 is **Piper, Supertonic and system** (`VoiceCapability.ENGINES`):

| Engine | Declared capability |
|---|---|
| Piper | per voice: en-US (`piper`/`piper-lessac`), fr-FR (`piper-siwis`, `piper-tom`, `piper-upmc`) |
| Supertonic 3 | 31 languages including `en`, `fr`, `es` (declared set for 0.11: `en`, `fr`, `es`) |
| system | delegates to the installed Android TTS engine; no static language claim, never a static mismatch |

Piper is included alongside Supertonic and system (the piper-restore lane landed in 0.10.1).
`VoiceCapability.capabilityOf(token)` answers for a concrete token;
`VoiceCapability.warning(token, language)` is null when compatible and the warning log line
otherwise. `SherpaVoice.languages` is the enum's own declaration.

## C6 — All user-visible text in resources

User-visible text lives in `res/values*/strings.xml` (and `@string/...` in layouts), never as
a new literal in a layout `android:text`/`hint`/`contentDescription` or a Kotlin UI
assignment/Toast/dialog. This lane does not translate the recorded backlog; it **freezes**
it:

- `scripts/count-literals.py` counts the hard-coded families (Kotlin sentence literals,
  layout `android:text` literals, Kotlin UI literal sites, layout user-visible literals).
- `scripts/localisation-baseline.json` records the baseline at the start of this lane
  (`kotlin_sentence_literals=1854`, `layout_android_text_literals=225`,
  `kotlin_ui_literal_sites=111`, `layout_user_visible_literals=241`).
- The gate fails if any hard-coded family rises above its baseline; accepting the baseline
  and any decrease is the ratchet. Extraction lowers the baseline deliberately in later
  lanes.
- `res/values-fr/strings.xml` and `res/values-es/strings.xml` hold the foundation's new
  picker/warning strings; full coverage is the follow-up lane.

## C7 — Speech-intent lists remain per-locale Kotlin

Word lists that decide speech intent are language logic, not display copy, and stay in
per-locale Kotlin (not string resources): backchannel/barge vocabulary (`ErIntent`),
turn-end words (`SemanticEndpoint`), backchannel timing/policy (`Backchannel`), approval and
wait answers (`core/Approval.kt`, `WaitPrompt`), repair/wait spoken lines (`TurnRepair`,
`TurnWait`) and filler lines (`ErFillers`). A new locale adds its own Kotlin list beside the
English one; it does not move these lists into `strings.xml` or parse display strings. The
full French/Spanish intent coverage is part of the follow-up coverage lane.

## C8 — Approval and wait are one surface

Approvals and the silent-turn wait prompt share one card surface: `activity_main.xml`'s
`approval_card` layout, the same tap-or-voice interaction, and the same choice-button row
(`MainActivity.buildApprovalButtons` / `buildWaitButtons`). They remain different types:
`ApprovalPrompt` carries the run/request id and gateway choices; `WaitPromptCard` carries no
id, no action and cannot answer an approval. One surface, two honest meanings.

## C9 — Structural layout rules replace character caps

Translated text changes length; layouts must bend structurally, never assume an English
character count:

- Text-bearing views use `wrap_content`/`match_parent` or `0dp` + `layout_weight`; no fixed
  dp widths or `android:maxLength` on translated labels.
- Rows may wrap vertically; scroll containers keep long content reachable (e.g. Settings
  sections, onboarding, the capped update card).
- `maxLines`/`ellipsize` are allowed only where the structure needs a bounded slot (a
  one-line header or a filename), never as a character budget on translated copy.
- Touch targets keep at least `48dp`; font scaling is respected.
- TTS chunking (`SpeechChunker` for profiled Supertonic, legacy `StreamTextChunker` for Piper)
  is a speech-prosody/playback limit, not a UI character cap; it is governed by its own tests,
  not this clause.

## Verification

- Focused JVM tests: `LocalisationTest` (resolver, auto sentinel, migration, stt-language
  compatibility, voice capability/warning, layout rules and one-surface check).
- Gate: `bash scripts/gate.sh` runs `scripts/count-literals.py` (with the ratchet),
  `scripts/check-doc-truth.py`, `scripts/check-skill-claims.py`, the full Gradle unit suite
  and the stream/mTLS harnesses.

## Coverage — 0.11 French and Spanish (#528 LOC3–LOC5)

Preliminary but comprehensive French and Spanish coverage under C1–C9. English remains
the fallback; the resolver, `auto` sentinel and per-locale speech intents are the single
implementation for all three languages.

| Surface | Resource / code | Coverage |
|---|---|---|
| Main, onboarding, models, entity dialog, mTLS, model cards | `res/values*/strings.xml` (`hv_ui_*`, `hv_models_*`, `hv_onboard_*`, `hv_shelf_*`) | all layout copy extracted to resources; model-shelf group titles and blurbs bound from resources keyed by `ModelShelf.Group.key`; `fr` and `es` complete with key/placeholder parity |
| Settings | `res/values*/strings.xml` (`hv_ui_*`, `hv_s_*`, `hv_hint_*`) | section rows, live-value subtitles, warm-charging title/subtitle, hints, pickers, dialogs, toasts, jargon help, restore/default prompts |
| Approval card and wait prompt | `MainActivity` + `core/Approval.kt` + `WaitPrompt.kt` + `hv_approval_*`/`hv_wait_*` resources | card titles, questions, buttons, state lines, a11y labels and spoken/voice answers |
| Speech intent lists (C7, per-locale Kotlin) | `ErIntent`, `SemanticEndpoint`, `Backchannel`, `core/Approval` (`ApprovalVoice`/`ApprovalChoices`/`ApprovalCopy`), `WaitPrompt`, `TurnRepair`, `TurnWait`, `ErFillers` | French and Spanish backchannel/barge/approval/wait vocabularies, dangling-word lists and spoken lines; `SemanticEndpoint.decide`/`probability` and `EndpointWatch` receive the resolved locale on the live turn-end path |
| Recognition and voice capability (C4/C5) | `AppLocale`, `SttLanguage`, `VoiceCapability`, `VoiceController`, `WarmTts`, `SettingsActivity` | recogniser/tag, STT auto sentinel labels, voice capability warning and language labels follow the resolved app locale; no new `Locale.US` |
| Numbers, sizes and rates | `AppText`, `ModelRowState`, `ModelProgress`, `MemoryBudget`, `SettingsActivity` | decimal separator (`1,0` in fr/es), MB/Mo, backchannel rate labels, warm-charging memory labels and look-control values formatted per locale |
| Store text | `fastlane/metadata/android/{fr-FR,es-ES}/` | title, short and full descriptions translated; independent-app disclaimer kept |
| Tests | `LocalisationCoverageTest`, updated `LocalisationTest` suite | key/placeholder parity, layout resource completeness, no English fallbacks on covered keys, speech intents, approval/wait copy, formatting and store metadata |

Ratchet: extraction lowered the recorded baseline to
`kotlin_sentence_literals=1813`, `layout_android_text_literals=52`,
`kotlin_ui_literal_sites=26`, `layout_user_visible_literals=53` in
`scripts/localisation-baseline.json`.

**Intentionally deferred.** Full L4 linguistic approval for French and Spanish remains a
separate bar (native review, locale device pass); internal logs and debug-only labels are
not translated; the 0.10.0 release note and historical release notes are not translated;
model/voice catalogue proper names and licence names stay as upstream; secondary sheets
outside the covered surface (sessions/profile detail, share/commands internals, debug
harness) keep their existing backlog literals under the ratchet until a later extraction
lane.
