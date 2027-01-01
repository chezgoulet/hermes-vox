package com.hermesvox

/**
 * What changed in this version, and what the user has to do about it.
 *
 * The notes ship inside the APK rather than being fetched: an update banner that
 * needs the network to explain itself is useless on the launch where the network
 * is exactly what broke. Entries live here, next to the version that ships them,
 * and are covered by unit tests.
 *
 * Alerts are for things a user must act on — a breaking change, a new permission,
 * a migration — not for marketing. An alert carries a short body and one action
 * the app can route itself.
 */
internal enum class AlertAction { ENTITY, MODELS, URL, NONE }

internal data class ReleaseAlert(
    val id: String,
    val title: String,
    val body: String,
    val action: AlertAction,
    val label: String,
    val url: String = "",
)

internal data class ReleaseNote(
    val versionCode: Int,
    val versionName: String,
    val title: String,
    val bullets: List<String>,
    val alerts: List<ReleaseAlert> = emptyList(),
    /** Localised title and bullet string resources; when present these replace the literals. */
    val titleRes: Int = 0,
    val bulletRes: List<Int> = emptyList(),
) {
    fun resolvedTitle(resources: android.content.res.Resources): String =
        if (titleRes != 0) resources.getString(titleRes) else title

    fun resolvedBullets(resources: android.content.res.Resources): List<String> =
        if (bulletRes.isNotEmpty()) bulletRes.map { resources.getString(it) } else bullets
}

internal object ReleaseNotes {

    /** 0 means "this install has never recorded a version" — a fresh install. */
    const val PREF_LAST_SEEN = "last_seen_version_code"

    /**
     * Show on an upgrade only. A fresh install meets onboarding, not a changelog,
     * and a downgrade (a sideload of an older APK) must not resurrect old notes.
     */
    fun shouldShow(seenVersion: Int, currentVersion: Int, hasEntry: Boolean): Boolean =
        hasEntry && seenVersion > 0 && currentVersion > seenVersion

    fun forVersion(versionCode: Int): ReleaseNote? = ENTRIES.firstOrNull { it.versionCode == versionCode }

