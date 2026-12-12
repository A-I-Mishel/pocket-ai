package com.pocketai.pocket.ai

import com.pocketai.pocket.phonecontrol.PhoneActionManager

class CommandInterpreter(private val actionManager: PhoneActionManager) {

    suspend fun interpretAndExecute(aiResponse: String): String? {
        val lines = aiResponse.split("\n")
        // Fix: Only recognize lines that actually START with "ACTION:" to avoid 
        // accidental execution of conversational text mentioning actions.
        val actionLine = lines.map { it.trim() }.find { it.startsWith("ACTION:", ignoreCase = true) } ?: return null
        val response = actionLine
        
        return when {
            response.startsWith("ACTION: OPEN_APP", ignoreCase = true) -> {
                val appName = response.substringAfter("ACTION: OPEN_APP").trim()
                actionManager.openApp(appName)
            }
            response.startsWith("ACTION: CALL", ignoreCase = true) -> {
                val phone = response.substringAfter("ACTION: CALL").trim()
                actionManager.makeCall(phone)
            }
            response.startsWith("ACTION: SMS", ignoreCase = true) -> {
                val content = response.substringAfter("ACTION: SMS").trim()
                val parts = content.split("|", limit = 2)
                if (parts.size == 2) actionManager.sendSms(parts[0].trim(), parts[1].trim()) else "Invalid SMS format."
            }
            response.startsWith("ACTION: GO_HOME", ignoreCase = true) -> actionManager.goHome()
            response.startsWith("ACTION: GO_BACK", ignoreCase = true) -> actionManager.goBack()
            response.startsWith("ACTION: OPEN_RECENTS", ignoreCase = true) -> actionManager.openRecents()
            response.startsWith("ACTION: WIFI", ignoreCase = true) -> {
                val state = response.substringAfter("ACTION: WIFI").trim()
                actionManager.toggleWifi(state)
            }
            response.startsWith("ACTION: BLUETOOTH", ignoreCase = true) -> {
                val state = response.substringAfter("ACTION: BLUETOOTH").trim()
                actionManager.toggleBluetooth(state)
            }
            response.startsWith("ACTION: MEDIA", ignoreCase = true) -> {
                val action = response.substringAfter("ACTION: MEDIA").trim()
                actionManager.mediaControl(action)
            }
            response.startsWith("ACTION: SCREENSHOT", ignoreCase = true) -> actionManager.takeScreenshot()
            response.startsWith("ACTION: CLICK_NODE", ignoreCase = true) -> {
                val id = response.substringAfter("ACTION: CLICK_NODE").trim().split(" ").firstOrNull().orEmpty()
                actionManager.clickNode(id)
            }
            response.startsWith("ACTION: CLICK_TEXT", ignoreCase = true) -> {
                val text = response.substringAfter("ACTION: CLICK_TEXT").trim()
                actionManager.clickText(text)
            }
            response.startsWith("ACTION: TYPE_TEXT", ignoreCase = true) -> {
                val text = response.substringAfter("ACTION: TYPE_TEXT").trim()
                actionManager.typeText(text)
            }
            response.startsWith("ACTION: GET_SCREEN", ignoreCase = true) -> actionManager.getScreen()
            response.startsWith("ACTION: SEARCH_WEB", ignoreCase = true) || response.startsWith("ACTION: OPEN_URL", ignoreCase = true) -> {
                val query = if (response.startsWith("ACTION: SEARCH_WEB", ignoreCase = true)) {
                    response.substringAfter("ACTION: SEARCH_WEB").trim()
                } else {
                    response.substringAfter("ACTION: OPEN_URL").trim()
                }
                if (query.startsWith("http")) actionManager.openUrl(query) else actionManager.openUrl("https://www.google.com/search?q=$query")
            }
            response.startsWith("ACTION: SCROLL", ignoreCase = true) -> {
                val dir = response.substringAfter("ACTION: SCROLL").trim().split(" ")[0].trim()
                actionManager.scroll(dir)
            }
            response.startsWith("ACTION: CLICK_COORDS", ignoreCase = true) -> {
                try {
                    val coords = response.substringAfter("ACTION: CLICK_COORDS").trim().split(" ")
                    actionManager.clickCoords(coords[0].toInt(), coords[1].toInt())
                } catch (e: Exception) { 
                    android.util.Log.e(
                        "CommandInterpreter",
                        "Error parsing CLICK_COORDS (${e.javaClass.simpleName})"
                    )
                    "Invalid coordinate format." 
                }
            }
            response.startsWith("ACTION: SET_ALARM", ignoreCase = true) -> {
                val params = response.substringAfter("ACTION: SET_ALARM").trim().split(" ")
                val time = params.getOrNull(0) ?: ""
                val label = params.drop(1).joinToString(" ").ifBlank { null }
                actionManager.setAlarm(time, label)
            }
            response.startsWith("ACTION: BRIGHTNESS", ignoreCase = true) -> {
                val level = response.substringAfter("ACTION: BRIGHTNESS").trim().filter { it.isDigit() }.toIntOrNull() ?: 50
                actionManager.setBrightness(level)
            }
            response.startsWith("ACTION: VOLUME", ignoreCase = true) -> {
                val level = response.substringAfter("ACTION: VOLUME").trim().filter { it.isDigit() }.toIntOrNull() ?: 50
                actionManager.setVolume(level)
            }
            response.startsWith("ACTION: FLASHLIGHT", ignoreCase = true) -> {
                val state = response.substringAfter("ACTION: FLASHLIGHT").trim()
                actionManager.toggleFlashlight(state)
            }
            response.startsWith("ACTION: DO_NOT_DISTURB", ignoreCase = true) -> {
                val state = response.substringAfter("ACTION: DO_NOT_DISTURB").trim()
                actionManager.toggleDND(state)
            }
            response.startsWith("ACTION: BATTERY_SAVER", ignoreCase = true) -> {
                val state = response.substringAfter("ACTION: BATTERY_SAVER").trim()
                actionManager.toggleBatterySaver(state)
            }
            response.startsWith("ACTION: GET_NOTIFICATIONS", ignoreCase = true) -> actionManager.getNotifications()
            response.startsWith("ACTION: GET_BATTERY", ignoreCase = true) -> actionManager.getBatteryLevel()
            response.startsWith("ACTION: GET_TIME", ignoreCase = true) -> actionManager.getCurrentTime()
            response.startsWith("ACTION: COPY", ignoreCase = true) -> {
                val text = response.substringAfter("ACTION: COPY").trim()
                actionManager.copyToClipboard(text)
            }
            response.startsWith("ACTION: PASTE", ignoreCase = true) -> actionManager.pasteFromClipboard()
            response.startsWith("ACTION: CALENDAR", ignoreCase = true) -> {
                try {
                    val content = response.substringAfter("ACTION: CALENDAR").trim()
                    val parts = content.split("|")
                    val title = parts[0].trim()
                    val desc = parts.getOrNull(1)?.trim()
                    val start = parts.getOrNull(2)?.trim()?.toLongOrNull() ?: System.currentTimeMillis()
                    val end = parts.getOrNull(3)?.trim()?.toLongOrNull()
                    actionManager.addCalendarEvent(title, desc, start, end)
                } catch (e: Exception) { 
                    android.util.Log.e(
                        "CommandInterpreter",
                        "Error parsing CALENDAR (${e.javaClass.simpleName})"
                    )
                    "Invalid Calendar format." 
                }
            }
            response.startsWith("ACTION: REMINDER", ignoreCase = true) -> {
                val text = response.substringAfter("ACTION: REMINDER").trim()
                actionManager.setReminder(text)
            }
            response.startsWith("ACTION: WAIT", ignoreCase = true) -> {
                val millis = response.substringAfter("ACTION: WAIT").trim().toLongOrNull() ?: 1000L
                actionManager.wait(millis)
            }
            else -> null
        }
    }
}
