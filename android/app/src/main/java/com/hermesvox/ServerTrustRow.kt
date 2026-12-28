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
            else -> Toast.makeText(activity, "The screen was reloaded — choose the file again", Toast.LENGTH_LONG).show()
        }
    }

    fun pick(then: (Uri) -> Unit) {
        pending = then
        // Any type: a .crt or .pem has no MIME type Android providers agree on.
        try { launcher.launch(arrayOf("*/*")) } catch (_: ActivityNotFoundException) {
            pending = null
            Toast.makeText(activity, "No file picker on this phone — use Fetch instead", Toast.LENGTH_LONG).show()
        }
    }
}

/**
 * Binds `server_certificate.xml` to the address field it belongs to ([ServerTrust], #629).
 *
 * An approval is its own explicit act on one origin, made in a dialog that names the origin and
 * the fingerprint, so it is stored when it is given and not when a surrounding form is saved.
 * It is filed under that origin: editing the address shows the new origin's own state and never
 * carries an approval across.
 */
class ServerTrustRow(
    private val activity: AppCompatActivity,
    root: View,
    private val address: EditText,
    private val prefs: SharedPreferences,
    private val picker: CertificateFilePicker,
    private val onChanged: () -> Unit = {},
) {
    private val value = root.findViewById<TextView>(R.id.server_cert_val)
    private val fetchButton = root.findViewById<Button>(R.id.server_cert_fetch)
    private val clearButton = root.findViewById<Button>(R.id.server_cert_clear)

    init {
        root.findViewById<Button>(R.id.server_cert_file).setOnClickListener { chooseFile() }
        fetchButton.setOnClickListener { fetch() }
        clearButton.setOnClickListener {
            origin()?.let { ServerTrust.save(prefs, it, emptyList()) }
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

    fun refresh() {
        val origin = origin()
        val stored = origin?.let { ServerTrust.stored(prefs, it) }
        clearButton.visibility = if (stored == null) View.GONE else View.VISIBLE
        value.text = if (origin == null || stored == null) "System certificates (default)" else {
            val certs = ServerTrust.certificates(prefs, origin)
            val what = if (certs.isEmpty()) "Only the certificate you trusted" else "Only ${ServerTrust.summary(certs)}"
            what + (ServerTrust.failureFor(origin)?.let { " — ${it.label}" }.orEmpty())
        }
    }

    private fun changed() { refresh(); onChanged() }

    private fun target(): MtlsConfig.Origin? = origin().also {
        if (it == null) toast("Enter a valid https:// address first")
    }

    fun chooseFile() {
        val origin = target() ?: return
        picker.pick { uri ->
            thread {
                val result = runCatching {
                    activity.contentResolver.openInputStream(uri)?.use { ServerTrust.parse(it) }
                        ?: throw java.io.IOException("That file could not be opened")
                }
                onUi {
                    result.fold({ approve(origin, it) }, { toast(it.message ?: "That file could not be read") })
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
                when {
                    result.isFailure -> toast("Could not read a certificate from ${origin.key}: " +
                        "${result.exceptionOrNull()?.message ?: "no answer"}")
                    chain.size == 1 -> approve(origin, chain, fetched = true)
                    chain.isEmpty() -> toast("${origin.key} sent no certificate")
                    else -> chooseFrom(origin, chain)
                }
            }
        }
    }

    private fun chooseFrom(origin: MtlsConfig.Origin, chain: List<X509Certificate>) {
        val items = chain.map {
            (if (ServerTrust.isCa(it)) "Its authority (survives renewal)\n" else "This server certificate only\n") +
                ServerTrust.summary(listOf(it))
        }
        AlertDialog.Builder(activity)
            .setTitle("What to trust for ${origin.key}")
            .setItems(items.toTypedArray()) { _, i -> approve(origin, listOf(chain[i]), fetched = true) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun approve(origin: MtlsConfig.Origin, certs: List<X509Certificate>, fetched: Boolean = false) {
        if (certs.any { !ServerTrust.isCurrent(it) }) {
            toast("That certificate is expired or not valid yet")
            return
        }
        val check = if (fetched) {
            "This came over the network. Trust it only if the SHA-256 matches the one on the server."
        } else {
            "Check the SHA-256 against the original."
        }
        AlertDialog.Builder(activity)
            .setTitle("Trust this for ${origin.key}?")
            .setMessage(certs.joinToString("\n\n") { ServerTrust.details(it) } +
                "\n\n$check\n\nVox will then accept nothing else from this address.")
            .setPositiveButton("Trust") { _, _ ->
                ServerTrust.save(prefs, origin, certs)
                changed()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun onUi(block: () -> Unit) = activity.runOnUiThread {
        if (!activity.isFinishing && !activity.isDestroyed) block()
    }

    private fun toast(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()
}
