package com.pocketai.pocket.phonecontrol

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.Settings
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import com.pocketai.pocket.MyAssistantService

class PhoneActionManager(private val context: Context) {

    private fun getService() = MyAssistantService.instance

    fun openApp(appName: String): String {
        val success = getService()?.launchApp(appName) ?: false
        return if (success) "Opening $appName..." else "I couldn't find or open '$appName'."
    }

    /**
     * Opens the system dialer with the number prefilled. This intentionally
     * does not use ACTION_CALL: placing a call without the CALL_PHONE runtime
     * permission fails, and silently granting that permission is not worth it
     * for an assistant. The user still has to press the call button.
     */
    fun makeCall(phoneNumber: String): String {
        return try {
            val intent = Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", phoneNumber, null)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            "Opening the dialer for $phoneNumber..."
        } catch (_: Exception) {
            "I couldn't open the dialer for $phoneNumber."
        }
    }

    /**
     * Opens the user's messaging app with the recipient and body prefilled.
     * The user reviews and sends the message themselves, so the app never
     * needs the restricted SEND_SMS permission.
     */
    fun sendSms(phoneNumber: String, message: String): String {
        return try {
            val intent = Intent(
                Intent.ACTION_SENDTO,
                Uri.fromParts("smsto", phoneNumber, null)
            ).apply {
                putExtra("sms_body", message)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            "Opening your messaging app for $phoneNumber..."
        } catch (e: Exception) {
            "I couldn't open the messaging app: ${e.message}"
        }
    }

    fun toggleWifi(state: String = ""): String {
        context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
        return "Opening WiFi settings..."
    }

    fun toggleBluetooth(state: String = ""): String {
        context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
        return "Opening Bluetooth settings..."
    }

    fun mediaControl(action: String): String {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return when (action.uppercase()) {
            "PLAY", "PAUSE" -> {
                val event = android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                audioManager.dispatchMediaKeyEvent(event)
                "Media toggled."
            }
            "NEXT" -> {
                val event = android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_MEDIA_NEXT)
                audioManager.dispatchMediaKeyEvent(event)
                "Skipping to next track."
            }
            "PREV" -> {
                val event = android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                audioManager.dispatchMediaKeyEvent(event)
                "Going back to previous track."
            }
            else -> "Unknown media action."
        }
    }

    fun takeScreenshot(): String {
        val success = getService()?.triggerGlobalAction(9) ?: false // GLOBAL_ACTION_TAKE_SCREENSHOT (API 28+)
        return if (success) "Taking screenshot..." else "Failed to take screenshot."
    }

    fun goHome(): String {
        val success = getService()?.triggerGlobalAction(1) ?: false // GLOBAL_ACTION_HOME
        return if (success) "Going home." else "Failed to go home."
    }

    fun goBack(): String {
        val success = getService()?.triggerGlobalAction(2) ?: false // GLOBAL_ACTION_BACK
        return if (success) "Going back." else "Failed to go back."
    }

    fun openRecents(): String {
        val success = getService()?.triggerGlobalAction(3) ?: false // GLOBAL_ACTION_RECENTS
        return if (success) "Opening recent apps." else "Failed to open recents."
    }

    fun clickText(text: String): String {
        val success = getService()?.clickElement(text) ?: false
        return if (success) "Tapping '$text'..." else "I couldn't see '$text' on screen."
    }

    fun clickNode(id: String): String {
        val success = getService()?.clickNodeById(id) ?: false
        return if (success) "Tapping screen element $id..." else "I couldn't tap screen element '$id' from the last screen read."
    }

    fun clickCoords(x: Int, y: Int): String {
        val success = getService()?.clickCoords(x, y) ?: false
        return if (success) "Clicking at ($x, $y)..." else "Failed to click at coordinates."
    }

    fun typeText(text: String): String {
        val success = getService()?.typeTextIntoFocused(text) ?: false
        return if (success) "Typing '$text'..." else "No active text field found."
    }

    fun scroll(direction: String): String {
        val success = getService()?.scroll(direction) ?: false
        return if (success) "Scrolling $direction..." else "Failed to scroll."
    }

    fun getScreen(): String {
        return getService()?.getScreenContents() ?: "Accessibility Service not enabled."
    }

    fun openUrl(url: String): String {
        val success = getService()?.openBrowser(url) ?: false
        return if (success) "Opening $url..." else "Failed to open browser."
    }

