package com.pocketai.pocket.vault

/**
 * Finds an app-owned vault marker even when the model adds a short narration
 * sentence before it. Markers are internal control messages; they must never
 * be rendered in chat.
 */
object VaultTriggerParser {
    private val prefixes = listOf(
        "TRIGGER_VAULT_FILL:",
        "TRIGGER_VAULT_RETRIEVE:",
        "TRIGGER_VAULT_AUTH:",
    )

    fun extract(rawResponse: String): String? =
        rawResponse.lineSequence()
            .map { it.trim() }
            .firstOrNull { line -> prefixes.any { prefix -> line.startsWith(prefix) } }
}
