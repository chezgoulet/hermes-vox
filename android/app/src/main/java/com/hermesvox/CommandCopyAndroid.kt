package com.hermesvox

import android.content.Context

/**
 * The Android adapter for [CommandCopy]: maps each command-menu resource key to its compiled
 * string resource, resolved by the activity's current (app-locale) configuration.
 */
object CommandCopyAndroid {

    fun from(context: Context): CommandCopy = CommandCopy { key ->
        val id = when (key) {
            CommandCopy.SHEET_TITLE_KEY -> R.string.hv_cmd_sheet_title
            CommandCopy.CLOSE_KEY -> R.string.hv_cmd_close
            CommandCopy.STILL_WORKING_KEY -> R.string.hv_cmd_state_still_working
            CommandCopy.FITS_NOW_KEY -> R.string.hv_cmd_fits_now
            "hv_cmd_group_conversation" -> R.string.hv_cmd_group_conversation
            "hv_cmd_group_agent" -> R.string.hv_cmd_group_agent
            "hv_cmd_state_queued" -> R.string.hv_cmd_state_queued
            "hv_cmd_state_running" -> R.string.hv_cmd_state_running
            "hv_cmd_state_done" -> R.string.hv_cmd_state_done
            "hv_cmd_state_failed" -> R.string.hv_cmd_state_failed
            "hv_cmd_share_title" -> R.string.hv_cmd_share_title
            "hv_cmd_share_effect" -> R.string.hv_cmd_share_effect
            "hv_cmd_compress_effect" -> R.string.hv_cmd_compress_effect
            "hv_cmd_compress_cost" -> R.string.hv_cmd_compress_cost
            "hv_cmd_clear_effect" -> R.string.hv_cmd_clear_effect
            "hv_cmd_new_effect" -> R.string.hv_cmd_new_effect
            "hv_cmd_sessions_effect" -> R.string.hv_cmd_sessions_effect
            "hv_cmd_models_effect" -> R.string.hv_cmd_models_effect
            "hv_cmd_models_cost" -> R.string.hv_cmd_models_cost
            "hv_cmd_profiles_effect" -> R.string.hv_cmd_profiles_effect
            "hv_cmd_profiles_cost" -> R.string.hv_cmd_profiles_cost
            "hv_cmd_reconnect_effect" -> R.string.hv_cmd_reconnect_effect
            "hv_cmd_health_effect" -> R.string.hv_cmd_health_effect
            "hv_cmd_help_effect" -> R.string.hv_cmd_help_effect
            else -> 0
        }
        if (id != 0) context.getString(id) else key
    }
}
