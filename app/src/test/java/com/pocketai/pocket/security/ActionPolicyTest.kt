package com.pocketai.pocket.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionPolicyTest {

    @Test
    fun `extracts first action line from multi-line response`() {
        val response = "Sure, opening that now.\nACTION: OPEN_APP YouTube\nThanks!"
        assertEquals("ACTION: OPEN_APP YouTube", ActionPolicy.extractActionLine(response))
    }

    @Test
    fun `ignores vault trigger because it is handled by the vault flow`() {
        assertNull(ActionPolicy.extractActionLine("ACTION: VAULT_TRIGGER"))
    }

    @Test
    fun `risky actions require confirmation`() {
        listOf(
            "ACTION: CALL 5551234567",
            "ACTION: SMS 5551234567 | hello",
            "ACTION: OPEN_URL https://example.com",
            "ACTION: CLICK_NODE n7",
            "ACTION: CLICK_TEXT Send",
            "ACTION: CLICK_COORDS 100 200",
            "ACTION: TYPE_TEXT secret",
            "ACTION: PASTE",
            "ACTION: CALENDAR Dentist | checkup | 1000 | 2000"
        ).forEach { action ->
            assertTrue("$action should need confirmation", ActionPolicy.requiresConfirmation(action))
        }
    }

    @Test
    fun `safe actions do not require confirmation`() {
        listOf(
            "ACTION: OPEN_APP YouTube",
            "ACTION: GO_HOME",
            "ACTION: SET_ALARM 07:30",
            "ACTION: VOLUME 50",
            "ACTION: SEARCH_WEB kotlin coroutines"
        ).forEach { action ->
            assertFalse("$action should be safe", ActionPolicy.requiresConfirmation(action))
        }
    }

    @Test
    fun `parses lowercase action prefix`() {
        assertTrue(ActionPolicy.requiresConfirmation("action: call 5551234567"))
        assertEquals("Open the dialer for 5551234567.", ActionPolicy.describe("action: call 5551234567"))
    }

    @Test
    fun `describes sms with recipient and message`() {
        val description = ActionPolicy.describe("ACTION: SMS 5551234567 | running late")
        assertEquals(
            "Open the messaging app with a text to 5551234567: \"running late\".",
            description
        )
    }

    @Test
    fun `describes type text action`() {
        assertEquals(
            "Type \"hello\" into the focused field.",
            ActionPolicy.describe("ACTION: TYPE_TEXT hello")
        )
    }

    @Test
    fun `maps risky gemini functions to action lines`() {
        assertEquals(
            "ACTION: CALL 5551234567",
            ActionPolicy.actionFromFunction("make_call", mapOf("phone_number" to "5551234567"))
        )
        assertEquals(
            "ACTION: CLICK_COORDS 10 20",
            ActionPolicy.actionFromFunction("click_coords", mapOf("x" to "10", "y" to "20"))
        )
        assertEquals(
            "ACTION: CLICK_NODE n7",
            ActionPolicy.actionFromFunction("click_node", mapOf("id" to "n7"))
        )
        assertEquals(
            "Tap screen element n7.",
            ActionPolicy.describe("ACTION: CLICK_NODE n7")
        )
        assertEquals(
            "ACTION: PASTE",
            ActionPolicy.actionFromFunction("paste_text", emptyMap())
        )
        assertEquals(
            "ACTION: OPEN_URL https://www.google.com/search?q=kotlin",
            ActionPolicy.actionFromFunction("search_web", mapOf("query" to "kotlin"))
        )
    }

    @Test
    fun `leaves safe gemini functions to normal execution`() {
        assertNull(ActionPolicy.actionFromFunction("go_home", emptyMap()))
        assertNull(ActionPolicy.actionFromFunction("open_app", mapOf("app_name" to "YouTube")))
        assertNull(ActionPolicy.actionFromFunction("take_screenshot", emptyMap()))
    }
}
