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
  The active id is derived from the active record; there is no `PREF_ACTIVE_ID` pref.
- **Per-profile binding**: `MtlsConfig` stores `mtls_profile_alias_<profileId>_<origin>`.
  `getAlias`/`setAlias` take `profileId`; no fallback to another profile or a device-wide
  key. The pre-0.11 `mtls_alias_<origin>` keys are migrated once to the active profile
  (`migrateLegacy` at startup and lazily for the active profile) and removed. Clearing writes
  an explicit empty record. `seedOnSave` creates an explicit record for a profile/origin
  with none (address edits do not migrate a stale legacy alias for the new origin).
  Settings Entity dialog and status row use the active profile's id.
- **Probes and live requests**: `Entity.open` (used by live turns, `ResponsesClient`,
  `GatewayClient`, `SessionsClient`) selects the active profile's certificate. `ProfileDialogs`
  fetch/post use the active profile id; candidate `ProfilesAsk.Probe` carries `profileId`
  (saved profile id, or deterministic id of the pending record) and `probeOnce` uses that
  candidate's own certificate via `runProbeFor`. `reprobe` carries the saved row's id.
- **Connection state**: `ConnectionSnapshot(profileId, origin, alias, generation)`;
  `MtlsConfig.snapshotFor`/`currentSnapshot`; `resetForProfileSwitch` bumps generation,
  clears socket factory cache and failure state. `MainActivity` resets on profile switch
  (and Settings save), includes profile id in the shared-session identity, and writes `K_ID`.
  All gateway requests send `Connection: close` (Entity, ProfileDialogs gateway/probes,
  VoiceController probe legs) so every request is a fresh handshake.
- **Classification/tests**: `ProfilesIdTest` (id round-trip, switch-away, legacy decode,
  scope/HostProfiles/rename persistence), `MtlsProfileBindingTest` (same-origin distinct
  certs, fail-closed, legacy migration, seed-on-save, snapshots/generation, profile-scoped
  address edits), `MtlsProfileHandshakeTest` (real `SSLServerSocket` on one origin:
  A→B→A presents first/second/first with 3 fresh handshakes and `Connection: close`),
  `ProfileMtlsWiringTest` (call-site/source scans; `SessionsClient` classified as gateway via
  Entity, `ProfileDialogs` active vs candidate, `VoiceController` probes, `RemoteStt` keeps
  server trust only and no client cert, `ModelDownloader` uses neither).
- **Docs**: `docs/MTLS-PER-ORIGIN.md`, `docs/SERVER-CERTIFICATE.md`, `SECURITY.md`,
  `DEVICE_VERIFY.md`, `docs/DOC-TRUTH.yml` (new binding/snapshot/close invariants), and
  `skills/hermes-vox-app/SKILL.md` updated.

## Security review inputs (larger probe surface)

1. **Selection is explicit**: `getAlias(prefs, profileId, origin)` reads only that profile's
   key; a blank/missing profile or origin yields null/NO_ALIAS. Legacy migration is restricted
   to the active profile and consumed; a non-active profile never receives it.
2. **Candidate probes**: each `Probe` carries its own `profileId`; `probeOnce` passes it to
   `applyIfConfigured(..., prefs, profileId)`. A probe can never borrow the active profile's
   certificate even when both are on the same origin.
3. **No reuse**: `Connection: close` on gateway requests plus `resetForProfileSwitch`
   generation bump/cache clear/session identity means switching A→B→A performs three
   handshakes and each presents that profile's certificate. Hostname/origin checks in
   `MtlsKeyManager` and `ServerTrust` are unchanged (no `HostnameVerifier`).
4. **Separate services**: `RemoteStt` uses per-origin `ServerTrust` but never
   `MtlsConfig`; `ModelDownloader` uses neither. Source-scan tests pin this classification
   so the gateway client certificate cannot leak to another service.
5. **Clearing**: explicit empty records prevent a later legacy migration from resurrecting a
   cleared certificate; `seedOnSave` never overwrites an existing record, and an address edit
   does not inherit legacy for the replacement origin.

## Evidence

Run the full gate (`bash scripts/gate.sh`) and focused tests
(`ProfilesIdTest`, `MtlsProfileBindingTest`, `MtlsProfileHandshakeTest`,
`ProfileMtlsWiringTest`, plus existing mTLS/trust/profile suites). Real gate output is in the
final task report.
