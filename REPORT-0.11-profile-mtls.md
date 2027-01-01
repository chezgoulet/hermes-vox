# 0.11 per-profile mTLS client certificate (#514) — report

## Outcome

Done on `feat/0.11-profile-mtls`. Profiles on the same HTTPS origin can present different
client certificates. The binding is explicit `(profileId, origin) -> alias`, fail-closed with
no ambient fallback, and no connection/TLS state is reused across a profile switch. Probes
and live connections both select per-profile certificates (D67 = B). #629 server trust is
preserved per origin (shared by all profiles on that address) and #579 probe accounting is
unchanged.

## What changed

- **Stable profile identity**: `Profiles.Profile.id` (stable across renames/address edits;
  legacy records get a deterministic fallback id). Threaded through `fromPrefs` / `K_ID`,
  switch-away sync (`Profiles.syncAway`), rename offer, `HostProfiles.entry`/merge,
  seeded record, `ProfileScope.adopt`/`migrate`/`backfillSpeechRate`, and JSON round-trips.
  The active registry record is the source of truth; `K_ID` (`profile_id`) is a live pre-seed
  copy written with the connection and pinned by legacy migration, so host-name adoption before
  first seeding cannot orphan a migrated certificate id. There is no `PREF_ACTIVE_ID` pref.
- **Per-profile binding**: `MtlsConfig` stores `mtls_profile_alias_<profileId>_<origin>`.
  `getAlias`/`setAlias` take `profileId`; no fallback to another profile or a device-wide
  key, and the old two-argument ambient overloads are gone. The pre-0.11 `mtls_alias_<origin>`
  keys are migrated once to the active profile only (`migrateLegacy`, lazy lookup and the
  `seedOnSave` legacy branch all refuse a non-active id), removed, and the fallback id is
  pinned in `K_ID`. Clearing writes an explicit empty record. `seedOnSave` creates an explicit
  record for a profile/origin with none; `saveAndSeed` composes `saveAlias` + write + seed so
  only a resolved `Write` alias is seeded (`null` on `Leave`, never the raw on-screen alias).
  Settings Entity dialog and status row use the active profile's id.
- **Probes and live requests**: `EntitySession` captures the active profile id and connection
  generation when the session is built; `HermesSession`/`ResponsesClient`/`GatewayClient`/
  `Entity.open` (live turns, `SessionsClient`) carry both. A stale generation is fenced at
  open time (`profile-switched`) before any socket is made; an already-open connection keeps
  its own profile's socket factory for the handshake. `ProfileDialogs` fetch/post use the
  active profile id; candidate `ProfilesAsk.Probe` carries `profileId` (saved profile id, or
  deterministic id of the pending record) and `probeOnce` uses that candidate's own certificate
  via `runProbeFor`. `reprobe` carries the saved row's id.
- **Connection state**: `ConnectionSnapshot(profileId, origin, alias, generation)`;
  `MtlsConfig.snapshotFor`/`currentSnapshot`; `resetForProfileSwitch` bumps generation,
  clears socket factory cache and failure state, and `Entity.open` enforces the session's
  generation. `MainActivity` resets on profile switch (and Settings save), includes profile id
  in the shared-session identity, and writes `K_ID`.
  All gateway requests send `Connection: close` (Entity, ProfileDialogs gateway/probes,
  VoiceController probe legs) so every request is a fresh handshake.
- **Classification/tests**: `ProfilesIdTest` (id round-trip, switch-away, legacy decode,
  scope/HostProfiles/rename persistence), `MtlsProfileBindingTest` (same-origin distinct
  certs, fail-closed, active-only legacy migration with pinned fallback id, `saveAndSeed`
  Write/clear/address-change/revert-to-initial cases, stale-generation refusal, snapshots),
  `MtlsProfileHandshakeTest` (real `SSLServerSocket` on one origin: A→B→A presents
  first/second/first with 3 fresh handshakes and `Connection: close`, plus a switch-mid-flight
  case where an A connection completes with A's certificate and an old-session request is
  fenced),
  `ProfileMtlsWiringTest` (call-site/source scans; `SessionsClient` classified as gateway via
  Entity, `ProfileDialogs` active vs candidate, `VoiceController` probes, `RemoteStt` keeps
  server trust only and no client cert, `ModelDownloader` uses neither).
- **Docs**: `docs/MTLS-PER-ORIGIN.md`, `docs/SERVER-CERTIFICATE.md`, `SECURITY.md`,
  `DEVICE_VERIFY.md`, `docs/DOC-TRUTH.yml` (new binding/snapshot/close invariants), and
  `skills/hermes-vox-app/SKILL.md` updated.

## Security review inputs (larger probe surface)

1. **Selection is explicit**: `getAlias(prefs, profileId, origin)` reads only that profile's
   key; a blank/missing profile or origin yields null/NO_ALIAS. Legacy migration is restricted
   to the active profile at every entry point and consumed; a non-active profile never receives
   it, and migration pins its fallback id in `K_ID` so first seeding reaches the same record.
2. **Candidate probes**: each `Probe` carries its own `profileId`; `probeOnce` passes it to
   `applyIfConfigured(..., prefs, profileId)`. A probe can never borrow the active profile's
   certificate even when both are on the same origin.
