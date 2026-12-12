package com.pocketai.pocket.ai

/**
 * One addressable element in a screen graph snapshot.
 *
 * IDs are assigned by the accessibility service for a single
 * [getScreenContents] snapshot (n1, n2, …). They are stable for the
 * immediate next action against that snapshot and let the model click by ID
 * instead of guessing coordinates or fragile visible-text matching.
 */
data class ScreenNodeDescriptor(
    val id: String,
    val role: String,
    val label: String = "",
    val viewId: String? = null,
    val centerX: Int = 0,
    val centerY: Int = 0,
    val clickable: Boolean = false,
    val longClickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    val checkable: Boolean = false,
    val checked: Boolean = false,
    val selected: Boolean = false,
    val focused: Boolean = false,
    val enabled: Boolean = true,
    val password: Boolean = false,
)

object ScreenGraphFormatter {
    const val MAX_NODES = 120
    const val MAX_LABEL_LENGTH = 120

    fun roleForClass(className: String?): String {
        val simple = className?.substringAfterLast('.')?.takeIf { it.isNotBlank() } ?: return "Node"
        return when {
            simple.contains("EditText") || simple.contains("TextInput") -> "TextField"
            simple.contains("RadioButton") -> "Radio"
            simple.contains("CheckBox") -> "Checkbox"
            simple.contains("Switch") -> "Switch"
            simple.contains("ToggleButton") -> "Toggle"
            simple.contains("Button") -> "Button"
            simple.contains("ImageView") || simple.contains("Image") -> "Image"
            simple.contains("RecyclerView") || simple.contains("ListView") ||
                simple.contains("GridView") || simple.contains("ScrollView") -> "List"
            simple.contains("WebView") -> "WebView"
            simple.contains("TextView") || simple == "Text" -> "Text"
            simple.contains("SeekBar") || simple.contains("Slider") -> "Slider"
            simple.contains("Tab") -> "Tab"
            else -> simple.removeSuffix("View").replace("Layout", "").ifBlank { "Node" }
        }
    }

    fun format(packageName: String, nodes: List<ScreenNodeDescriptor>): String {
        if (nodes.isEmpty()) return "Screen is empty or not accessible."
        val shown = nodes.take(MAX_NODES)
        return buildString {
            append("[SCREEN_GRAPH package=")
            append(packageName.ifBlank { "unknown" })
            append(" nodes=")
            append(shown.size)
            append("]\n")
            shown.forEach { node ->
                append('[').append(node.id).append("] ").append(node.role)
                val label = displayLabel(node)
                if (label.isNotBlank()) {
                    append(" \"").append(label).append('"')
                }
                node.viewId?.takeIf { it.isNotBlank() }?.let { append(" viewId=").append(it) }
                if (node.centerX != 0 || node.centerY != 0) {
                    append(" center=").append(node.centerX).append(',').append(node.centerY)
                }
                val flags = buildList {
                    if (node.password) add("password")
                    if (node.clickable) add("clickable")
                    if (node.longClickable) add("long-clickable")
                    if (node.editable) add("editable")
                    if (node.scrollable) add("scrollable")
                    if (node.checkable) add(if (node.checked) "checkable:checked" else "checkable")
                    if (node.selected) add("selected")
                    if (node.focused) add("focused")
                    if (!node.enabled) add("disabled")
                }
                if (flags.isNotEmpty()) append(" [").append(flags.joinToString(",")).append(']')
                append('\n')
            }
            append("[END SCREEN_GRAPH]")
        }
    }

    private fun displayLabel(node: ScreenNodeDescriptor): String {
        if (node.password) return "[REDACTED]"
        val singleLine = node.label.replace('\n', ' ').replace('\r', ' ').replace('"', '\'').trim()
        return if (singleLine.length <= MAX_LABEL_LENGTH) {
            singleLine
        } else {
            singleLine.take(MAX_LABEL_LENGTH - 1) + "…"
        }
    }
}
