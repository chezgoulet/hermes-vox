package com.hermesvox

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import com.hermesvox.core.JArr
import com.hermesvox.core.JObj
import com.hermesvox.core.JStr
import com.hermesvox.core.Json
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
 * The access cleanup is retried until it succeeds: keys are removed only after the persisted
 * folder grants and the token have been released, and a done marker is written last. A fresh
 * install has nothing to release and records the marker once.
 */
object PhoneToolsRetired {

    const val KEY_NOTES = "phone_notes"
    const val KEY_RETIRED_DONE = "phone_tools_retired_done"
    private const val TOKEN_ALIAS = "hv_phone_mcp"
    private const val KEY_TREES = "phone_file_trees"

    private val PREFIXES = listOf("phone_mcp_", "phone_grant_", "phone_setup_")
    private val KEYS = setOf("phone_audit", KEY_TREES, "phone_tools_offered", "alpha_set_phone_tools")

    /** The stored keys to forget, from everything this install has stored. */
    fun obsolete(stored: Set<String>): Set<String> =
        stored.filterTo(sortedSetOf()) { k -> k in KEYS || PREFIXES.any { k.startsWith(it) } }

    fun clean(context: Context, prefs: SharedPreferences) {
        if (prefs.getBoolean(KEY_RETIRED_DONE, false)) return
        val gone = obsolete(prefs.all.keys)
        val uris = treeUris(prefs)
        var ok = true

        // Outside access first and the keys last, so a failure part-way is retried next start.
        // Scope this to the folders Phone tools stored, never every persisted grant the app has.
        for (uri in uris) {
            val permission = context.contentResolver.persistedUriPermissions
                .firstOrNull { it.uri == uri } ?: continue
            val flags = (if (permission.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                (if (permission.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
            try {
                context.contentResolver.releasePersistableUriPermission(uri, flags)
            } catch (t: Throwable) {
                ok = false
                VoxLog.w("event=phone-tools-retired release-failed uri=$uri reason=${t.javaClass.simpleName}")
            }
        }
        if (ok) {
            try {
                val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                if (keyStore.containsAlias(TOKEN_ALIAS)) keyStore.deleteEntry(TOKEN_ALIAS)
            } catch (t: Throwable) {
                ok = false
                VoxLog.w("event=phone-tools-retired token-failed reason=${t.javaClass.simpleName}")
            }
        }
        if (!ok) {
            VoxLog.w("event=phone-tools-retired retry-next-start keys=${gone.size} uris=${uris.size}")
            return
        }

        prefs.edit().apply {
            gone.forEach { remove(it) }
            putBoolean(KEY_RETIRED_DONE, true)
        }.apply()
        VoxLog.d("event=phone-tools-retired keys=${gone.size} notesKept=${prefs.contains(KEY_NOTES)}")
    }

    /** The URIs Phone tools remembered in `phone_file_trees` (a JSON array of objects). */
    private fun treeUris(prefs: SharedPreferences): List<Uri> {
        val stored = prefs.getString(KEY_TREES, null) ?: return emptyList()
        val root = runCatching { Json.parse(stored) }.getOrNull() as? JArr ?: return emptyList()
        return root.items.mapNotNull { item ->
            val obj = item as? JObj ?: return@mapNotNull null
            val raw = (obj["uri"] as? JStr)?.value?.trim().orEmpty()
            if (raw.isEmpty()) null else runCatching { Uri.parse(raw) }.getOrNull()
        }
    }
}
