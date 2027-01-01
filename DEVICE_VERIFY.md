# Hermes Vox — sideload & on-device verify (the "make it work on the phone" guide)

The APK is a thin voice client whose mind is your Hermes agent. The phone must be able
to reach **your Hermes gateway** (tailnet or LAN, over HTTPS — see the README's
troubleshooting) and, once, the model hosts for the in-app downloads. **Hearing and speech
run on-device** with the three required models; the on-device **Gemma model** is the
optional Presence layer behind Alpha features.

## Install

- **Obtainium** — add `https://github.com/chezgoulet/hermes-vox` as a GitHub source; it
  installs and updates the signed release APK.
- **Release APK** — `hermes-vox-<version>.apk` from
  [Releases](https://github.com/chezgoulet/hermes-vox/releases) (~96 MB through 0.8.1). The
  Kotlin core (#126) removes the gomobile payload: measured 40.3 MB smaller on the debug
  build (four ABIs), and roughly 18 MB on the release (two ABIs — an estimate until a
  release APK is measured). What remains is the on-device speech runtime. Nightly
  rolling pre-releases come from `testing`.
- **Your own build** — `bash scripts/gate.sh`, then
  `adb install -r android/app/build/outputs/apk/debug/hermes-vox-*.apk`. That works when the
  installed app is itself a debug build. Against a **release- or rolling-signed** (legacy “nightly”) install
  (Obtainium, or a release APK) the debug APK is refused with
  `INSTALL_FAILED_UPDATE_INCOMPATIBLE`: the signatures differ, and Android will not replace a
  package signed with another key. Install a build signed with the release key
  (`vox_build.sh`, which needs `keystore/keystore.properties`), or uninstall first — which
  takes the app's settings, downloaded models and stored gateway key with it.

## Upgrading — HTTPS for entity endpoints

Since 0.9 the turn traffic uses Android's own HTTP stack, which enforces the
network security policy the app has always declared: **plain HTTP is refused for
every host except a tailnet MagicDNS name**. This is deliberate.

If your gateway was `http://192.168.x.x:8080` (or any bare IP), you have two ways
to keep it working:

1. **Serve it over HTTPS with the tailnet's own certificate** — on the gateway
   host:

   ```sh
   tailscale serve --bg 8080
   ```

   then enter `https://<machine>.<tailnet>.ts.net` as the entity endpoint. The
   certificate is issued by the tailnet CA; the app trusts user-installed CAs for
   **ts.net endpoints only** (Settings → Security → Trust device certificates), so
   no rebuild and no cleartext. The anchor is deliberately not trusted for every
   host: a user CA is exactly what a work proxy or a hostile profile would use.
   A LAN gateway with a self-signed certificate is no longer trusted by default — use a
   certificate the system store trusts, `tailscale serve`, or approve your own CA in the app
   (docs/SERVER-CERTIFICATE.md).
2. **Put any HTTPS terminator in front of it** — Caddy, Traefik with a real
   certificate, or Cloudflare Tunnel — and enter that HTTPS URL.

A plain-HTTP gateway now fails with an error that says exactly this, including
the `tailscale serve` command. Model downloads were always HTTPS and are
unaffected.

## Device pass — approved server certificate (#629)

1. Put a gateway behind a private CA or a self-signed certificate (for example `openssl s_server`
   or Caddy with an internal CA), reachable on the LAN over HTTPS. Confirm the connection fails
   first and Settings → Entity → **Test entity connection** names the untrusted certificate
   (debug text: `This phone does not trust the server's certificate…`).
2. Settings → Entity & Connection → Entity → **Server certificate → Fetch**: pick the CA (or the
   server certificate for an exact pin), compare the displayed SHA-256 with
   `openssl x509 -in ca.crt -noout -fingerprint -sha256`, then **Trust**.
3. Test again: connection test is ok, a live voice turn streams, and the Settings entity row says
   `· own server certificate`. Rotate the server certificate under the approved CA and confirm a
   live turn still works; replace it with a certificate from another CA and confirm the turn
   fails closed with `server-cert-mismatch` and no request reaches the server.
4. Change the gateway address in Settings → Entity (to the same host on another port, or another
   host), Save, and change it back: the old origin's approval is gone and the connection is refused
   until **Trust** is done again. The row says *Address changed — approve the certificate again*
   while the old address is being edited. Repeat via an `http://` or invalid address and back to
   the original `https://` address: saving the non-HTTPS address clears the `https` approval too,
   and returning still refuses until **Trust** is done again. Also confirm:
   - **Trust** and **Clear** in the Settings Entity dialog take effect only on **Save**; **Cancel**
     leaves the previously stored approval untouched (the remote STT row still saves immediately).
   - In onboarding, a failed probe (wrong key or gateway down) leaves the currently saved
     gateway's approval intact, while a stale approval for a replacement origin cannot carry the
     probe; a successful probe clears the pending address-edit approvals before saving the URL.
   - The live-saved remote STT URL field clears its approval on a valid → invalid → valid edit
     sequence as well.
5. With a client certificate also configured, repeat step 2: both the server approval and the
   client certificate must apply (the gateway sees `CN=gateway-client`). Try a wrong host name in
   the address: it must refuse with a host-name error, not accept the certificate.
5b. Per-profile mTLS: put two profiles on the same HTTPS origin, choose certificate A in Settings
   → Entity for the first and certificate B for the second. Switch A → B → A and make a request
   after each switch: the gateway must see A, B, A on three fresh TLS handshakes, and the log
   must show `Connection: close` semantics (no reused socket). A third profile on the same origin
   with no record must send no certificate (`no-alias`), even while A/B have one. A legacy
   `mtls_alias_<origin>` upgrade moves only to the active profile.
6. Approve a certificate whose validity window has passed or starts in the future: it is rejected
   at approval (`That certificate is expired or not valid yet`), and a stored expired/not-yet-valid
   anchor refuses the connection as `server-cert-expired`.
7. Corrupt `server_trust_<host>:<port>` in the app's private prefs (debug build) and connect: it
   fails closed as `trusted-cert-unreadable`, never falling back to the system store. Check the
   runtime log has one `event=server-trust state=refused reason=… host=…` line per change.

## First run (onboarding)

A true first run opens on a **HOW THIS WORKS** step, not a form: it says what the
being is, describes Presence as a layer rather than a second mode, and notes that
Vox is hands-free everywhere — there is no push-to-talk button to hold. **GOT IT — CONNECT** continues. **SKIP FOR NOW** explains what it
skips and drops to the main screen with nothing configured, which is the state the
"voice model not installed" banner exists for. A returning install with an endpoint
already stored goes straight to the form below.

The form has four fields:

1. **Entity endpoint** — your gateway, e.g. `https://<machine>.<tailnet>.ts.net`.
2. **API key** — the gateway's `API_SERVER_KEY` (Keystore-encrypted, never sent
   anywhere but the gateway). The connector does a real ping, never a fake success.
3. **Agent name** — `hermes-agent`, or your Hermes profile name on a non-default
   profile. The agent's name shows centre-top once connected.
4. **Entity scope** *(optional)* — the `X-Hermes-Session-Key`, shaped
   `agent:vox:tablet:name` (validated before connect). Blank is a valid answer and
   leaves the gateway's per-transcript default; setting it gives this install its
   own memory, which is what keeps two people on one gateway apart.

Then **CONNECT & VERIFY**. **I ALREADY HAVE A SESSION** is the path for a device
that has connected before.

## Download the models (on-device)

**Settings → Voice models → Open the model store.** Downloads run in the background with a progress
notification, pause and resume, wait out network loss, and are sha256-verified before
install. Required (about 291 MB):

- **Silero VAD** — hears when you start and stop speaking (barge-in).
- **Piper en-US** — the recommended on-device voice (most consistent in the field).
- **Whisper base.en** — on-device speech-to-text (int8).

Optional: **Supertonic 3** (the default on-device voice when installed while experimental — ten
speakers, 44.1 kHz), the French **Piper** voices (Siwis, Tom, UPMC), Whisper tiny/small,
**Parakeet-TDT 0.6B** (most accurate, 482 MB), and **Gemma 4 E2B (presence)** for the
Presence layer (2.5 GB). Piper and Supertonic 3 are both supported; the system voice is the
fallback when no on-device voice is installed.

## What Presence adds

There is one normal operation: a hands-free open line where you talk, the being listens
(VAD), barge-in interrupts, Hermes answers and the chosen on-device voice speaks. There is
no mode selector and no push-to-talk.

**Presence** is an optional layer behind **Alpha features** (off on a fresh install).
With Alpha features on, the Presence set selected and its model installed, the on-device
Gemma 4 E2B soul greets you, speaks the opening beat of a turn while Hermes works, and
adds its asides. Continuous listening and turn-taking are Presence's settings in Hearing.
Without the model, Presence stays off and the call still opens.

## Verify on the device (the emulator is function-only; real mic and GPU here)

**Cold launch first.** Force-stop the app, open it, and leave it alone: the being appears
and the screen stays usable. It must **not** sit on "Preparing your voice…" with no call
running — that splash belongs to a voice line opening, and one that never clears also
covers the endpoint error underneath it. Tap the call button and the splash may appear for
a second or two while the models warm, then the line opens and it goes.

1. **Voice turn** — tap the call button, talk. The being turns to its thinking shape,
   Hermes answers, the chosen on-device voice (Supertonic 3 or Piper) speaks, and the reply scrolls locked to the voice. A dim
   "heard" line shows what was sent.
2. **Barge-in** — talk over a reply. It stops, and your words become the next turn
   (log: `event=barge-carry`).
3. **The being** — reacts to real tool calls: a command → the terminal, web → the radar,
   memory → the constellation, a long wait → the hourglass. It should hold 60 fps.
4. **Gemma (Presence) on the GPU** — download Gemma 4 E2B, enable Alpha features and the
   Presence set, and **read the log line `GemmaExpress loaded: … backend=gpu`.** `backend=cpu`
   means the accelerator did not come up: the app still works (the CPU fallback is deliberate),
   but the fast path is not live. The Pixel 9's Tensor NPU is not usable (no model is
   compiled for it), and the x86_64 emulator cannot load the model at all.
