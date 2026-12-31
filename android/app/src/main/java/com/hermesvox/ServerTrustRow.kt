package com.hermesvox

import android.content.ActivityNotFoundException
import android.content.SharedPreferences
import android.net.Uri
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.hermesvox.core.MtlsConfig
import com.hermesvox.core.ServerTrust
import java.security.cert.X509Certificate
import kotlin.concurrent.thread

/**
 * The system file picker, for a certificate file. Android requires the registration before the
 * activity starts, so an activity holds one of these as a field.
 */
class CertificateFilePicker(private val activity: AppCompatActivity) {
    private var pending: ((Uri) -> Unit)? = null
    private val launcher = activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val then = pending
        pending = null
        when {
            uri == null -> Unit
            then != null -> then(uri)
            // Android rebuilt the activity behind the picker: nobody is left to say which
            // address the file was for, and guessing would trust it for the wrong one.
            else -> Toast.makeText(activity, activity.getString(R.string.hv_server_cert_reloaded), Toast.LENGTH_LONG).show()
        }
    }

    fun pick(then: (Uri) -> Unit) {
        pending = then
        // Any type: a .crt or .pem has no MIME type Android providers agree on.
        try { launcher.launch(arrayOf("*/*")) } catch (_: ActivityNotFoundException) {
            pending = null
            Toast.makeText(activity, activity.getString(R.string.hv_server_cert_no_picker), Toast.LENGTH_LONG).show()
        }
    }
}

/**
 * Binds `server_certificate.xml` to the address field it belongs to ([ServerTrust], #629).
 *
 * An approval is its own explicit act on one origin, made in a dialog that names the origin and
 * the fingerprint. It is filed under that origin: editing the address shows the new origin's
 * own state and never carries an approval across, and the surrounding save clears the old
 * origin's approval too ([ServerTrust.clearOnAddressEdit]).
 */
