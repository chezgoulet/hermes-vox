# 0.11 bespoke per-origin trusted server certificate (#629) — report

## Outcome

Done on `feat/0.11-per-origin-trust`. A LAN gateway with a private CA or a pinned leaf
certificate can be explicitly trusted for one HTTPS origin, fail-closed, with host-name and
validity checks on, SHA-256 fingerprint approval, clear-on-address-edit semantics, and the
same selection on probes and live connections. Client-certificate composition is preserved.

## What changed

- **Core TLS trust**: `android/app/src/main/java/com/hermesvox/core/ServerTrust.kt`
  - Stores approvals per origin as `server_trust_<host>:<port>` in the `hv` preferences.
  - Reads PEM/DER CA bundles (up to 8 certificates) or exact server-certificate pins.
  - Exposes canonical SHA-256 fingerprints (`fingerprint`, `fingerprintMatches`) and
    subject/issuer/SAN/expiry detail strings through resources.
  - For an approved origin, the approved certificate(s) are the **only** anchors; there is no
    fallback to the system store or Android user CAs.
  - Verifies host name (platform/`HttpsURLConnection` verification remains on), origin
    (host+port, so redirects refuse), leaf validity and anchor validity. Refuses expired and
    not-yet-valid leaves/anchors, unsupported CA signature algorithms, damaged stored values,
    wrong certificates, and cross-origin handshakes with named reasons:
    `server-cert-mismatch`, `server-cert-expired`, `ca-signature-unsupported`,
    `trusted-cert-unreadable`, `origin-mismatch`.
  - Logs one `event=server-trust state=refused reason=<token> host=<host>:<port>` line per
    state change.
  - **Clear on address edit**: `ServerTrust.addressEdit` / `clearOnAddressEdit` clears the
    old origin's approval when an address changes (including to a plain-HTTP or invalid
    address), clears the replacement origin's previous approval unless it was explicitly
    approved again in the same edit, and clears an abandoned approval if the field is
    reverted. Arriving at a valid origin from a null/invalid initial also clears its stale
    approval. It does not retain the old approval until a manual Clear (the rejected PR #648
    model). Onboarding suppresses a pending clear only for the probe thread and commits the
    persistent clear after a successful probe, so a failed probe leaves the saved gateway's
    approval intact while a stale replacement approval cannot carry the probe.
- **Client-certificate composition**:
  `MtlsConfig.getSocketFactory(..., serverTrust = ...)` builds one SSLContext with both the
  origin-scoped client key manager and the approved server trust manager; `applyIfConfigured`
  always applies approved server trust even when no client certificate is configured.
- **UI**: `ServerTrustRow.kt` + `res/layout/server_certificate.xml`, resources in
  `values`, `values-fr`, `values-es`; wired into onboarding, Settings → Entity and the remote
  STT panel. Shows the approved subject/expiry, refuses expired/not-yet-valid approvals,
  shows the SHA-256 before **Trust**, and says `Address changed — approve the certificate
  again` when the address is edited. In the Settings Entity dialog, row Trust/Clear writes
  are deferred until the dialog Save; Cancel leaves stored approvals untouched. The live-saved
  remote STT row keeps immediate writes.
- **Connection/probe/live paths**: `Entity.open`, `VoiceController.probeConnection`,
  `ProfileDialogs` gateway requests and `RemoteStt` all apply the per-origin server trust
  (gateway paths compose the client certificate too). Named certificate failures map into
  `Entity.exchange`, the stream reader's error surface, the connection probe's reason, the
  onboarding/approval dialog and Settings status rows. Removed the unused blocking
  `VoiceController.testConnection()` surface; `testConnectionAsync`/`testConnectionHuman` use
  the shared probe path.
- **Config/docs/skill**: `network_security_config.xml` comment documents the per-origin
  approval path with no global user-CA reopening; `docs/SERVER-CERTIFICATE.md` added;
  `SECURITY.md`, `README.md`, `DEVICE_VERIFY.md`, `docs/MTLS-PER-ORIGIN.md`,
  `docs/DOC-TRUTH.yml`, `skills/hermes-vox-app/SKILL.md` and its pinned digest updated;
  `scripts/gate.sh` requires `ServerTrustTest`.
- **Tests**: `ServerTrustTest` (32 tests) covers CA/leaf approval, wrong SHA/fingerprint,
  host-name mismatch, expired and not-yet-valid leaves/anchors, address-edit clearing
  including https→http/invalid→https and valid→invalid→valid sequences, probe suppression of
  pending clears, deferred dialog write wiring, probe/live shared selection and
  client-cert composition, redirect origin mismatch, damaged storage fail-closed,
  fetch-without-sending, PEM/DER bundles and live error mapping.
  `tls/server-trust-edge.p12` adds throwaway expired/not-yet-valid fixtures (test-only, not
  packaged).

## Security review inputs

- **Trust boundary**: approval is an explicit per-origin anchor. Once present, only that
  anchor is used for the origin; system/user CAs are not consulted. No global user-CA setting
  or `<debug-overrides>` was added. Other origins keep the existing platform rules
  (`system` only; `user` only for `ts.net`).
