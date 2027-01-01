# A gateway with a private CA or a self-signed certificate

Out of the box Hermes Vox accepts only server certificates the phone's system store vouches for
(and, for `*.ts.net`, CAs installed in Android). A gateway on a LAN usually has neither. This page
is how to approve its certificate in the app, what that approval means and what it does not
(issue #629).

Code: `android/app/src/main/java/com/hermesvox/core/ServerTrust.kt`, `ServerTrustRow.kt`.

## Approve a certificate

The **Server certificate** row is in three places, each about the address beside it: the
first-run connection form, **Settings → Entity & Connection → Entity**, and the remote STT panel
in **Settings → Hearing**.

- **Choose file** reads a PEM or DER file: your root CA, an intermediate, or the server's own
  certificate. A bundle may hold up to eight. Private keys in the file are ignored.
- **Fetch** asks the server which certificates it presents and lets you pick one. Nothing else is
  sent: the handshake is abandoned before any request, key or client certificate.

Both end in a dialog that names the address and shows each certificate's subject, issuer, names,
expiry and **SHA-256 fingerprint**. Compare it with the original:

```bash
openssl x509 -in ca.crt -noout -fingerprint -sha256     # add -inform DER for a DER file
```

With **Fetch** that comparison is the whole protection: the certificate came over the network you
have not verified yet. **Clear** returns the address to the system store.

## A CA, or an exact pin

| You approve | What is accepted | When the server certificate is renewed |
|---|---|---|
| a CA (root or intermediate) | any certificate it issued for that host name | nothing to do |
| the server's own certificate | exactly that certificate | approve the new one |

Prefer the CA. If Android cannot check your root's signatures (it has no RSA with SHA-3, for
example), approve the intermediate that issued the server certificate; **Fetch** offers it.

A server that sends only its own certificate needs either its issuing intermediate approved, or a
file holding both root and intermediate. Sending the full chain is the better fix.

## What the approval means

- **It is for one origin**, a host and a port, stored as `server_trust_<host>:<port>` in the `hv`
  preferences. It is not per profile: every profile on that address uses it.
- **Editing the address clears the approval.** The old origin's approval is cleared too — returning
  to it later requires approving again — and the replacement origin's old approval is cleared
  unless you approved it again in the same edit. This includes edits to a plain-HTTP or invalid
  address and back. There is no retained-until-Clear approval for an address you have left. In
  the Settings Entity dialog, **Trust** and **Clear** take effect only when the dialog is saved;
  **Cancel** leaves stored approvals unchanged.
- **Only the approved certificate counts there.** For that origin the system store and CAs
  installed in Android are not consulted, so neither can vouch for an impostor.
- **The host name is still verified**, and so are the dates, even for an exact pin. Expired or
  not-yet-valid certificates and anchors are refused. There is no `HostnameVerifier` in this app.
- **It fails closed.** A different certificate, a redirect to another host, or a stored value that
  cannot be read refuses the connection before the API key is sent.
- **Every other address is unchanged**, on the platform's rules.
- **It works together with a client certificate** ([MTLS-PER-ORIGIN.md](MTLS-PER-ORIGIN.md)).
  Server trust stays per origin for every profile on that address; the client certificate is
  bound to `(profileId, origin)`, and probes and live connections select both choices.

## When a connection is refused

The first-run form, the connection test and the row name the reason. The log has one line per
change of state:

```
event=server-trust state=refused reason=<token> host=<host:port>
```

| `reason=` | Means |
|---|---|
| `server-cert-mismatch` | the server's certificate is neither the approved one nor issued by it |
| `server-cert-expired` | the server's certificate or an approved anchor is expired or not valid yet |
| `ca-signature-unsupported` | the approved CA signs with an algorithm Android lacks; approve the intermediate instead |
| `trusted-cert-unreadable` | the stored approval is damaged; choose the certificate again |
| `origin-mismatch` | the connection went to another host or port, usually a redirect |

## What it does not protect

- Whoever holds an approved CA's key can impersonate that one address.
- Revocation is not checked. Clear the approval if a key leaks.
- Model downloads go to a public host and never use an approval.
- A fingerprint compared by eye is only as good as that comparison: never trust a **Fetch** result
  without checking it against the fingerprint printed on the server's own console.