    fun setBrightness(level: Int): String {
        context.startActivity(Intent(Settings.ACTION_DISPLAY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
        return "Opening display settings to adjust brightness to $level%."
    }

    fun setVolume(level: Int): String {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val targetVolume = (maxVolume * (level / 100f)).toInt()
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetVolume, AudioManager.FLAG_SHOW_UI)
        return "Setting volume to $level%."
    }

    fun toggleFlashlight(state: String): String {
        return try {
            val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = cameraManager.cameraIdList[0]
            val enable = state.contains("ON", ignoreCase = true)
            cameraManager.setTorchMode(cameraId, enable)
            if (enable) "Flashlight ON." else "Flashlight OFF."
        } catch (_: Exception) {
            "Failed to toggle flashlight."
        }
    }

    fun toggleDND(state: String): String {
        context.startActivity(Intent(Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
        return "Opening Do Not Disturb settings..."
    }

    fun toggleBatterySaver(state: String): String {
        context.startActivity(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
        return "Opening Battery Saver settings..."
    }

    fun getNotifications(): String {
        val success = getService()?.triggerGlobalAction(4) ?: false // GLOBAL_ACTION_NOTIFICATIONS
        return if (success) "Opening notifications..." else "Failed to open notifications."
    }

    fun getBatteryLevel(): String {
        val batteryStatus: Intent? = android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED).let { filter ->
            context.registerReceiver(null, filter)
        }
        val level: Int = batteryStatus?.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale: Int = batteryStatus?.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1) ?: -1
        val pct = if ((level != -1) && (scale != -1)) ((level * 100) / scale.toFloat()).toInt() else -1
        return if (pct != -1) "Your battery is at $pct%." else "I can't read the battery level right now."
    }

    fun getCurrentTime(): String {
        val time = java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault()).format(java.util.Date())
        return "The current time is $time."
    }

    fun copyToClipboard(text: String): String {
        val success = getService()?.copyToClipboard(text) ?: false
        return if (success) "Copied to clipboard: '$text'" else "Failed to copy to clipboard."
    }

    fun pasteFromClipboard(): String {
        val text = getService()?.getFromClipboard() ?: ""
        if (text.isEmpty()) return "Clipboard is empty."
        val success = getService()?.typeTextIntoFocused(text) ?: false
        return if (success) "Pasted from clipboard." else "Failed to paste. Is a text field focused?"
    }

    fun setAlarm(time: String, label: String?): String {
        return try {
            val cleanTime = time.uppercase()
            val parts = cleanTime.split(":")
            if (parts.size < 2) return "Invalid time format. Please use HH:MM."
            
            var hour = parts[0].filter { it.isDigit() }.toIntOrNull() ?: return "Invalid hour."
            val minute = parts[1].filter { it.isDigit() }.toIntOrNull() ?: return "Invalid minute."
            
            // Handle common mistakes like 7:00 PM
            if (cleanTime.contains("PM") && hour < 12) hour += 12
            if (cleanTime.contains("AM") && hour == 12) hour = 0
            
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                putExtra(AlarmClock.EXTRA_MESSAGE, label ?: "Pocket AI Alarm")
                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            "Setting alarm for ${String.format(java.util.Locale.US, "%02d:%02d", hour, minute)}..."
        } catch (e: Exception) {
            "Failed to set alarm: ${e.message}"
        }
    }

    fun addCalendarEvent(title: String, description: String?, startTime: Long, endTime: Long?): String {
        return try {
            val intent = Intent(Intent.ACTION_INSERT)
                .setData(CalendarContract.Events.CONTENT_URI)
                .putExtra(CalendarContract.Events.TITLE, title)
                .putExtra(CalendarContract.Events.DESCRIPTION, description ?: "Added by Pocket AI")
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startTime)
                .apply {
                    if (endTime != null) putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endTime)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            context.startActivity(intent)
            "Opening calendar to add '$title'..."
        } catch (e: Exception) {
            "Failed to open calendar: ${e.message}"
        }
    }

    fun setReminder(text: String): String {
        // Fallback to alarm if no dedicated reminder app, or use a generic intent
        // Here we use a Note/Reminder style intent
        return try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(Intent.createChooser(intent, "Save Reminder").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
            "Saving reminder: '$text'"
        } catch (e: Exception) {
            "Failed to save reminder."
        }
    }

    suspend fun wait(millis: Long): String {
        kotlinx.coroutines.delay(millis)
        return "Waited for ${millis}ms."
    }
}
