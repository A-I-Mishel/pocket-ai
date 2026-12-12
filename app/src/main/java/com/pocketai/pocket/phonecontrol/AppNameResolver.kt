package com.pocketai.pocket.phonecontrol

/**
 * Expands the short app names advertised to the model ("YT", "WA", ...) into
 * labels that Android's package manager can resolve.
 */
object AppNameResolver {
    private val shortcuts = mapOf(
        "insta" to "Instagram",
        "yt" to "YouTube",
        "wa" to "WhatsApp",
        "tg" to "Telegram",
        "fb" to "Facebook",
        "snap" to "Snapchat",
        "maps" to "Google Maps",
        "docs" to "Google Docs",
        "sheets" to "Google Sheets",
    )

    fun canonical(appName: String): String {
        val trimmed = appName.trim()
        return shortcuts[trimmed.lowercase()] ?: trimmed
    }
}
