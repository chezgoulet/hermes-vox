# Per-profile, per-origin client certificates (mTLS)

Some gateways ask the client for a certificate as well as the API key. Hermes Vox can present
one, chosen by you from Android's credential store, bound explicitly to **(profile, origin)**.
Profiles on the same gateway origin can therefore use different client certificates.

Code: `android/app/src/main/java/com/hermesvox/core/MtlsConfig.kt`,
`MtlsKeyManager.kt`, `MtlsKeyProvider.kt`, `AndroidKeyChainProvider.kt`, `Entity.kt`;
profile identity: `Profiles.kt`.

## One certificate per profile and origin

An **origin** is a host and a port: `gateway.tailnet.ts.net:443`,
`10.1.2.3:8642`, `[2001:db8::1]:8642`. A **profile** has a stable `Profile.id` that survives
renames, address edits and switch-away syncs. The active registry record is the source of truth
for the active id; `profile_id` (`K_ID`) is a live copy written with the connection and pinned by
legacy migration before any record exists, so a host-name adoption before first seeding cannot
derive a different id and orphan a migrated certificate. The certificate choice is stored as
`mtls_profile_alias_<profileId>_<host>:<port>` in the `hv` preferences, so the binding is
`(profileId, origin) -> alias`.

- The host is normalised once (`MtlsConfig.normaliseHost`): ASCII, lower case, no IPv6
  brackets, no trailing root dot, IPv6 in compressed form. The same function normalises the
  peer a socket reports, so an IPv6 or IDN gateway cannot silently fail to match itself.
- **No ambient fallback.** A profile with no record for an origin sends no certificate for that
  origin — even if another profile on the same origin has one. Absence is fail-closed.
- **Legacy migration.** The pre-0.11 device-wide key `mtls_alias_<host>:<port>` is moved once
  to the active profile's explicit record and the legacy key is removed. Migration is granted
  only to the active profile in every entry point (`migrateLegacy`, lazy lookup and the
  seed-on-save legacy branch); a non-active profile id is refused and never consumes the key.
  `MtlsConfig.migrateLegacy` performs the move at startup and pins the fallback id it used in
  `profile_id` so the first seeded profile converges on the id that owns the migrated record.
- **Seed on save.** Saving the profile's certificate row writes an explicit record for that
  `(profileId, origin)` when none exists (the selected alias, a migrated legacy alias, or an
  explicit empty record when none is chosen), so a later read can never fall back to an ambient
  alias. `MtlsConfig.saveAndSeed` composes `saveAlias` + the write + the seed: only a resolved
  `SaveAlias.Write` alias is seeded (`null` on `Leave`, letting an active-profile legacy
  migration run), so a certificate chosen for another origin and then reverted is never written
  to the origin the address returned to. An existing record is not overwritten by seeding.
- **Address edits stay scoped.** Changing the address clears the old/replacement origin's
  record for **that profile only**, and never carries the old host's certificate to a new host.
  The row says *"Address changed — choose the certificate again"*. An alias is only ever written by an explicit choice made on that profile's origin (`MtlsConfig.saveAlias`).
- **The active profile's record is used for live requests and probes.** `EntitySession` captures
  the active profile id and connection generation while the session is built, and `Entity.open`
  (including `SessionsClient`) passes both into `MtlsConfig.applyIfConfigured`, so a request
  selects only its owning profile's `(profileId, origin)` certificate. `ProfileDialogs`
  fetch/post requests use the active profile id; each candidate `probeOnce` uses that
  candidate's own profile id (a saved profile's id, or the deterministic id its new record
  will get), so a probe can never borrow another profile's certificate.
- **No reuse across a switch.** A connection snapshot carries `(profileId, origin, alias,
  generation)`. Switching profiles bumps the generation, clears cached socket factories and
  failure state, and rebuilds the session even when URL/key/model/scope match. Entity/session
  requests and VoiceController's probe legs are fenced at open time: a request from a
  superseded generation fails as `profile-switched` instead of presenting the new profile's
  certificate with the old profile's URL/key; a connection already opened under the old
  profile keeps that profile's socket factory for its handshake. (`ProfileDialogs` captures the
  active profile id and URL together for its fetch/post requests and the candidate's own id for
  probes; it does not carry a generation, so it is bound per profile/origin rather than fenced.)
  Gateway requests also send `Connection: close`, so each request performs a fresh TLS
  handshake and no keep-alive socket from the profile just left is reused. `MtlsProfileHandshakeTest` proves both switch
  directions (`A -> B -> A`) on one origin with distinct certificates and three handshakes,
  plus a switch-mid-flight case (an A connection completing after the switch and an old-session
  request being fenced).

## How to choose one

1. Install the certificate in Android: **Settings → Security → Encryption & credentials →
   Install a certificate**, or let your MDM do it. The private key then lives in the
   Android keystore, never in this app.
2. Switch to the profile that should use the certificate, then open **Settings → Entity &
   Connection → Entity → Client certificate → Choose**. Android's own picker lists the
   certificates with a private key; pick one.
3. The row shows what you are approving: the certificate's subject and expiry
   (`CN=gateway-client,O=… · expires 2027-04-01`), not the KeyChain alias — an alias is an
   opaque store key, and approving one is not consent to anything you can check.