class ServerTrustRow(
    private val activity: AppCompatActivity,
    root: View,
    private val address: EditText,
    private val prefs: SharedPreferences,
    private val picker: CertificateFilePicker,
    private val deferWrites: Boolean = false,
    private val onChanged: () -> Unit = {},
) {
    private val value = root.findViewById<TextView>(R.id.server_cert_val)
    private val fetchButton = root.findViewById<Button>(R.id.server_cert_fetch)
    private val clearButton = root.findViewById<Button>(R.id.server_cert_clear)
    private val initialOrigin: MtlsConfig.Origin? = MtlsConfig.originOf(address.text.toString())
    private var approvedFor: MtlsConfig.Origin? = null
    private data class Pending(val origin: MtlsConfig.Origin, val certs: List<X509Certificate>)
    private var pending: Pending? = null

    /** The origin the user explicitly approved (or cleared) during this edit, if any. */
    fun approvedOrigin(): MtlsConfig.Origin? = approvedFor

    init {
        root.findViewById<Button>(R.id.server_cert_file).setOnClickListener { chooseFile() }
        fetchButton.setOnClickListener { fetch() }
        clearButton.setOnClickListener {
            origin()?.let { write(it, emptyList()) }
            changed()
        }
        address.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = refresh()
        })
        refresh()
    }

    private fun origin(): MtlsConfig.Origin? = MtlsConfig.originOf(address.text.toString())

    private fun storedFor(origin: MtlsConfig.Origin): String? {
        val p = pending
        if (p != null && p.origin == origin) {
            return if (p.certs.isEmpty()) null else ServerTrust.encode(p.certs)
        }
        return ServerTrust.stored(prefs, origin)
    }

    private fun certsFor(origin: MtlsConfig.Origin): List<X509Certificate> {
        val p = pending
        if (p != null && p.origin == origin) return p.certs
        return ServerTrust.certificates(prefs, origin)
    }

    private fun write(origin: MtlsConfig.Origin, certs: List<X509Certificate>) {
        if (deferWrites) pending = Pending(origin, certs) else ServerTrust.save(prefs, origin, certs)
        approvedFor = origin
    }

    /** For a dialog host: apply a deferred Trust or Clear only when the dialog is Saved. */
    fun commit() {
        val p = pending ?: return
        pending = null
        ServerTrust.save(prefs, p.origin, p.certs)
    }

    private fun reasonLabel(reason: ServerTrust.Reason): String = activity.getString(
        when (reason) {
            ServerTrust.Reason.NOT_TRUSTED -> R.string.hv_server_cert_reason_mismatch
            ServerTrust.Reason.EXPIRED -> R.string.hv_server_cert_reason_expired
            ServerTrust.Reason.CANNOT_CHECK -> R.string.hv_server_cert_reason_cannot_check
            ServerTrust.Reason.STORE_UNREADABLE -> R.string.hv_server_cert_reason_unreadable
            ServerTrust.Reason.ORIGIN_MISMATCH -> R.string.hv_server_cert_reason_origin
        },
    )

    private fun summary(certs: List<X509Certificate>): String {
        val first = certs.firstOrNull() ?: return ""
        val name = ServerTrust.subject(first)
        val expires = MtlsConfig.dateOf(first.notAfter)
        return if (certs.size > 1) {
            activity.getString(R.string.hv_server_cert_summary_more, name, certs.size - 1, expires)
        } else {
            activity.getString(R.string.hv_server_cert_summary, name, expires)
        }
    }

    private fun details(cert: X509Certificate): String = buildString {
        append(activity.getString(
            if (ServerTrust.isCa(cert)) R.string.hv_server_cert_detail_ca
            else R.string.hv_server_cert_detail_pin,
        ))
        append("\n").append(activity.getString(R.string.hv_server_cert_detail_subject, ServerTrust.subject(cert)))
        append("\n").append(activity.getString(R.string.hv_server_cert_detail_issuer, ServerTrust.issuer(cert)))
        val names = ServerTrust.names(cert)
        if (names.isNotEmpty()) {
            append("\n").append(activity.getString(R.string.hv_server_cert_detail_names, names.joinToString(", ")))
        }
        append("\n").append(activity.getString(R.string.hv_server_cert_detail_expires, MtlsConfig.dateOf(cert.notAfter)))
        append("\n").append(activity.getString(R.string.hv_server_cert_detail_sha, ServerTrust.fingerprint(cert)))
    }

    fun refresh() {
        val origin = origin()
        val stored = origin?.let { storedFor(it) }
        val initialHad = initialOrigin?.let { storedFor(it) } != null
        val changedAddress = origin != initialOrigin && origin != null
        val explicitlyApproved = origin != null && approvedFor == origin
        val stale = changedAddress && !explicitlyApproved && (initialHad || stored != null)
        clearButton.visibility = if (stored == null || stale) View.GONE else View.VISIBLE
        value.text = when {
            origin == null -> activity.getString(R.string.hv_ui_server_certificate_system)
            stale -> activity.getString(R.string.hv_server_cert_changed)
            stored == null -> activity.getString(R.string.hv_ui_server_certificate_system)
            else -> {
                val certs = certsFor(origin)
                val what = if (certs.isEmpty()) activity.getString(R.string.hv_server_cert_trusted_only)
                    else activity.getString(R.string.hv_server_cert_trusted_summary, summary(certs))
                what + (ServerTrust.failureFor(origin)?.let {
                    activity.getString(R.string.hv_server_cert_refusal_suffix, reasonLabel(it))
                } ?: "")
            }
        }
    }

    private fun changed() { refresh(); onChanged() }

    private fun target(): MtlsConfig.Origin? = origin().also {
        if (it == null) toast(activity.getString(R.string.hv_server_cert_enter_https))
    }

    fun chooseFile() {
        val origin = target() ?: return
        picker.pick { uri ->
            thread {
                val result = runCatching {
                    activity.contentResolver.openInputStream(uri)?.use { ServerTrust.parse(it) }
                        ?: throw java.io.IOException(activity.getString(R.string.hv_server_cert_file_open_failed))
                }
                onUi {
                    result.fold(
                        { approve(origin, it) },
                        { toast(it.message ?: activity.getString(R.string.hv_server_cert_file_bad)) },
                    )
                }
            }
        }
    }

    /** Ask the server for its certificates and let the owner pick what to trust. */
    fun fetch() {
        val origin = target() ?: return
        fetchButton.isEnabled = false
        thread {
            val result = runCatching { ServerTrust.fetch(origin) }
            onUi {
                fetchButton.isEnabled = true
                val chain = result.getOrNull().orEmpty()
                val error = result.exceptionOrNull()
                when {
                    error != null -> toast(activity.getString(
                        R.string.hv_server_cert_fetch_failed,
                        origin.key,
                        error.message ?: activity.getString(R.string.hv_server_cert_no_answer),
                    ))
                    chain.size == 1 -> approve(origin, chain, fetched = true)
                    chain.isEmpty() -> toast(activity.getString(R.string.hv_server_cert_none_sent, origin.key))
                    else -> chooseFrom(origin, chain)
                }
            }
        }
    }

    private fun chooseFrom(origin: MtlsConfig.Origin, chain: List<X509Certificate>) {
        val items = chain.map {
            val kind = activity.getString(
                if (ServerTrust.isCa(it)) R.string.hv_server_cert_choose_ca else R.string.hv_server_cert_choose_leaf,
            )
            kind + "\n" + summary(listOf(it))
        }
        AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.hv_server_cert_pick_title, origin.key))
            .setItems(items.toTypedArray()) { _, i -> approve(origin, listOf(chain[i]), fetched = true) }
            .setNegativeButton(R.string.hv_cancel, null)
            .show()
    }

    private fun approve(origin: MtlsConfig.Origin, certs: List<X509Certificate>, fetched: Boolean = false) {
        if (certs.any { !ServerTrust.isCurrent(it) }) {
            toast(activity.getString(R.string.hv_server_cert_expired_toast))
            return
        }
        val check = activity.getString(
            if (fetched) R.string.hv_server_cert_check_network else R.string.hv_server_cert_check_file,
        )
        val message = certs.joinToString("\n\n") { details(it) } + "\n\n" + check + "\n\n" +
            activity.getString(R.string.hv_server_cert_approve_footer)
        AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.hv_server_cert_approve_title, origin.key))
            .setMessage(message)
            .setPositiveButton(R.string.hv_ui_trust) { _, _ ->
                write(origin, certs)
                changed()
            }
            .setNegativeButton(R.string.hv_cancel, null)
            .show()
    }

    private fun onUi(block: () -> Unit) = activity.runOnUiThread {
        if (!activity.isFinishing && !activity.isDestroyed) block()
    }

    private fun toast(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()
}
