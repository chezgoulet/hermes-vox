# Phone tools is leaving in 0.11

*Draft for the owner to post before the 0.11 candidate. D45 asks for a public note before a
capability is removed.*

**Phone tools will be removed from Hermes Vox in 0.11.** It let your agent set timers, change the
volume, read your calendar and so on. It has always been an alpha feature, off by default.

**Why.** Vox is for talking to your own agent, with speech that runs on your phone. Phone tools had
grown to about a quarter of the app, and the time it took came out of the voice.

**What changes when you update**

- The Phone Tools row and its permissions go: contacts, calendar, usage access and notification
  reading.
- Vox deletes the access token, your choices for each group, the action history and its access to any
  folder you picked.
- Sharing a file with your agent still works. So do the agent's own approval requests.

**What you should do**

- If you set it up, remove the `vox` entry from your gateway's MCP configuration.
- **If your agent saved notes on the phone, copy them out before updating.** Vox will not delete them,
  but 0.11 has no screen that shows them.

**If you rely on it, please say so here**, and say which part. The code stays available on a tagged
version for anyone who wants to carry it on as its own app.