4. **Clear** removes the choice for that profile and origin. Switch to another profile on the
   same origin to choose a different certificate for it.

The app never exports, serialises, logs or copies the private key. It holds a
`java.security.PrivateKey` handle obtained from `KeyChain.getPrivateKey` for the duration of a
handshake, and only for the alias you chose.

## What it sends, and to whom

On each HTTPS connection whose `(profileId, origin)` has a chosen certificate, the connection
path attaches an `SSLSocketFactory` built from a `MtlsKeyManager` scoped to that origin. The
manager answers `chooseClientAlias` only when the socket's peer is that origin — same host
(normalised) and same port. The certificate chain and key are then fetched through the
`MtlsKeyProvider` (KeyChain on a device) on the TLS handshake thread.

- **Server verification is untouched.** Choosing a client certificate passes a
  **null TrustManager**, which resolves to Android's platform trust manager — so the system
  store and the `network_security_config.xml` rules (including the `ts.net` user-CA entry)
  apply exactly as they do without a client certificate. The one exception is an origin whose
  server certificate you approved yourself, which is verified by that certificate only
  ([SERVER-CERTIFICATE.md](SERVER-CERTIFICATE.md)). There is no `HostnameVerifier` anywhere in
  this app.
- **A redirect to another host gets nothing.** The socket factory travels with a 30x, so
  the guard re-checks every handshake: a different host (or port) is refused and recorded as
  `origin-mismatch`. `MtlsEntityTest` proves this through `Entity.open` against a real
  `SSLServerSocket` with `needClientAuth`.
- **Nothing is sent to a profile/origin with no choice**, and nothing is inherited from another
  profile. Remote STT and model downloads are separate services: remote STT keeps per-origin
  server trust but never presents the gateway client certificate; model downloads use neither.

## When no certificate is sent — the named reasons

Each failure is one log line, written once per state change:

```
event=mtls state=unavailable reason=<token> host=<host:port>
```

| `reason=` | Means |
|---|---|
| `origin-unparseable` | the address is not an HTTPS origin |
| `no-context` | the app could not read its settings (the store was never installed) |
| `no-provider` | the certificate store is not available |
| `no-alias` | no certificate is chosen for this profile and address (the ordinary case) |
| `cert-unavailable` | the chosen certificate is missing or revoked |
| `key-unavailable` | its private key is missing, locked or revoked |
| `origin-mismatch` | the connection went to a different host or port (a redirect) |
| `origin-unverified` | the connection's origin could not be verified at all |
| `picker-cancelled` | the certificate picker was dismissed |
| `profile-switched` | the profile changed before the request connected (stale generation fenced) |

The same token appears in Settings: the Entity row reads `· mTLS` when a certificate is
configured and `· no certificate (<token>)` when one is configured but cannot be used. A bare
`401` from the gateway is therefore distinguishable from "the app never sent anything".

## What it does not protect

- **The gateway still has to verify.** mTLS only helps if the server checks the certificate
  against its own CA. The app cannot make a gateway require one.
- **It does not pin the server by itself.** Unless you approve a server certificate for the
  origin ([SERVER-CERTIFICATE.md](SERVER-CERTIFICATE.md)), the gateway is verified by the
  platform store, like any other HTTPS connection. A user-installed CA that the platform
  trusts for that host can still impersonate it (which is why user CAs are scoped to
  `ts.net` in the network security config, and why debug builds get no exception).
- **The API key is still sent.** The bearer key travels in the request header; mTLS adds a
  second, per-profile credential, it does not replace the key.
- **The private key is as safe as the keystore.** The app cannot protect a key an attacker
  can use through the platform.
- **IP-literal origins are not refused.** A certificate can be chosen for `https://1.2.3.4:8642`;
  a TLS certificate for an IP avoids name resolution but loses the tailnet's identity
  guarantees. See Follow-ups.

## Where the logic lives

| Piece | File |
|---|---|
| origin parsing/normalising, `(profileId, origin)` storage, legacy migration, snapshots, reasons | `core/MtlsConfig.kt` |
| the origin-scoped `X509ExtendedKeyManager` | `core/MtlsKeyManager.kt` |
| KeyChain access (blocking IPC, handshake threads only) | `core/AndroidKeyChainProvider.kt` |
| process-wide install and legacy migration (in `Application.onCreate`) | `VoxApplication.kt` |
| request path and `Connection: close` | `core/Entity.kt`, `core/GatewayProbe.kt`, `EntitySession.kt`, `VoiceController.kt`, `ProfileDialogs.kt` |
| the row and the picker | `SettingsActivity.kt`, `res/layout/mtls_certificate.xml` |
| stable profile id | `Profiles.kt` |

## Follow-ups (not in this change)

1. **Refusing IP-literal origins.** A host may be a literal IP today. Recommendation: warn,
   do not refuse — a lab gateway on `https://192.168.1.10:8642` with a CA-issued certificate is
   a legitimate setup, and refusing it would break the one case that has no DNS to get wrong.
2. **Per-profile server trust.** Server-certificate approval remains per origin and shared by
   all profiles on that address (#629), separate from the per-profile client certificate.
