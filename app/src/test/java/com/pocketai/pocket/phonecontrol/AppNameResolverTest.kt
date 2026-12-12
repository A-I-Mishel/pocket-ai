package com.pocketai.pocket.phonecontrol

import org.junit.Assert.assertEquals
import org.junit.Test

class AppNameResolverTest {

    @Test
    fun expandsAdvertisedShortcutsCaseInsensitively() {
        assertEquals("YouTube", AppNameResolver.canonical("YT"))
        assertEquals("WhatsApp", AppNameResolver.canonical(" wa "))
        assertEquals("Google Docs", AppNameResolver.canonical("docs"))
    }

    @Test
    fun leavesFullNamesAlone() {
        assertEquals("YouTube", AppNameResolver.canonical("YouTube"))
        assertEquals("com.example.app", AppNameResolver.canonical("com.example.app"))
    }
}