3. **No reuse**: `EntitySession`/`Entity.open` carry the profile id and generation; stale
   generations are fenced (`profile-switched`) before opening a socket, `resetForProfileSwitch`
   bumps the generation and clears caches, and `Connection: close` on gateway requests means
   switching A→B→A performs three handshakes and each presents that profile's certificate.
   Hostname/origin checks in `MtlsKeyManager` and `ServerTrust` are unchanged (no
   `HostnameVerifier`).
4. **Separate services**: `RemoteStt` uses per-origin `ServerTrust` but never
   `MtlsConfig`; `ModelDownloader` uses neither. Source-scan tests pin this classification
   so the gateway client certificate cannot leak to another service.
5. **Clearing**: explicit empty records prevent a later legacy migration from resurrecting a
   cleared certificate; `seedOnSave` never overwrites an existing record, `saveAndSeed` seeds
   only the resolved Write alias (or migrated active legacy), never an on-screen choice made
   for another origin, and an address edit does not inherit legacy for the replacement origin.

## Evidence

Real output of `bash scripts/gate.sh` (run on the rework head in this worktree):

```text
gate: JAVA_HOME=/home/c/jdk-17
gate: another gate is running on this host — waiting
gate: lock acquired — continuing
== [0/6] fetch pinned runtime deps ==
fetch-runtime: DEVELOPMENT runtime (prebuilt sherpa-onnx AAR) — not for releases or F-Droid;
fetch-runtime: those build it from source: bash scripts/build-sherpa-from-source.sh (docs/FDROID.md)
have android/app/libs/sherpa-onnx-2.0.4.aar (verified)
fetch-runtime: Piper phonemizer (GPL-3.0 espeak-ng)…
have /home/c/big/git/hermes-vox-wt/vox-0.11-profile-mtls/android/piper-src/jniLibs/*/libpiper_phonemize.so (built)
== [1/6] presence report self-tests ==
Ran 41 tests in 0.155s

OK
Ran 16 tests in 0.164s

OK
Ran 11 tests in 0.002s

OK
field-log-turns: 8 checks OK
test_check_cut: PASS — 13 cases (exit codes 0/1/2/3 all exercised)
test_soak_report: PASS — 12 cases (exit codes 0/1/2/3 all exercised)
baseline-report self-test: OK
baseline-diff self-test: OK
tts-fidelity self-test: OK
Ran 10 tests in 0.125s

OK
speech-profile-bench self-test: OK
speech-profile-bench --check: OK (compiled TtsProfile matches baseline arithmetic)
check-dco self-test passed: signed passes, unsigned fails, merge skipped.
== [2/6] app skill claims ==
check-skill-claims: 454 claims verified in skills/hermes-vox-app/SKILL.md (0 stale)
== [2b/6] design documents against the code ==
check-doc-truth: 73 invariant(s) hold
== [2c/6] docs tree cap ==
check-docs-tree: 52 current, 130 archived, 0 stray (cap 60)
== [2d/6] literal counts ==
count-literals: kotlin_sentence_literals=1813 layout_android_text_literals=52 string_resources=2247
count-literals: kotlin_ui_literal_sites=26 layout_user_visible_literals=53
count-literals rule: kotlin_sentence_literals = quoted/raw Kotlin string literals in android/app/src/main/java/**/*.kt containing whitespace and a letter, excluding `event=` log templates; layout_android_text_literals = literal android:text="..." in res/layout/**/*.xml (not @resource references); string_resources = <string> entries in res/values*/strings.xml; kotlin_ui_literal_sites = Kotlin UI assignments with a quoted literal; layout_user_visible_literals = literal android:text/hint/contentDescription in layouts
count-literals ratchet: OK kotlin_sentence_literals=1813<=1813 layout_android_text_literals=52<=52 kotlin_ui_literal_sites=26<=26 layout_user_visible_literals=53<=53
== [3/6] gradle assembleDebug + unit tests ==
-rw-rw-r-- 1 c c 211286169 Jan  1 08:39 android/app/build/outputs/apk/debug/hermes-vox-0.11.0.apk
== [4/6] stream parity & mTLS verification harnesses ==
gate: TEST-com.hermesvox.core.StreamParityTest.xml OK (tests="2")
gate: TEST-com.hermesvox.core.MtlsConfigTest.xml OK (tests="11")
gate: TEST-com.hermesvox.core.MtlsKeyManagerTest.xml OK (tests="6")
gate: TEST-com.hermesvox.core.MtlsHandshakeTest.xml OK (tests="3")
gate: TEST-com.hermesvox.core.MtlsEntityTest.xml OK (tests="2")
gate: TEST-com.hermesvox.core.ServerTrustTest.xml OK (tests="32")
gate: parity OK over 17 fixtures
== [5/6] live gateway suite ran ==
gate: live suite OK (tests="7" — six live cases + the harness self-check)
GATE-GREEN
```

Focused suites run during the rework: `ProfilesIdTest`, `MtlsProfileBindingTest` (including the
behavioural stale-generation probe that asserts no request is sent), `MtlsProfileHandshakeTest`,
`ProfileMtlsWiringTest`, `MtlsConfigTest`, `ServerTrustTest`, `EntitySessionTest` — all passed.

Remaining owner/device check: `DEVICE_VERIFY.md` step 5b (two profiles on one origin,
A→B→A certificates on a real gateway/device) still requires hardware and a gateway.