- **What the reviewer should check**:
  1. `OriginTrustManager` refuses any 2-arg/no-socket trust check (cannot verify peer origin)
     and checks `session.peerHost`/`peerPort` on every handshake so a 30x cannot carry an
     approval to another origin.
  2. Validity is checked on both the leaf chain and approved anchors; pinned expired/not-yet-
     valid certificates fail closed.
  3. A damaged/empty-but-present `server_trust_*` value never degrades to system trust.
  4. Address-edit clearing removes the old origin's approval too, including through
     http/invalid intermediates; an edit does not inherit a replacement origin's old
     approval without explicit re-approval in that edit. Onboarding clears only after a
     successful probe, with pending clears suppressed during the probe; Settings Entity
     dialog Trust/Clear commits only on Save.
  5. `fetch` abandons the handshake after capturing the presented chain and sends no HTTP
     request, API key or client certificate; the approval dialog requires the user to compare
     the SHA-256 fingerprint before **Trust**.
  6. Client-certificate composition cannot loosen server verification; a wrong server
     certificate still refuses even with a valid client certificate.
  7. Stored values are public certificates only (hex DER), not private keys; no key material
     is logged or packaged (gate checks the APK).
- **Known limits (documented)**: revocation is not checked; whoever holds an approved CA key
  can impersonate that one origin; Fetch is trust-on-first-use until the displayed fingerprint
  is compared; remote STT applies server trust but not the gateway's client certificate.

## Device pass instructions

Also recorded in `DEVICE_VERIFY.md`:

1. Put a gateway behind a private CA or self-signed certificate on the LAN over HTTPS.
   Confirm it fails first and Settings → Entity → **Test entity connection** names the
   untrusted certificate (`This phone does not trust the server's certificate…`).
2. Settings → Entity & Connection → Entity → **Server certificate → Fetch** (or **Choose
   file**). Pick the CA or the server leaf, compare the displayed SHA-256 with
   `openssl x509 -in ca.crt -noout -fingerprint -sha256`, then **Trust**.
3. Re-test: connection test ok, live voice turn streams, Settings entity row shows
   `· own server certificate`. Rotate under the approved CA (still works); replace with a
   different CA (fails closed with `server-cert-mismatch`, no request reaches the server).
4. Change the gateway address (same host different port, then another host), Save, change it
   back: the old approval is gone and the connection refuses until Trust is done again; the
   row says `Address changed — approve the certificate again` during the edit. Repeat via an
   `http://` or invalid address and back to the original `https://` address and confirm it
   still refuses until Trust. Confirm dialog Cancel leaves approvals unchanged, and a failed
   onboarding probe leaves the saved gateway's approval intact while failing closed on a
   stale replacement approval.
5. Configure a client certificate too: both apply (gateway sees `CN=gateway-client`); a wrong
   host-name address refuses with the host-name error.
6. Try an expired/future certificate at approval (rejected) and stored expired/future anchor
   (refused `server-cert-expired`). Corrupt `server_trust_<host>:<port>` in a debug install
   and confirm `trusted-cert-unreadable`, never system-store fallback; check one
   `event=server-trust state=refused …` log line per state change.

## Verification evidence

Full gate (`bash scripts/gate.sh`) finished with `GATE-GREEN`:

```
== [0/6] fetch pinned runtime deps ==
fetch-runtime: DEVELOPMENT runtime (prebuilt sherpa-onnx AAR) — not for releases or F-Droid;
fetch-runtime: those build it from source: bash scripts/build-sherpa-from-source.sh (docs/FDROID.md)
have android/app/libs/sherpa-onnx-2.0.4.aar (verified)
fetch-runtime: Piper phonemizer (GPL-3.0 espeak-ng)…
have android/piper-src/jniLibs/*/libpiper_phonemize.so (built)
== [1/6] presence report self-tests ==
... all self-tests OK ...
== [2/6] app skill claims ==
check-skill-claims: 453 claims verified in skills/hermes-vox-app/SKILL.md (0 stale)
== [2b/6] design documents against the code ==
check-doc-truth: 70 invariant(s) hold
== [2c/6] docs tree cap ==
check-docs-tree: 52 current, 129 archived, 0 stray (cap 60)
== [2d/6] literal counts ==
count-literals ratchet: OK kotlin_sentence_literals=1813<=1813 layout_android_text_literals=52<=52 kotlin_ui_literal_sites=26<=26 layout_user_visible_literals=53<=53
== [3/6] gradle assembleDebug + unit tests ==
-rw-rw-r-- 1 c c 211260205 Dec 31 15:05 android/app/build/outputs/apk/debug/hermes-vox-0.10.1.apk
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

Focused checks: `ServerTrustTest` 32/32, `MtlsConfigTest` 11/11, `MtlsEntityTest` 2/2,
`AppSkillTest`, `LocalisationCoverageTest` and `NetworkSecurityConfigTest` all pass.

Not covered off-device: Android's own `HttpURLConnection`/Conscrypt TLS provider path and the
real KeyChain/file-picker UI; the device pass above is required for those.
