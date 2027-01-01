package com.hermesvox

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.hermesvox.core.HermesSession
import kotlin.concurrent.thread
import kotlin.math.roundToInt

// ---------------------------------------------------------------------------
// #222/D16: there is one normal operation — a hands-free open line (the
// walkie-talkie/PTT path was stripped in C2, 0.4.0). Presence is a layer on it,
// not a second mode, so first run describes the layer in one line instead of
// asking the user to choose between two. #230/#403: that line is the hardware
// check's (HardwareCheck.firstRunLine) — Presence is alpha and off at first run,
// and when the phone falls short the line says why and where to turn it on.
// ---------------------------------------------------------------------------

/** #230: first run names the three things being set up, by the names Settings uses. */
const val FIRST_RUN_THREE_THINGS =
    "· The connection — your Hermes gateway, where the agent's mind, memory and tools live " +
        "(Settings → Entity & Connection).\n" +
        "· The voice — on-device models that hear you and speak; your words do not leave the " +
        "phone to be transcribed (Settings → Voice models).\n" +
        "· The being — the shape on screen that listens, thinks and speaks with the agent " +
        "(Settings → Being)."

/**
 * OnboardingActivity — first-run connection flow. The user enters the entity
 * endpoint + API key (secret, entered in-app, never committed) and hits
 * "Connect & verify": we make a REAL probe (Ping -> GET /v1/models) so a bad
 * URL/key is caught up front, never faked.
 *
 * The entity scope (optional, X-Hermes-Session-Key) is asked here too, because
 * first run is where a person is already deciding what this install is: on a
 * gateway shared by several people, that value is the only thing that keeps
 * their memories apart (see SessionScope). Blank is a valid answer and stays the
 * gateway's per-transcript default.
 *
 * #120-A: a true first run opens on a short "how this works" step (what the
 * being is, Presence as a layer, mic vs PTT) before the connection form, and
 * "Skip" now explains what it skips instead of proceeding silently.
 */
class OnboardingActivity : AppCompatActivity() {
    private val prefs by lazy { getSharedPreferences("hv", Context.MODE_PRIVATE) }
    private lateinit var url: EditText
    private lateinit var key: EditText
    private lateinit var model: EditText
    private lateinit var scope: EditText
    private val certificatePicker = CertificateFilePicker(this)
    private lateinit var serverTrust: ServerTrustRow

    override fun onCreate(savedInstanceState: Bundle?) {
        val pre = getSharedPreferences("hv", Context.MODE_PRIVATE)
        if (pre.getString("theme", "system")!! == "dark") androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_onboarding)
        // #130: the presence yields space when the text is large or the window is
        // short, so the button below the prose stays a short scroll away. The copy
        // and the action never shrink — only the decoration does.
        applyAvatarSize()

        url = findViewById(R.id.url)
        key = findViewById(R.id.key)
        model = findViewById(R.id.model)
        scope = findViewById(R.id.scope)
        // T7: the entity's name is the host's, not a text field. It is shown here and
        // adopted from the probe; the request route (`model`) stays its own value.
        showEntityName(storedEntityName())
        url.setText(prefs.getString("url", ""))
        key.setText(SecureStore.decrypt(prefs.getString("key", "").orEmpty()).orEmpty())
        // Re-entering onboarding on an existing install shows what is declared
        // (blank when nothing is), so the field is never a surprising blank.
        scope.setText(prefs.getString(SessionScope.PREF, "").orEmpty())
        serverTrust = ServerTrustRow(this, findViewById(R.id.server_cert_block), url, prefs, certificatePicker)

        // #120-A: returning users (endpoint already stored) go straight to the
        // connection form; a true first run sees the explainer step first.
        val firstRun = prefs.getString("url", "").orEmpty().isBlank()
        findViewById<android.view.View>(R.id.ob_step_how).visibility =
            if (firstRun) android.view.View.VISIBLE else android.view.View.GONE
        findViewById<android.view.View>(R.id.ob_step_connect).visibility =
            if (firstRun) android.view.View.GONE else android.view.View.VISIBLE
        // #230: the connection, the voice and the being, named once.
        findViewById<TextView>(R.id.ob_three_line).text = getString(R.string.hv_onboard_three_things)
        // #222/D16 + #403: one line about the layer, never a choice between two modes —
        // and the hardware check's verdict folded in. It advises; nothing is enabled here.
        findViewById<TextView>(R.id.ob_presence_line).text =
            HardwareCheck.firstRunLine(HardwareCheck.store(prefs), AppLocale.current(this, prefs))

