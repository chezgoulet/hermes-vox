package com.hermesvox

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import java.security.KeyStore

/**
 * PhoneToolsRetired — what an upgrade forgets now that Phone tools is gone (0.11).
 *
 * The feature let the agent act on the phone through a small server with its own bearer token.
 * The server, its grants and its screen were removed, so an install that used it must not keep
 * the credential, the grants or the folder access that belonged to it.
 *
 * **The notes are kept.** `phone_notes` holds text the agent wrote down for the owner; it is the
 * owner's, not the feature's, and nothing here deletes it without asking.
 *
 * Idempotent: once the keys are gone every later start finds nothing to do.
 */
object PhoneToolsRetired {

    const val KEY_NOTES = "phone_notes"
    private const val TOKEN_ALIAS = "hv_phone_mcp"

    private val PREFIXES = listOf("phone_mcp_", "phone_grant_", "phone_setup_")
    private val KEYS = setOf("phone_audit", "phone_file_trees", "phone_tools_offered", "alpha_set_phone_tools")

    /** The stored keys to forget, from everything this install has stored. */
    fun obsolete(stored: Set<String>): Set<String> =
        stored.filterTo(sortedSetOf()) { k -> k in KEYS || PREFIXES.any { k.startsWith(it) } }

    fun clean(context: Context, prefs: SharedPreferences) {
        val gone = obsolete(prefs.all.keys)
        if (gone.isEmpty()) return
        // Outside access first and the keys last, so a failure part-way is retried next start.
        try {
            for (p in context.contentResolver.persistedUriPermissions) {
                val flags = (if (p.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                    (if (p.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
                context.contentResolver.releasePersistableUriPermission(p.uri, flags)
            }
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(TOKEN_ALIAS)
        } catch (t: Throwable) {
            VoxLog.w("event=phone-tools-retired access-failed reason=${t.javaClass.simpleName}")
        }
        prefs.edit().apply { gone.forEach { remove(it) } }.apply()
        VoxLog.d("event=phone-tools-retired keys=${gone.size} notesKept=${prefs.contains(KEY_NOTES)}")
    }
}
