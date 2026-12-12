package com.pocketai.pocket.security

/**
 * An action that the AI wants to run but that must be explicitly confirmed
 * by the user before it is executed.
 */
data class PendingAction(
    val actionLine: String,
    val description: String
)

/**
 * Central policy for phone actions.
 *
 * The AI may return an `ACTION:` line, but it must never execute a risky
 * action directly. Risky actions are surfaced to the UI as a [PendingAction]
 * and only run after the user confirms them.
 */
object ActionPolicy {

    /**
     * Actions that always require explicit user confirmation.
     * These can change device state, contact people, send data, or interact
     * with whatever app happens to be on screen.
     */
    private val confirmationRequiredActions = setOf(
        "CALL",
        "SMS",
        "OPEN_URL",
        "CLICK_NODE",
        "CLICK_TEXT",
        "CLICK_COORDS",
        "TYPE_TEXT",
        "PASTE",
        "CALENDAR"
    )

    /** Returns the first real ACTION line in a response, if any. */
    fun extractActionLine(text: String): String? =
        text.lineSequence()
            .map { it.trim() }
            .firstOrNull { line ->
                line.startsWith("ACTION:", ignoreCase = true) &&
                    actionName(line) != "VAULT_TRIGGER"
            }

    /** Returns the uppercase action verb, e.g. "CLICK_TEXT". */
    fun actionName(actionLine: String): String =
        stripPrefix(actionLine)
            .substringBefore(" ")
            .uppercase()

    fun requiresConfirmation(actionLine: String): Boolean =
        actionName(actionLine) in confirmationRequiredActions

    /** Human-readable description shown in the confirmation dialog. */
    fun describe(actionLine: String): String {
        val payload = payload(actionLine)
        return when (actionName(actionLine)) {
            "CALL" -> "Open the dialer for ${payload.ifBlank { "the requested number" }}."
            "SMS" -> {
                val parts = payload.split("|", limit = 2)
                val number = parts.getOrNull(0)?.trim().orEmpty()
                val message = parts.getOrNull(1)?.trim().orEmpty()
                if (message.isBlank()) {
                    "Open the messaging app for $number."
                } else {
                    "Open the messaging app with a text to $number: \"${message.shortened()}\"."
                }
            }
            "OPEN_URL" -> "Open this link: ${payload.shortened()}."
            "CLICK_NODE" -> "Tap screen element ${payload.ifBlank { "from the last screen read" }}."
            "CLICK_TEXT" -> "Tap \"${payload.shortened()}\" on the current screen."
            "CLICK_COORDS" -> "Tap the screen at coordinates $payload."
            "TYPE_TEXT" -> "Type \"${payload.shortened()}\" into the focused field."
            "PASTE" -> "Paste the clipboard contents into the focused field."
            "CALENDAR" -> {
                val title = payload.split("|").firstOrNull()?.trim().orEmpty()
                "Add a calendar event titled \"${title.shortened()}\"."
            }
            else -> payload.ifBlank { actionLine }
        }
    }

    /**
     * Converts a Gemini tool call into the equivalent ACTION line.
     * Returns null for tools that are safe to run without confirmation.
     */
    fun actionFromFunction(name: String, args: Map<String, String?>): String? = when (name) {
        "click_node" -> "ACTION: CLICK_NODE ${args["id"].orEmpty()}"
        "click_element" -> "ACTION: CLICK_TEXT ${args["text"].orEmpty()}"
        "type_text" -> "ACTION: TYPE_TEXT ${args["text"].orEmpty()}"
        "open_url" -> "ACTION: OPEN_URL ${args["url"].orEmpty()}"
        // A model-initiated web search opens a browser too. Route it through
        // the same confirmation as any other link.
        "search_web" ->
            "ACTION: OPEN_URL https://www.google.com/search?q=${args["query"].orEmpty()}"
        "paste_text" -> "ACTION: PASTE"
        "click_coords" -> "ACTION: CLICK_COORDS ${args["x"].orEmpty()} ${args["y"].orEmpty()}"
        "make_call" -> "ACTION: CALL ${args["phone_number"].orEmpty()}"
        "send_sms" -> "ACTION: SMS ${args["phone_number"].orEmpty()} | ${args["message"].orEmpty()}"
        "add_calendar_event" ->
            "ACTION: CALENDAR ${args["title"].orEmpty()} | ${args["description"].orEmpty()} | " +
                "${args["start_time"].orEmpty()} | ${args["end_time"].orEmpty()}"
        else -> null
    }

    private fun stripPrefix(actionLine: String): String {
        val trimmed = actionLine.trim()
        return if (trimmed.startsWith("ACTION:", ignoreCase = true)) {
            trimmed.substring(7).trim()
        } else {
            trimmed
        }
    }

    private fun payload(actionLine: String): String {
        val body = stripPrefix(actionLine)
        val name = actionName(actionLine)
        return if (body.startsWith(name, ignoreCase = true)) {
            body.substring(name.length).trim()
        } else {
            body
        }
    }

    private fun String.shortened(max: Int = 120): String =
        if (length <= max) this else take(max - 1) + "…"
}