        findViewById<Button>(R.id.ob_got_it).setOnClickListener { showConnectStep() }
        findViewById<Button>(R.id.connect).setOnClickListener { connectAndVerify() }
        // #120-A: Skip is no longer a silent dead end — both Skip affordances
        // (explainer step + form) explain what they skip first.
        val skipAction = android.view.View.OnClickListener { confirmSkip() }
        findViewById<TextView>(R.id.skip).setOnClickListener(skipAction)
        findViewById<TextView>(R.id.ob_skip_how)?.setOnClickListener(skipAction)
    }

    /** #120-A: reveal the connection form (the explainer step is done). */
    private fun showConnectStep() {
        findViewById<android.view.View>(R.id.ob_step_how).visibility = android.view.View.GONE
        findViewById<android.view.View>(R.id.ob_step_connect).visibility = android.view.View.VISIBLE
        // #130: a fresh step starts at its top. If the explainer had to be scrolled to
        // reach its button, the form would otherwise open at the same offset with its
        // first field above the fold — ScrollView only re-clamps when the new content
        // fits, so the old offset survives a form that is still taller than the window.
        findViewById<android.widget.ScrollView>(R.id.ob_scroll).scrollTo(0, 0)
    }

    /**
     * #130: size the presence for this device. The column scrolls, so this is not
     * about reachability — it is about how far a first-time user has to scroll to
     * the one button that moves them forward, at a text scale where the prose can
     * easily be a full screen taller than the window.
     *
     * At the declared size the layout is left strictly alone, so "the default
     * screen is unchanged" is exactly true rather than approximately true (the
     * declaration itself is pinned to AVATAR_FULL_DP by OnboardingLayoutTest).
     */
    private fun applyAvatarSize() {
        findViewById<AvatarView>(R.id.ob_avatar).apply {
            setPortalShape(-1f)   // the being greets you through a portal
            applyLookPrefs(getSharedPreferences("hv", MODE_PRIVATE))   // as the avatar it will be
            // #275: on the light theme, as ink on the page rather than light in a black hole.
            val night = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
            setLightSurface(night != android.content.res.Configuration.UI_MODE_NIGHT_YES,
                androidx.core.content.ContextCompat.getColor(context, R.color.hv_bg))
        }
        val cfg = resources.configuration
        val dp = OnboardingLayout.avatarSizeDp(cfg.fontScale, cfg.screenHeightDp)
        if (dp == OnboardingLayout.AVATAR_FULL_DP) return
        val px = (dp * resources.displayMetrics.density).roundToInt()
        val avatar = findViewById<android.view.View>(R.id.ob_avatar)
        val lp = avatar.layoutParams
        lp.width = px
        lp.height = px
        avatar.layoutParams = lp
    }

    /** #120-A: tell the user what Skip actually skips before doing it. */
    private fun confirmSkip() {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.hv_onboard_skip_title)
            .setMessage(R.string.hv_onboard_skip_msg)
            .setPositiveButton(R.string.hv_onboard_skip_yes) { _, _ ->
                prefs.edit().putBoolean(FirstRunRoute.PREF_SKIPPED, true).apply()
                goMain()
            }
            .setNegativeButton(R.string.hv_onboard_skip_keep, null)
            .show()
    }

    private fun connectAndVerify() {
        val u = url.text.toString().trim()
        val k = key.text.toString().trim()
        // The field is the entity's name (the host's to give), not the request route.
        // `model` is read separately so a host-named entity can never become the route.
        val route = modelRoute()
        val fallback = storedEntityName()
        val sc = scope.text.toString()
        if (u.isBlank() || k.isBlank()) { Toast.makeText(this, R.string.hv_onboard_enter_endpoint_key, Toast.LENGTH_SHORT).show(); return }
        // M4 (0.9.1 review): plain HTTP is only trusted while the tailnet is up. Refuse
        // before the probe, so a key is never sent over a hostile network's answer.
        com.hermesvox.core.CleartextPolicy.refusal(u, Tailnet.address() != null)?.let {
            Toast.makeText(this, it, Toast.LENGTH_LONG).show(); return
        }
        // Checked BEFORE the probe: a scope the gateway would reject (or one that
        // would have to be silently rewritten) must not be discovered mid-call —
        // and it must never be stored as a different identity than typed.
        val scopeIssue = SessionScope.validationError(sc)
        if (scopeIssue != null) { Toast.makeText(this, scopeIssue, Toast.LENGTH_LONG).show(); return }
        // #629: editing the address clears its server-certificate approval (and the new
        // origin's old approval unless it was approved again in this edit) on the success
        // path, before saving the new URL. A failed probe must not destroy the saved gateway's
        // approval, but the stale approval for the replacement origin must not carry the probe.
        val initialOrigin = com.hermesvox.core.MtlsConfig.originOf(prefs.getString("url", "").orEmpty())
        val finalOrigin = com.hermesvox.core.MtlsConfig.originOf(u)
        val approvedFor = serverTrust.approvedOrigin()
        val pendingClear = (com.hermesvox.core.ServerTrust.addressEdit(initialOrigin, approvedFor, finalOrigin)
            as? com.hermesvox.core.ServerTrust.AddressEdit.Clear)?.origins.orEmpty()
        val btn = findViewById<Button>(R.id.connect); btn.isEnabled = false; btn.text = getString(R.string.hv_onboard_verifying)
        val probeGeneration = com.hermesvox.core.MtlsConfig.generation()
        val probeProfileId = Profiles.activeId { prefs.getString(it, "").orEmpty() }
        thread {
            val session = HermesSession(u, k, route, probeProfileId, probeGeneration)
            var certificateProblem: String? = null
            val probe = com.hermesvox.core.ServerTrust.withSuppressed(pendingClear) {
                try {
                    HostEntity.answer(200, session.ping())
                } catch (e: Throwable) {
                    certificateProblem = com.hermesvox.core.ServerTrust.explain(e)
                    HostEntity.Answer.Refused(-1, e.message.orEmpty())
                }
            }
            runOnUiThread {
                btn.isEnabled = true; btn.text = getString(R.string.hv_connect_verify)
                if (probe is HostEntity.Answer.Refused) {
                    // Nothing is saved on a failed probe, exactly as before.
                    serverTrust.refresh()
                    certificateProblem?.let { offerServerCertificate(it); return@runOnUiThread }
                    Toast.makeText(this, R.string.hv_onboard_unreachable, Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                com.hermesvox.core.ServerTrust.clearOnAddressEdit(prefs, initialOrigin, approvedFor, finalOrigin)
                val name = HostEntity.name(probe, fallback).orEmpty()
                // L6: a refused encryption is said, never silent (SecureStore.seal).
                val sealed = SecureStore.seal(k)
                if (sealed.degraded) Toast.makeText(this, SecureStore.DEGRADED_LINE, Toast.LENGTH_LONG).show()
                val edit = prefs.edit().putString("url", u).putString("key", sealed.stored)
                    .putString(SessionScope.PREF, SessionScope.normalize(sc))
                // Only the host's own name is adopted. A 200 with no id keeps the
                // fallback that is already displayed and stored; nothing is invented.
                if (probe is HostEntity.Answer.Named) edit.putString(Profiles.K_AGENT, name)
                edit.apply()
                showEntityName(name)
                Toast.makeText(
                    this,
                    if (probe is HostEntity.Answer.Named) getString(R.string.hv_onboard_connected, name) else HostEntity.FALLBACK_LINE,
                    Toast.LENGTH_LONG,
                ).show()
                // #285: the first moment an agent exists to ask — offer it the app's own
                // description once, then go on whatever the answer was.
                AppSkillInstall.offerOnce(this, prefs, session, versionName()) { goMain() }
            }
        }
    }

    /** #629: the server answered, but its certificate is not one this phone accepts. "Check URL +
     *  key" would be wrong advice, and the way out is on this form. */
    private fun offerServerCertificate(problem: String) {
        if (isFinishing || isDestroyed) return
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.hv_server_cert_not_accepted_title)
            .setMessage(problem)
            .setPositiveButton(R.string.hv_server_cert_fetch_it) { _, _ -> serverTrust.fetch() }
            .setNeutralButton(R.string.hv_ui_choose_file) { _, _ -> serverTrust.chooseFile() }
            .setNegativeButton(R.string.hv_cancel, null)
            .show()
    }

    /** The host's name when a verify has adopted one; the old `model` value only while it has not. */
    private fun storedEntityName(): String =
        prefs.getString(Profiles.K_AGENT, "").orEmpty().ifBlank {
            prefs.getString("model", "hermes-agent").orEmpty().ifBlank { "hermes-agent" }
        }

    /** The route sent on every request. Never the entity-name field's contents. */
    private fun modelRoute(): String =
        prefs.getString("model", "hermes-agent").orEmpty().ifBlank { "hermes-agent" }

    /** T7: show the name, do not offer it as text. Read-only, still visible. */
    private fun showEntityName(name: String) {
        model.setText(name)
        model.isFocusable = false
        model.isClickable = false
        model.isCursorVisible = false
        model.keyListener = null
    }

    private fun versionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    } catch (_: Throwable) { "" }

    private fun goMain() {
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }
}
