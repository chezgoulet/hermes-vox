package com.hermesvox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 0.11: an upgrade forgets the removed feature's credential and grants, and keeps the owner's notes. */
class PhoneToolsRetiredTest {

    @Test fun the_token_the_grants_and_the_audit_go() {
        val stored = setOf(
            "phone_mcp_token", "phone_mcp_handshake_at", "phone_grant_contacts", "phone_setup_reply",
            "phone_audit", "phone_file_trees", "phone_tools_offered", "alpha_set_phone_tools",
        )
        assertEquals(stored, PhoneToolsRetired.obsolete(stored))
    }

    @Test fun the_owners_notes_and_every_other_setting_stay() {
        val kept = setOf(PhoneToolsRetired.KEY_NOTES, PhoneToolsRetired.KEY_RETIRED_DONE, "key", "url", "alpha_features", "alpha_set_presence")
        assertTrue(PhoneToolsRetired.obsolete(kept).isEmpty())
    }

    @Test fun nothing_of_the_feature_is_left_in_the_app() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        for (gone in listOf("READ_CONTACTS", "READ_CALENDAR", "WRITE_CALENDAR", "PACKAGE_USAGE_STATS",
            "BIND_NOTIFICATION_LISTENER_SERVICE", "PhoneApprovalReceiver"))
            assertFalse("$gone is still declared", manifest.contains(gone))
        val files = File("src/main/java/com/hermesvox").listFiles().orEmpty().map { it.name }
        assertFalse(files.any { it.startsWith("PhoneMcp") || it.startsWith("LocalActions") })
    }

    @Test fun the_disclaimer_is_on_the_first_screen_in_about_and_in_the_store_text() {
        for (layout in listOf("activity_onboarding.xml", "activity_settings.xml"))
            assertTrue(layout, File("src/main/res/layout/$layout").readText().contains("@string/hv_independent"))
        val words = "Not made by or affiliated with Nous Research."
        assertTrue(File("src/main/res/values/strings.xml").readText().contains(words))
        assertTrue(File("../../fastlane/metadata/android/en-US/full_description.txt").readText().contains(words))
    }
}
