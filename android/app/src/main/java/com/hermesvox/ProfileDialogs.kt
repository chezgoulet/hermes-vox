package com.hermesvox

import android.app.AlertDialog
import android.content.SharedPreferences
import android.text.InputType
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.hermesvox.core.ProfileReach
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The profile switcher (#174): list → pick → done. Opened from **Profiles** in the commands
 * sheet, where the active profile is shown.
 *
 * **It picks.** Profiles are configured on the host and Vox chooses among them, so there is no
 * add and no general connection editor here — the sheet renders the registry, marks the one in
 * use, and a tap switches. A long-press renames the saved profile's display label (the address
 * carries the identity). The one narrow edit is a saved profile whose key the host refused
 * (401/403): its row is marked `key refused`, a tap opens a masked key field and a targeted
 * re-probe (never a switch), and saving uses [SecureStore.seal] with the degraded fallback
 * reported. The connection form (Settings → Entity, and first run) is a separate door and
 * still writes the one connection the app holds.
 *
 * #384: the list comes from the agent, asked in conversation (SPEC-conversational-bridge §A).
 * [refreshFromHost] tries `GET <base>/v1/profiles` first (the #382 fast path) and otherwise
 * sends one non-streaming `POST <base>/v1/chat/completions` carrying [ProfilesAsk.ASK], on
 * the same bearer and never through the voice pipeline — the reply is not spoken and never
 * enters the call transcript. Only the assistant's text is read, and every name it names is
 * probed before it is saved: the list is a hint, the probe is the proof.
 *
 * The ask runs on connect and on an explicit refresh, is cached in between, and is refused
 * inside 60 s of the last one. Opening the switcher never asks — it renders the cache
 * instantly — and so does a connect while the cached answer is younger than 15 minutes:
 * the line shows its age and no turn is sent. Only a refresh (or a connect after the
 * window) asks again. A live call defers the ask until it ends, so a profile refresh can
 * never disturb a conversation. A profile the host stopped serving (or one whose probe
 * fails) is shown as unavailable, never deleted, because the key belongs to the user.
 */
class ProfileDialogs(
    private val activity: AppCompatActivity,
    private val prefs: SharedPreferences,
    private val onSwitch: (Profiles.Profile) -> Unit,
    private val onRegistryChanged: () -> Unit = {},
) {
    fun list(): List<Profiles.Profile> = Profiles.decode(prefs.getString(Profiles.PREF_LIST, "").orEmpty())
    fun activeName(): String = prefs.getString(Profiles.PREF_ACTIVE, "").orEmpty()

    /** The profile line's words, kept in string resources so they follow the app locale. */
    private val lineText = object : ProfilesAsk.LineText {
        override fun added(count: Int): String =
            if (count == 1) activity.getString(R.string.hv_profile_added_one)
            else activity.getString(R.string.hv_profile_added_other, count)
        override fun notReachable(names: String): String =
            activity.getString(R.string.hv_profile_not_reachable, names)
        override fun refusedKey(names: String): String =
            activity.getString(R.string.hv_profile_refused_key, names)
        override fun whole(count: Int): String =
            if (count == 1) activity.getString(R.string.hv_profile_whole_one)
            else activity.getString(R.string.hv_profile_whole_other, count)
        override fun noBlock(): String = activity.getString(R.string.hv_profile_fallback_no_block)
        override fun emptyBlock(): String = activity.getString(R.string.hv_profile_fallback_empty_block)
        override fun unusable(count: Int): String =
            if (count == 1) activity.getString(R.string.hv_profile_fallback_unusable_one)
            else activity.getString(R.string.hv_profile_fallback_unusable_other, count)
        override fun timeout(): String = activity.getString(R.string.hv_profile_fallback_timeout)
    }
    private fun save(list: List<Profiles.Profile>) =
        prefs.edit().putString(Profiles.PREF_LIST, Profiles.encode(list)).apply()

    /** The last thing this host said. null = not asked yet, so say nothing about it. */
    @Volatile private var answer: ProfilesAsk.Result? = null

    /** When the last ask finished — the cache's clock, and the 60 s refresh guard. */
    @Volatile private var askedAt: Long = 0L

    /** Saved profiles this host did not prove — kept and marked, never deleted. */
    @Volatile private var gone: List<String> = emptyList()

    /**
     * Saved profiles whose own key the last probe was refused (401/403). In-memory only:
     * process death clears it, a Named answer's completed probes replace it, a host switch
     * invalidates it, a sheet reopen on the same host keeps it, a failed refresh keeps it,
     * and a changed key invalidates that row by identity.
     */
    @Volatile private var refusals: ProfileRefusals.Snapshot = ProfileRefusals.Snapshot()

    /** The partial-refresh line (`2 profiles added · 1 not reachable`), null when whole. */
    @Volatile private var partial: String? = null

    /** One question at a time: a connect-time ask and a refresh must not race. */
    @Volatile private var asking = false

    /** A refresh that arrived during a live call, remembered for when it ends. */
    @Volatile private var deferred: ProfilesAsk.AskKind? = null

    /** The switcher currently on screen, so an answer that lands late can still land visibly. */
    private var open: ProfileSheet? = null

    /** The first use: the connection the app already has becomes the first profile, so the
     *  user never re-enters it. Named after the agent — and it starts out owning the device-wide
     *  voice and look, which are, after all, what this phone is already doing. */
    private fun seeded(): List<Profiles.Profile> {
        val l = list()
        if (l.isNotEmpty() || prefs.getString(Profiles.K_URL, "").isNullOrBlank()) return l
        val name = prefs.getString(Profiles.K_AGENT, "").orEmpty().ifBlank { "Default" }.take(Profiles.NAME_MAX)
        val first = ProfileScope.adopt(
            Profiles.fromPrefs(name) { prefs.getString(it, "").orEmpty() },
            ScopedPrefs.reader(prefs),
        )
        save(listOf(first))
        prefs.edit()
            .putString(Profiles.PREF_ACTIVE, first.name)
            .putString(Profiles.K_ID, first.id)
            .apply()
        com.hermesvox.core.MtlsConfig.migrateLegacy(prefs, first.id)
        return listOf(first)
    }

    /** The switcher reads the cache instantly; it never asks. */
    fun showSwitcher() {
        renderSwitcher()
    }

    private fun renderSwitcher() {
        // One sheet at a time: a second tap on the command while it is open repaints it rather
        // than stacking a dialog the user cannot see behind the first.
        open?.takeIf { it.isShowing() }?.dismiss()
        // A sheet reopen keeps a same-host refusal snapshot (the switcher reads its cache);
        // a host switch invalidates it before anything is drawn.
        val base = prefs.getString(Profiles.K_URL, "").orEmpty().trim()
        refusals = ProfileRefusals.forHost(refusals, base)
        val refused = this.refusals
        val l = seeded()
        val active = activeName()
        val gone = this.gone
        val sheet = ProfileSheet(
            act = activity,
            rows = { l.map { p ->
                ProfileSheet.Row(
                    p,
                    p.name.equals(active, ignoreCase = true),
                    p.name in gone,
                    refused.isRefused(p),
                )
            } },
            note = { message() },
            onSwitch = { p -> if (!p.name.equals(activeName(), ignoreCase = true)) onSwitch(p) },
            onRefresh = { refreshFromHost(ProfilesAsk.AskKind.REFRESH) },
            onRename = { p -> renameProfile(p) },
            onRefused = { p -> promptRefusedKey(p) },
        )
        open = sheet
        sheet.show()
    }

    /**
     * Rename the saved profile's local label. Long-press in the sheet opens one field
     * pre-filled with the current name; a duplicate or an invalid label stays in the dialog
     * as an inline error. The address, key, model, agent name, scope, provider and own values
     * are not touched, and the active pref is updated in the same write when the active
     * profile is the one renamed.
     */
    private fun renameProfile(p: Profiles.Profile) {
        val field = EditText(activity).apply {
            setText(p.name)
            inputType = InputType.TYPE_CLASS_TEXT
            setSelectAllOnFocus(true)
            setSingleLine()
        }
        val pad = (16 * activity.resources.displayMetrics.density).toInt()
        val wrap = android.widget.FrameLayout(activity).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(field)
        }
        val dlg = AlertDialog.Builder(activity)
            .setTitle("Rename profile")
            .setView(wrap)
            .setPositiveButton("Rename", null)
            .setNegativeButton("Cancel", null)
            // #174 follow-up: a saved row can be forgotten. Not an editor and not a host
            // change — it deletes what this phone remembers about that connection.
            .setNeutralButton("Remove", null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).setOnClickListener {
                confirmRemove(p)
            }
            dlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val to = field.text.toString().trim()
                val r = Profiles.rename(list(), p.name, to, activeName())
                if (!r.changed) {
                    field.error = renameError(r.error)
                    return@setOnClickListener
                }
                val newName = Profiles.find(r.list, to)?.name.orEmpty()
                val moved = VoxMirror.renameSlot(activity, p.name, newName)
                prefs.edit()
                    .putString(Profiles.PREF_LIST, Profiles.encode(r.list))
                    .putString(Profiles.PREF_ACTIVE, r.active)
                    .apply()
                dlg.dismiss()
                onRegistryChanged()
                renderSwitcher()
                if (moved == VoxMirror.RenameSlot.FAILED) {
                    toast("Renamed. Its VOX.md could not be moved; resync it from the profile.")
                } else if (moved == VoxMirror.RenameSlot.DESTINATION_EXISTS) {
                    toast("Renamed. The old VOX.md was left in place because the new name already had one.")
                }
            }
        }
        dlg.show()
    }

    /**
     * Forget a saved profile, after asking. The host keeps its profile; the phone forgets the
     * address, key, model and scope, and the profile's own VOX.md goes with them. Refused for
     * the profile in use — switch first — because a live session would otherwise point at an
     * address the app no longer has.
     */
    private fun confirmRemove(p: Profiles.Profile) {
        AlertDialog.Builder(activity)
            .setTitle("Remove ${p.name}?")
            .setMessage(
                "This phone forgets its address, key and model, and its VOX.md. The profile " +
                    "itself stays on the host, and you can add it again by refreshing."
            )
            .setPositiveButton("Remove") { _, _ ->
                val r = Profiles.remove(list(), p.name, activeName())
                if (r.error != null) {
                    toast(
                        if (r.error == Profiles.RemoveError.ACTIVE)
                            "Switch to another profile first"
                        else "That profile is no longer saved"
                    )
                    return@setPositiveButton
                }
                prefs.edit()
                    .putString(Profiles.PREF_LIST, Profiles.encode(r.list))
                    .apply()
                VoxMirror.removeSlot(activity.filesDir, p.name)
                onRegistryChanged()
                renderSwitcher()
                toast("Removed ${p.name} from this phone")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /**
     * The one narrow edit the picker allows: a saved profile whose key the host refused
     * (401/403). The field is a masked password field; saving seals through
     * [SecureStore.seal] (never `encrypt`, and a degraded fallback is shown, never silent),
     * persists the profile's key, and re-probes that row. "Try saved key" re-probes without
     * changing the key. Neither path switches profiles.
     */
    private fun promptRefusedKey(p: Profiles.Profile) {
        val field = EditText(activity).apply {
            // Masked field (the programmatic equivalent of android:inputType="textPassword").
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine()
            hint = activity.getString(R.string.hv_profile_key_hint, p.name)
            setSelectAllOnFocus(true)
        }
        val pad = (16 * activity.resources.displayMetrics.density).toInt()
        val wrap = android.widget.FrameLayout(activity).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(field)
        }
        val dlg = AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.hv_profile_key_refused_title, p.name))
            .setMessage(activity.getString(R.string.hv_profile_key_refused_message, p.name))
            .setView(wrap)
            .setPositiveButton(activity.getString(R.string.hv_profile_save_try), null)
            .setNegativeButton(R.string.hv_cancel, null)
            .setNeutralButton(activity.getString(R.string.hv_profile_try_saved_key), null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).setOnClickListener {
                dlg.dismiss()
                reprobe(p)
            }
            dlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val raw = field.text.toString().trim()
                if (raw.isEmpty()) {
                    field.error = activity.getString(R.string.hv_profile_enter_key)
                    return@setOnClickListener
                }
                // L6: normally ciphertext; if the Keystore refuses, seal says so and the
                // save site shows DEGRADED_LINE. The value itself is never logged.
                val sealed = SecureStore.seal(raw)
                if (sealed.degraded) toast(SecureStore.DEGRADED_LINE)
                val updated = p.copy(keyEnc = sealed.stored)
                saveProfileKey(updated)
                refusals = ProfileRefusals.without(refusals, updated)
                dlg.dismiss()
                reprobe(updated)
            }
        }
        dlg.show()
    }

    /**
     * Persist one profile's key (the refused-row repair) without changing anything else.
     * Both the registry row and the live key are selected by address as well as name, so a
     * same-named profile on another host is never overwritten or key-swapped.
     */
    private fun saveProfileKey(p: Profiles.Profile) {
        val updated = Profiles.upsertByAddress(list(), p)
        val liveUrl = prefs.getString(Profiles.K_URL, "").orEmpty()
        val liveHere = Profiles.isActiveConnection(activeName(), liveUrl, p)
        prefs.edit().apply {
            putString(Profiles.PREF_LIST, Profiles.encode(updated))
            if (liveHere) putString(Profiles.K_KEY, p.keyEnc)
        }.apply()
        if (!activity.isFinishing && !activity.isDestroyed) onRegistryChanged()
    }

    /**
     * Re-probe one refused row. This deliberately bypasses [ProfilesAsk.decide]: it is not
     * an ask turn, so the 60 s refresh guard and the 15 min cache do not apply, and it must
     * not stamp `askedAt` (the ask cache's clock). A 200 clears the row's refusal; a
     * 401/403 from the profile's own route keeps it; a timeout or root-route refusal is
     * silence about this credential, so it leaves the row's refusal as it was. Runs off the
     * UI thread, and its completion is ignored if the host changed or the row was removed
     * or re-keyed while the probe was in flight.
     */
    private fun reprobe(p: Profiles.Profile) {
        val activeEnc = prefs.getString(Profiles.K_KEY, "").orEmpty()
        val own = p.keyEnc
        val primary = own.ifBlank { activeEnc }
        val fallback = if (own.isNotBlank() && own != activeEnc) activeEnc else ""
        val probe = ProfilesAsk.Probe(
            name = p.name,
            url = HostProfiles.modelsUrl(p.url),
            isDefault = false,
            keyEnc = primary,
            fallbackKeyEnc = fallback,
            profileId = Profiles.withId(p).id,
        )
        val local = list()
        val host = ProfileRefusals.hostOf(p.url)
        thread {
            val verdict = probeOneProfile(probe, local)
            activity.runOnUiThread {
                val currentBase = prefs.getString(Profiles.K_URL, "").orEmpty().trim()
                if (host.isBlank() || currentBase.isBlank() ||
                    ProfileRefusals.hostOf(currentBase) != host) return@runOnUiThread
                val saved = Profiles.findByAddress(list(), p.url)
                val stillSaved = saved != null && saved.keyEnc == p.keyEnc
                if (!stillSaved || saved == null) return@runOnUiThread
                refusals = ProfileRefusals.withProbe(
                    refusals, host, saved, verdict, ProfileRefusals.Origin.REPROBE,
                )
                val proved = verdict.provedKeyEnc
                if (proved != null && proved != saved.keyEnc) {
                    // Save from the re-fetched row, not the pre-probe copy: an edit made while
                    // the probe was in flight (a rename) must not be silently reverted.
                    saveProfileKey(saved.copy(keyEnc = proved))
                }
                val shown = open
                if (shown != null && shown.isShowing()) {
                    shown.dismiss()
                    renderSwitcher()
                }
            }
        }
    }

    private fun renameError(error: Profiles.RenameError?): String = when (error) {
        Profiles.RenameError.UNKNOWN -> "That profile is no longer saved"
        Profiles.RenameError.UNCHANGED -> "That is already the name"
        Profiles.RenameError.BLANK -> "Enter a name"
        Profiles.RenameError.TOO_LONG -> "Use ${Profiles.LABEL_MAX} characters or fewer"
        Profiles.RenameError.BAD_CHARS -> "Use letters, digits, spaces, - or _"
        Profiles.RenameError.DUPLICATE -> "That name is already used"
        null -> "That name cannot be used"
    }

    /** The one line under the list: freshness, a partial refresh, or a stated failure. */
    private fun message(): String? {
        partial?.let { return it }
        val a = answer ?: return null
        if (a is ProfilesAsk.Result.Failed) return ProfilesAsk.line(a, text = lineText)
        return if (askedAt > 0L) ProfilesAsk.freshness(askedAt, System.currentTimeMillis()) else null
    }

    /**
     * #384: ask the host which profiles it serves, then fold the answer into the registry.
     *
     * [kind] is what the user did. [ProfilesAsk.decide] owns the policy — the switcher never
     * asks, a fresh cache (15 min) is rendered instead of asked, a live call defers, a manual
     * refresh inside 60 s is refused — and this method is only the Android edge: the HTTP
     * calls and the probes. Runs off the UI thread.
     */
    fun refreshFromHost(kind: ProfilesAsk.AskKind = ProfilesAsk.AskKind.REFRESH) {
        val now = System.currentTimeMillis()
        when (ProfilesAsk.decide(kind, askedAt, now, MainActivity.callIsLive())) {
            ProfilesAsk.AskDecision.READ_CACHE -> return
            ProfilesAsk.AskDecision.REFUSE_RECENT -> {
                toast("Checked less than a minute ago")
                return
            }
            ProfilesAsk.AskDecision.DEFER -> {
                deferred = kind
                toast("Will check when the call ends")
                return
            }
            ProfilesAsk.AskDecision.NOW -> Unit
        }
        if (asking) return
        val base = prefs.getString(Profiles.K_URL, "").orEmpty().trim()
        if (base.isBlank()) return
        val stored = prefs.getString(Profiles.K_KEY, "").orEmpty()
        val key = GatewayKey.resolve(stored) { SecureStore.decrypt(it) }
        if (key.isBlank()) {
            // Nothing to authenticate with: the host was never asked, so it cannot be said
            // to have listed anything. Say the honest line and do not stamp the cache.
            settle(ProfilesAsk.Result.Failed(ProfilesAsk.Failure.NO_BLOCK, -1), base, stored, "", 0L,
                emptyMap(), -1, kind, answeredBy = "none", stamp = false)
            return
        }
        asking = true
        // A Named answer's completed probes replace the refusal snapshot in settle(); a
        // refresh with no answer keeps the last proven snapshot, mirroring `gone`.
        val local = seeded()
        val activeId = Profiles.activeId { prefs.getString(it, "").orEmpty() }
        val scope = SessionScope.normalize(prefs.getString(SessionScope.PREF, "").orEmpty())
        val model = prefs.getString(Profiles.K_MODEL, "").orEmpty()
        thread {
            try {
                val started = System.currentTimeMillis()
                // 1. The #382 route, opportunistically: one request, and the day Hermes ships it
                //    nothing here changes.
                val (fastCode, fastBody) = try { fetch(base, key, scope, activeId) } catch (_: Throwable) { -1 to "" }
                // 2. The route comes first, always. Only the Step.Ask branch may send the
                //    conversational turn: a fast-path answer suppresses it entirely.
                var answeredBy = "root"
                val result: ProfilesAsk.Result = when (val step = ProfilesAsk.step(fastCode, fastBody)) {
                    is ProfilesAsk.Step.Answered -> step.result
                    ProfilesAsk.Step.Ask -> {
                        val r = ask(base, key, model, activeId)
                        answeredBy = r.answeredBy
                        ProfilesAsk.fromChat(r.code, r.body, r.timedOut)
                    }
                }
                // 3. The list is a hint; the probe is the proof. Each probe carries its own
                //    saved key (own→active trial chain) instead of reusing the active key.
                val probes = if (result is ProfilesAsk.Result.Named)
                    ProfilesAsk.probes(base, result.served, local, stored) else emptyList()
                val probed = if (probes.isNotEmpty()) probeAll(probes, local) else emptyMap()
                val elapsed = System.currentTimeMillis() - started
                activity.runOnUiThread {
                    asking = false
                    settle(result, base, stored, model, elapsed, probed, fastCode, kind,
                        answeredBy = answeredBy, probes = probes)
                }
            } catch (_: Throwable) {
                // An unexpected failure must not wedge every later ask on `asking`.
                activity.runOnUiThread { asking = false }
            }
        }
    }

    /** Run a refresh that was deferred by a live call, now that the call has ended. */
    fun runDeferredAsk() {
        val kind = deferred ?: return
        deferred = null
        refreshFromHost(kind)
    }

    /** Apply one answer on the UI thread: save what changed, log it, re-render if open. */
    private fun settle(
        result: ProfilesAsk.Result,
        base: String,
        stored: String,
        model: String,
        elapsedMs: Long,
        probed: Map<String, ProfilesAsk.Probed>,
        fastCode: Int,
        kind: ProfilesAsk.AskKind,
        answeredBy: String = "root",
        stamp: Boolean = true,
        probes: List<ProfilesAsk.Probe> = emptyList(),
    ) {
        // The user may have switched hosts while the ask was out. That answer describes a
        // connection this screen is no longer on; using it would repaint the wrong host.
        if (base != prefs.getString(Profiles.K_URL, "").orEmpty().trim()) return
        val local = seeded()
        val before = answer
        val beforeRefusals = refusals
        var changed = false
        var added = 0
        var unreachable = 0
        var refused = 0
        var unavailable = 0
        when (result) {
            is ProfilesAsk.Result.Named -> {
                val applied = ProfilesAsk.settle(
                    local, base, stored, result, model, probed = probed, text = lineText,
                )
                added = applied.added
                unreachable = applied.unreachable.size
                refused = applied.refused.size
                unavailable = applied.merge.unavailable.size
                gone = applied.merge.unavailable
                partial = if (unreachable == 0 && refused == 0) null else applied.line
                changed = applied.merge.changed
                val origin = if (kind == ProfilesAsk.AskKind.CONNECT)
                    ProfileRefusals.Origin.CONNECT else ProfileRefusals.Origin.REFRESH
                refusals = ProfileRefusals.fromProbes(
                    ProfileRefusals.hostOf(base), local, probed, origin, probes,
                )
                if (changed) {
                    save(applied.merge.list)
                    if (!activity.isFinishing && !activity.isDestroyed) onRegistryChanged()
                }
            }
            is ProfilesAsk.Result.Failed -> {
                // Silence is not evidence that a profile is gone or its key unrefused: the
                // last proven view (`gone` and the refusal snapshot) is kept; only the line
                // changes. A Named answer's probes replace the snapshot above.
                partial = null
            }
        }
        answer = result
        if (stamp) askedAt = System.currentTimeMillis()
        VoxLog.d(
            "event=profiles-ask kind=${kind.name.lowercase()} " +
                "source=${sourceOf(result)} status=${statusOf(result)} ms=$elapsedMs fast=$fastCode " +
                "answered_by=$answeredBy added=$added unavailable=$unavailable " +
                "unreachable=$unreachable refused=$refused " +
                "reason=${ProfilesAsk.reasonOf(result, unreachable, refused)} " +
                "dropped=${droppedOf(result)} seen=${seenOf(result)}"
        )
        if (activity.isFinishing || activity.isDestroyed) return
        val shown = open
        // Only redraw when the list or the line would actually differ: an unchanged answer
        // must not make the switcher flicker under the user's finger.
        if (shown != null && shown.isShowing() &&
            (changed || before != result || beforeRefusals != refusals)) {
            shown.dismiss()
            renderSwitcher()
        }
    }

    private fun sourceOf(a: ProfilesAsk.Result): String = when (a) {
        is ProfilesAsk.Result.Named -> when (a.source) {
            ProfilesAsk.Source.FAST_PATH -> "fast"
            ProfilesAsk.Source.CONVERSATION -> "chat"
        }
        is ProfilesAsk.Result.Failed -> "none"
    }

    private fun statusOf(a: ProfilesAsk.Result): String = when (a) {
        is ProfilesAsk.Result.Named -> "200"
        is ProfilesAsk.Result.Failed -> a.code.toString()
    }

    private fun droppedOf(a: ProfilesAsk.Result): Int = when (a) {
        is ProfilesAsk.Result.Named -> a.dropped
        is ProfilesAsk.Result.Failed -> a.dropped
    }

    private fun seenOf(a: ProfilesAsk.Result): Int = when (a) {
        is ProfilesAsk.Result.Named -> a.seen
        is ProfilesAsk.Result.Failed -> a.seen
    }

    /**
     * A connection to the gateway with this profile's TLS choices for its origin, like every
     * other gateway request. The profile id is explicit (active profile for fetch/post, the
     * candidate's own id for a probe) so a probe can never borrow the active profile's
     * certificate, and every request closes its connection after use.
     */
    private fun gateway(url: String, profileId: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.setRequestProperty("Connection", "close")
        if (c is javax.net.ssl.HttpsURLConnection) {
            com.hermesvox.core.MtlsConfig.applyIfConfigured(c, url, prefs, profileId)
        }
        return c
    }

    /** `GET <base>/v1/profiles` with this connection's own key: status and body, or -1. */
    private fun fetch(base: String, key: String, scope: String, profileId: String): Pair<Int, String> = try {
        val c = gateway(HostProfiles.rootBase(base).trimEnd('/') + HostProfiles.PATH, profileId)
        try {
            c.requestMethod = "GET"
            c.connectTimeout = HostProfiles.TIMEOUT_MS
            c.readTimeout = HostProfiles.TIMEOUT_MS
            c.useCaches = false
            c.setRequestProperty("Authorization", "Bearer $key")
            if (scope.isNotEmpty()) c.setRequestProperty(SessionScope.HEADER, scope)
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val read = stream?.use { ProfilesAsk.readAtMost(it, HostProfiles.BODY_MAX) }
            read?.error?.let { throw it }   // unchanged: a broken fast-path read is no answer
            val body = read?.text.orEmpty()
            ProfileReach.observe(code, body, base)
            code to body
        } finally { c.disconnect() }
    } catch (_: Throwable) { -1 to "" }

    private data class Chat(
        val code: Int,
        val body: String,
        val timedOut: Boolean,
        /** Which base answered: the host root or the active profile's own path. */
        val answeredBy: String = "root",
    )

    /**
     * `POST <base>/v1/chat/completions`: the ask as a plain OpenAI-shaped turn, on the
     * bearer the app already holds, with a 45 s budget. Deliberately *not*
     * `VoiceController.sendText` — that speaks the reply and puts it in the call transcript,
     * which for a profile list is both wrong and noisy.
     *
     * The first attempt strips any `/p/<profile>` suffix and asks the host root. Hermes
     * resolves the API key per profile, so a profile that carries its own key makes the root
     * answer 401 (or a gateway may answer 404); either is retried **once** at the active
     * connection's own path, the un-stripped base. The #453 prohibition makes that turn
     * inert, so asking the profile is safe. The session scope is deliberately not sent: this
     * is not a conversation, and it must not write into the user's memory scope.
     */
    private fun ask(base: String, key: String, model: String, profileId: String): Chat {
        val root = HostProfiles.rootBase(base)
        val first = post(root, base, key, model, "root", profileId)
        if (first.code != 401 && first.code != 404) return first
        val own = HostProfiles.address(base)
        if (own.isBlank() || own == root) return first
        return post(own, base, key, model, "profile", profileId)
    }

    private fun post(
        urlBase: String,
        observedBase: String,
        key: String,
        model: String,
        answeredBy: String,
        profileId: String,
    ): Chat {
        // Field-2, item 3: `status=-1` used to be every transport failure at once. The phase,
        // the exception class and the bytes read now say which one it was.
        var phase = "connect"
        val t0 = System.currentTimeMillis()
        return try {
            val c = gateway(urlBase.trimEnd('/') + ProfilesAsk.PATH, profileId)
            try {
                c.requestMethod = "POST"
                c.connectTimeout = ProfilesAsk.TIMEOUT_MS
                c.readTimeout = ProfilesAsk.TIMEOUT_MS
                c.useCaches = false
                c.doOutput = true
                c.setRequestProperty("Authorization", "Bearer $key")
                c.setRequestProperty("Content-Type", "application/json")
                // #533: ask for the stream that registers the approval notifier.
                c.setRequestProperty("Accept", "text/event-stream")
                val body = ProfilesAsk.requestBody(model).toByteArray(Charsets.UTF_8)
                c.setFixedLengthStreamingMode(body.size)
                phase = "write"
                c.outputStream.use { it.write(body) }
                phase = "status"
                val code = c.responseCode
                phase = "read"
                val stream = if (code in 200..299) c.inputStream else c.errorStream
                val read = stream?.use { ProfilesAsk.readAtMost(it, ProfilesAsk.BODY_MAX) }
                val text = read?.text.orEmpty()
                read?.error?.let { e ->
                    VoxLog.w("event=profiles-net cut err=${e.javaClass.simpleName} status=$code " +
                        "bytes=${text.length} done=${ProfilesAsk.streamDone(text)} ms=${System.currentTimeMillis() - t0}")
                    if (e is SocketTimeoutException) throw e
                    // A 200 cut short keeps what arrived: the parser decides whether it holds a
                    // whole block (it never reads an unterminated one). Anything else is no answer.
                    if (code !in 200..299) throw e
                }
                ProfileReach.observe(code, text, observedBase)
                Chat(code, text, false, answeredBy)
            } finally { c.disconnect() }
        } catch (e: SocketTimeoutException) {
            VoxLog.w("event=profiles-net fail err=timeout phase=$phase ms=${System.currentTimeMillis() - t0}")
            Chat(-1, "", true, answeredBy)
        } catch (e: Throwable) {
            VoxLog.w("event=profiles-net fail err=${e.javaClass.simpleName} phase=$phase ms=${System.currentTimeMillis() - t0}")
            Chat(-1, "", false, answeredBy)
        }
    }

    /**
     * Run the probes: one `GET …/v1/models` per proven candidate, at most eight in flight,
     * each with a 10 s budget. A 200 is the only "usable".
     *
     * #579: a probe that fails is not immediately called an unreachable profile. A 404 that
     * is not the host's own missing-profile answer means this gateway serves no
     * `/p/<name>/…` route at all, and the root `/v1/models` is asked before the profile is
     * written off — the route that exists, in the words of the issue. Every probe writes one
     * dated line, because the refresh that produced the owner's failure logged nothing.
     */
    private fun probeAll(
        probes: List<ProfilesAsk.Probe>,
        local: List<Profiles.Profile>,
    ): Map<String, ProfilesAsk.Probed> {
        if (probes.isEmpty()) return emptyMap()
        val out = ConcurrentHashMap<String, ProfilesAsk.Probed>()
        val pool = Executors.newFixedThreadPool(minOf(ProfilesAsk.PROBE_CONCURRENCY, probes.size))
        try {
            for (batch in ProfilesAsk.batches(probes)) {
                // A probe is already the whole URL, `/v1/models` included. Appending there
                // is how the picker came to ask `/v1/models/v1/models` and call a working
                // profile unreachable.
                val jobs = batch.map { p ->
                    val f = pool.submit {
                        out[p.name] = probeOneProfile(p, local)
                    }
                    // The budget covers every key attempt and its possible root fallback:
                    // a slow own→active chain must not time out after a completed refusal.
                    val rootKeyPresent = ProfilesAsk.rootKeyEnc(
                        local, HostProfiles.rootBase(p.url),
                    ).isNotBlank()
                    f to ProfilesAsk.probeBudgetMs(p, rootKeyPresent)
                }
                for ((f, budget) in jobs) {
                    try { f.get(budget, TimeUnit.MILLISECONDS) }
                    catch (_: Throwable) { /* the name stays absent = unavailable */ }
                }
            }
        } finally { pool.shutdownNow() }
        return out
    }

    /**
     * One profile's whole probe: try its own saved key first, then the active connection's
     * key if the own key was refused (the own→active trial chain). A route-absent 404 asks
     * the host root with the **root profile's** saved key — never with the active key when
     * the active connection is a named profile — and computes that root URL from the host
     * base, never by appending `/v1/models` to the profile URL. The winning key's stored
     * form rides on the verdict so [ProfilesAsk.settle] can persist the key that proved it.
     */
    private fun probeOneProfile(
        p: ProfilesAsk.Probe,
        local: List<Profiles.Profile>,
    ): ProfilesAsk.Probed {
        val t0 = System.currentTimeMillis()
        val final = ProfilesAsk.runProbeFor(
            p, local,
            resolve = { enc -> GatewayKey.resolve(enc) { SecureStore.decrypt(it) } },
            probeOnce = { probe, url, key -> probeOnce(probe.profileId, url, key) },
        )
        VoxLog.d(ProfilesAsk.probeLine(final, System.currentTimeMillis() - t0))
        return final
    }

    /**
     * One probe at a full URL: the status, and the body only when it is not a 200. The body
     * is what tells a missing profile (`Unknown or unconfigured profile`) apart from a
     * missing route, so a 404 is read, not just counted. A blank key sends no Authorization
     * header (never `Bearer ` with an empty credential).
     */
    private fun probeOnce(profileId: String, url: String, key: String): Pair<Int, String> = try {
        // Each candidate probe presents that candidate's own certificate for this origin,
        // never the active profile's, and closes its connection after the probe.
        val c = gateway(url, profileId)
        try {
            c.requestMethod = "GET"
            c.connectTimeout = ProfilesAsk.PROBE_TIMEOUT_MS
            c.readTimeout = ProfilesAsk.PROBE_TIMEOUT_MS
            c.useCaches = false
            if (key.isNotEmpty()) c.setRequestProperty("Authorization", "Bearer $key")
            val code = c.responseCode
            // A 200 here is the same proof the connect probe uses: this profile exists.
            if (code == 200) ProfileReach.clearedByModels(url)
            val body = if (code == 200) "" else runCatching {
                (c.errorStream ?: c.inputStream).use { it.readBytes().toString(Charsets.UTF_8) }
            }.getOrDefault("").take(ProfilesAsk.PROBE_BODY_MAX)
            code to body
        } finally { c.disconnect() }
    } catch (_: Throwable) { -1 to "" }

    private fun toast(msg: String) = Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
}