5. **The soul's numbers** — `express-probe … warm=`, `soul(beat= …)`, `hears=true`,
   `event=soul-heard ms=`, and `event=er-handoff ok=true` for every voice turn. (The
   `mind-skip` counter is gone with the skip offer, D30: the mind always answers.)
6. **The review's five fixes, one call** (2026-11-04 review; the turn-by-turn checks are
   `docs/PRESENCE.md`):
   - **A confirmation is an answer** — ask Hermes to write something to a file, then answer
     "yes". You should hear a beat, then the answer. If you hear *"okay — take the time you
     need"*, F5 has regressed.
   - **A re-ask is never lost** — ask a question that makes Hermes use a tool (a price, the
     weather), and while it works say *"and what about the second one?"*. The words must
     come back as a turn when the first settles: `event=er-pending queued=true reason=hold`
     then `submitted=true`. A `suppressed-inflight` receipt with no `er-pending` line is the
     bug.
   - **The mind may use its tools on a voice turn** — ask a price question. The console
     must show `◆ tool:` lines; none means the anti-tool clause came back. The turn's
     instructions carry the register and the presence block, and the caller's words are the
     `input`, byte-exact (`grep reasoning=` in the log names the effort).
   - **The working line is the mind's own** — during a long tool run the console shows
     `// entity: …` and you should hear that line (`event=er-glue source=mind-commentary`),
     not a guess about the tool.
   - **No turn ends in silence** — put the phone in airplane mode mid-call, ask something,
     and you must hear *"Sorry — I didn't get an answer back on that. Want me to try
     again?"* (`event=repair reason=stream-lost`), not just a cue and a pill.