    val ENTRIES: List<ReleaseNote> = listOf(
        ReleaseNote(
            versionCode = 154,
            versionName = "0.11.0",
            title = "0.11.0",
            bullets = listOf("0.11.0"),
            titleRes = R.string.hv_release_0_11_0_title,
            bulletRes = listOf(
                R.string.hv_release_0_11_0_1,
                R.string.hv_release_0_11_0_2,
                R.string.hv_release_0_11_0_3,
                R.string.hv_release_0_11_0_4,
                R.string.hv_release_0_11_0_5,
                R.string.hv_release_0_11_0_6,
                R.string.hv_release_0_11_0_7,
                R.string.hv_release_0_11_0_8,
            ),
        ),

        ReleaseNote(
            versionCode = 153,
            versionName = "0.10.1",
            title = "Piper voices restored",
            bullets = listOf(
                "Piper voices are back alongside Supertonic 3 and the system voice: en-US and the French Siwis, Tom and UPMC voices can be downloaded, selected and used under GPL-3.0.",
                "Supertonic 3 remains the default on-device voice while experimental when it is installed; Piper is selectable and the fallback when Supertonic is not installed, and the system voice remains the fallback when no on-device voice model is installed.",
                "A stored voice choice is kept: an existing Supertonic, Piper or system selection does not silently change.",
            ),
        ),

        ReleaseNote(
            versionCode = 152,
            versionName = "0.10.0",
            title = "The Reset Release",
            bullets = listOf(
                "A reset release: a little polish, a little cleanup, dusting off the cobwebs, and getting development momentum rolling again. Versioning, governance and the roadmap are reset so they make sense from here. Thank you to everyone who contributed, tested and filed issues along the way.",
                "Nothing on the alpha panel is a switch that does nothing, and it answers me when it acknowledges.",
                "The wake word preview and its enrolment screen are gone: there was no detector behind them. A future wake word will return with one.",
                "Set Digital Assistant to Hermes Vox is no longer an alpha experiment. It sits in Settings and works with Alpha features off; Android grants the role, never Vox itself.",
                "Judge when you finish (semantic endpointing) now defaults off and stays available as an opt-in switch in Hearing.",
                "Acknowledgement sounds use only clips that are installed; a missing clip is logged as reason=clip-missing with its name instead of failing silently.",
                "The on-device voice is Supertonic, with the system voice as the fallback; the Piper voices were removed.",
            ),
        ),

        ReleaseNote(
            versionCode = 142,
            versionName = "0.8.1",
            title = "The headset release",
            bullets = listOf(
                "A paired Bluetooth, wired or USB headset becomes the call's route — at line open, and again if one is attached mid-call.",
                "Nightlies are tagged at the commit they were built from and install over the release.",
                "The microphone, speech recognition and voice models behave exactly as before.",
            ),
        ),

        ReleaseNote(
            versionCode = 143,
            versionName = "0.9.0",
            title = "The HTTPS release",
            bullets = listOf(
                "HTTPS to Hermes Endpoints is now enforced. A plain-http gateway — including a bare 192.168.x.x address — is refused, with an error that says how to fix it. A tailnet MagicDNS name still works over plain HTTP.",
                "Barge-in improvements: talking over the reply stops it in a fraction of a second, and the threshold is measured from your phone's own speaker instead of assumed.",
                "The entity no longer mistakes its own greeting for you, and the spoken text keeps pace with the voice instead of jumping to the end.",
                "Sound cues: the being's states now have a voice of their own, generated from its motion. Settings → Sound cues.",
                "The connection test stops calling a working gateway failed.",
                "Wake word is here as a preview — you can record your takes; nothing listens yet.",
            ),
            alerts = listOf(
                ReleaseAlert(
                    id = "https-only",
                    title = "Your gateway must use HTTPS",
                    body = "Android now blocks plain HTTP for anything but a *.ts.net name. On the gateway host run `tailscale serve --bg 8080`, then enter https://<machine>.<tailnet>.ts.net as the entity endpoint.",
                    action = AlertAction.ENTITY,
                    label = "Open connection settings",
                ),
            ),
        ),

        ReleaseNote(
            versionCode = 144,
            versionName = "0.9.0.1",
            title = "The /new fix",
            bullets = listOf(
                "Starting a new session with /new during a call no longer leaves the call deaf. The call closes and re-opens its microphone itself, in about two seconds — no hang-up needed.",
            ),
        ),

        ReleaseNote(
            versionCode = 145,
            versionName = "0.9.0.2",
            title = "The fallback release",
            bullets = listOf(
                "A phone with no working system text-to-speech engine can now start a call. Replies arrive as text and the status line names the engine failure, instead of the call stopping with \"Voice models failed to load\".",
                "Cold start: the listening indicator now waits until the microphone is actually capturing, and the first attempt retries once if the audio route is still coming up.",
            ),
        ),

        ReleaseNote(
            versionCode = 146,
            versionName = "0.9.0.3",
            title = "The hearing fix",
            bullets = listOf(
                "A phone whose text-to-speech engine could not be reached can now speak. Android 11 and later hide other apps' services unless an app declares that it needs them, and Vox never declared it — so the engine was invisible to the app while every other app on the phone spoke normally.",
                "If no speech engine is available at all, the call still opens as text and the status line names the reason.",
            ),
        ),
        ReleaseNote(
            versionCode = 151,
            versionName = "0.9.1.4",
            title = "Out loud again",
            bullets = listOf(
                "Voice now plays through the speaker on a call with no headset attached. It was going to the earpiece, because that is where Android sends the communication stream unless asked otherwise.",
                "A Bluetooth or wired headset still takes the call when one is connected, and the route is released at hang-up.",
            ),
        ),

        ReleaseNote(
            versionCode = 150,
            versionName = "0.9.1.3",
            title = "The cleanup cut",
            bullets = listOf(
                "Short replies no longer hold the call. A reply under four seconds of audio could sit on \"The entity is working\" for two minutes; it now starts and finishes in a second or two.",
                "The call shows what it is waiting for — connecting, loading speech recognition, loading voice models, loading the local model — and goes green when all of it is ready.",
                "Supertonic is the on-device voice; the system voice remains the fallback.",
                "The screen names the connection once: Hermes-Agent for the built-in default, the profile's label otherwise.",
                "A saved profile can be removed, and Settings no longer shrinks the call into a small window.",
                "Mood markers are never spoken aloud.",
            ),
        ),

        ReleaseNote(
            versionCode = 149,
            versionName = "0.9.1.2",
            title = "The profile fix, corrected",
            bullets = listOf(
                "A gateway that answers with only a default line is now checked against the address that line actually names. A name the gateway does not serve is reported as unreachable instead of being saved as a profile.",
                "A one-profile gateway answering with the default line still adds that profile, which is what 0.9.1.1 was for.",
                "Renaming a profile now says so when its VOX.md could not be moved, instead of leaving the document silently under the old name.",
            ),
        ),

        ReleaseNote(
            versionCode = 148,
            versionName = "0.9.1.1",
            title = "The profile fix",
            bullets = listOf(
                "Profiles now populate from the gateway. The app asks for the list and states the shape it expects, and a reply that names the profiles in a table, behind a marker or as a bare list is read rather than discarded.",
                "A gateway that serves only its default profile — or answers with just the default line — now produces that profile instead of \"no usable profiles\".",
                "When a list cannot be used, the line says which failure it was: no block, a block with no names, names that did not fit the rule, or no answer. The count of rejected names is logged.",
                "If the host root rejects the active profile's key, the ask is retried against the profile itself, so a per-profile key no longer looks like a host that will not answer.",
                "Profiles can be renamed: long-press a row in the Profiles sheet. The address carries the identity; the name is your label.",
                "After Settings changes the address, the app offers once to rename the profile to match it, and never renames silently.",
                "Names up to 64 characters are accepted, matching the host's own rule.",
            ),
        ),

        ReleaseNote(
            versionCode = 147,
            versionName = "0.9.1",
            title = "The daylight release",
            bullets = listOf(
                "Light mode is a real ground now, not a black panel: every visual family has its own light value, a hot core is drawn as denser ink rather than brighter light, and the reply text, call glyphs and verdict chips all clear a measured contrast floor.",
                "Settings is split by what you are changing — Being, Hearing, Voice, Presence — and every row says what it changes. Advanced rows sit behind one disclosure per section.",
                "The status line says what is running, and on what, in plain verbs. A long job shows movement without inventing a percentage, and a failure says what failed in the same line.",
                "Share with agent: the clipboard and any file on the phone become a named artifact — a URL becomes a .txt, an image stays an image — and other apps can hand Vox a file. Nothing is sent until you confirm.",
                "Vox can be your phone's assistant. Granting the role is a Settings action, and the side-button mapping itself belongs to the phone maker, not to this app.",
                "A new session during a call re-opens the microphone immediately, so /new no longer leaves the call deaf for a turn; starting over never waits on the gateway.",
                "An interrupted reply stops the audio that was already in flight: every frame is keyed to its reply, so nothing from the old answer resumes after you start speaking.",
                "Presence is a layer rather than a mode, and a repaired presence line is logged as repaired — a shortened reply is never read as silence.",
                "Presence may see what the phone is doing but never act on it. Phone actions belong to Hermes: with Phone tools set up and the action's permission granted, Hermes sets the timer; without it, it says so. The two Alpha choices are independent.",
                "The app can teach your agent about itself: after the connection is verified it offers, once, to install the app skill on the gateway.",
            ),
        ),
    )
}
