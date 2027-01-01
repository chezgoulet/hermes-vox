# BLOCKED — 0.11 locked-phone approval refusal

No product decision is blocked on this branch.

The 0.11 roadmap unit **“Locked phone, no approval”** is implemented and covered by off-device
tests: `VoiceController` refuses a spoken or tapped yes while the keyguard is up or the device is
locked, leaves the pending request untouched until unlock, and says why via the localised
`hv_approval_locked` resource; `LockedApprovalTest` catches regressions. `SECURITY.md`, the app
skill and `docs/RELEASE-0.11.0.md` describe the rule without claiming a device pass.

What still sits outside this lane is unchanged: the owner/device checks in
`docs/RELEASE-0.11.0.md` §2 and §5, the owner's posting of `docs/NOTE-0.11-PHONE-TOOLS.md`, and the
CI rename of the rolling channel's legacy nightly filenames/tag prefix. No tag or publication was
made.