7. **Phone tools is gone (0.11)** — upgrade a phone that had it set up:
   - Settings has no Phone Tools row, and Android lists no contacts, calendar, usage or
     notification access for Vox.
   - The log has one `event=phone-tools-retired keys=N notesKept=…` line on the first start and none
     on the second.
   - Ask *"set a timer for one minute"*: the turn reaches the mind, which says it cannot act on the
     phone. No timer starts.
   - An approval from the agent's own run still raises its card, and yes and no both still work.
   - The first screen and About both say the app is independent.

8. **The presence context** — the turn's instructions carry `presence: soul=… last_line=…`
   and `device: <time>, battery N%, online/offline, dnd=on/off`, under 200
   characters, and never any of your spoken words.
9. **Voice CPU threads** — Settings → Transcription (STT) → "Voice CPU threads". `Auto` derives Whisper
   = half the cores (2–4) and the voice = 2. The load logs prove what ran:
   `OfflineWhisperStt loaded: … threads=N cores=M` and `SherpaTts loaded: … threads=N`.
   The change lands on the next voice-model load.
10. **Keep-awake** — the screen stays on during a call and times out normally after it
   (Settings → Appearance & Layout).
11. **Speech playback speed (#388)** — Settings → Voice & sounds → **Speech playback speed**
   shows 1.0× (range 0.7–2.0 ×) on the 0.1 grid.
   - Drag to 1.5× and release: the label reads 1.5× (1,5× in fr/es), the chosen voice previews
     once at the new speed, and the log line from `event=voice-preview` carries `rate=1.5000`
     (or the effective rate for the chosen mood). Leave and reopen Settings: the slider still
     shows 1.5×; a live turn speaks at that speed.
   - Pick Delivery **Bright** and then **Deep**, then **Natural**: the slider and value move to
     1.1×, 0.9× and 1.0× in turn, and the same axis is applied by Supertonic, Piper and System.
     Delivery must not multiply the slider value a second time.
   - Give profile A 1.4× and profile B 0.8×; switching profiles switches the slider/value and
     the spoken rate. Restore defaults in Voice & sounds returns the slider to 1.0×.
   - With TalkBack on, the seekbar announces "Speech playback speed: <value> · 0.7–2.0 ×" as
     it moves; the row's hint says it belongs to the active profile. Keyboard, switch-access
     and TalkBack adjustments update the label, persist immediately and preview the chosen
     voice at the new rate (each non-touch adjustment previews; a touch drag previews once
     on finger-up).
   - With System TTS selected, a reply at 0.7× and at 2.0× is audibly slower/faster; changing
     mood (or `VoiceMood`) never changes the System voice's speed — only its `voice` register
     changes pitch and the slider changes speed.
12. **A headset becomes the route (#149)** — pair a Bluetooth headset, open a call, and read
   the log: `event=comm-route action=set ok=true type=BT_SCO` (or `BLE_HEADSET`) listing the
   devices it could see, and `event=comm-route action=cleared` when you hang up. Talk with
   the phone's own mic covered — what Hermes reports has to come from the headset. A USB or
   wired headset should take the same route.
   Two honest limits, both field-visible rather than hidden: the route follows the
   `VOICE_COMMUNICATION` capture source, so with Settings → Mic & Barge-in → hardware AEC/NS **off** the
   app records a raw phone mic and stays on the phone; and that path is the platform's
   communication route, which **Android 12+** selects via `setCommunicationDevice()`. Below
   Android 12 the app starts the legacy SCO link, which the platform confirms later — the
   line rebuilds when the SCO device appears, so the first turn there is the one to doubt.
   **Field-confirmed on 0.8.1** with a Bluetooth headset (maintainer, 2026-10-19): the
   headset became the route and carried the call. Keep the check in the pass — the core
   changed underneath it — but it is no longer an unproven claim.

## Troubleshooting

- **"Can't reach the gateway"** — check the network/tailnet and the endpoint;
  `/v1/models` must answer. Plain `http://` is refused except for `*.ts.net` names,
  and even those are refused while Tailscale is not connected: with the tunnel down
  the name is answered by whatever network the phone is on.
- **"Preparing your voice…" stays up** — a required model is missing or still
  downloading (Settings → Voice models).
- **A model download stalls** — it resumes by itself when the network returns; the
  notification has Pause and Resume.
- **No natural voice** — no on-device voice model is installed (Piper or Supertonic 3), so the system TTS is speaking.
- **A headset is attached but the phone's own mic is used** — read `event=comm-route` at line
  open. `action=none` alongside the device list means the platform offered nothing routable
  (a headset connected for media only is not a microphone), and `action=set ok=false` means
  the route was refused. Check that Android's own dialer uses the headset mic — if it does
  not, the pairing is the problem, not the app. With hardware AEC/NS off, capture is a raw
  phone mic by design (verify step 12).
