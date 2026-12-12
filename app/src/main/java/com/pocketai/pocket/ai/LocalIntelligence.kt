package com.pocketai.pocket.ai

import java.util.regex.Pattern

class LocalIntelligence {
    private val patterns = listOf(
        // URLs first: otherwise "open https://..." is captured as an app name.
        Pattern.compile("(?i)^(open )?(www\\.|https?://)(.+)$") to { m: List<String> ->
            val url = if (m[2].startsWith("www")) "https://${m[2]}${m[3]}" else "${m[2]}${m[3]}"
            "ACTION: OPEN_URL $url"
        },

        // App Opening
        Pattern.compile("(?i)^(open|launch) (.+)$") to { m: List<String> -> "ACTION: OPEN_APP ${m[2]}" },
        
        // Volume & Brightness
        Pattern.compile("(?i)^(set|turn|change) volume (to )?(\\d+)(%)?$") to { m: List<String> -> "ACTION: VOLUME ${m[3]}" },
        Pattern.compile("(?i)^(set|turn|change) brightness (to )?(\\d+)(%)?$") to { m: List<String> -> "ACTION: BRIGHTNESS ${m[3]}" },
        Pattern.compile("(?i)^(max|maximum) volume$") to { _ -> "ACTION: VOLUME 100" },
        Pattern.compile("(?i)^(max|maximum) brightness$") to { _ -> "ACTION: BRIGHTNESS 100" },
        Pattern.compile("(?i)^(mute|silence)$") to { _ -> "ACTION: VOLUME 0" },
        
        // Alarms (Handle 24h and 12h with AM/PM)
        Pattern.compile("(?i)^set (an )?alarm (for )?(\\d{1,2}:\\d{2})\\s*(am|pm)?$") to { m: List<String> -> 
            val time = if (m[4].isNotEmpty()) "${m[3]} ${m[4]}" else m[3]
            "ACTION: SET_ALARM $time" 
        },
        Pattern.compile("(?i)^set (an )?alarm (for )?(\\d{1,2})\\s*(am|pm)$") to { m: List<String> -> 
            "ACTION: SET_ALARM ${m[3]}:00 ${m[4]}" 
        },
        
        // Reminders & Tasks
        Pattern.compile("(?i)^(remind me to |remind me: |remember )(.+)$") to { m: List<String> -> "ACTION: REMINDER ${m[2]}" },
        
        // Media Controls
        Pattern.compile("(?i)^(pause|play|next|prev|skip|resume|stop)( the)?( music| song| track)?$") to { m: List<String> -> 
            val cmd = m[1].lowercase()
            val action = when {
                cmd == "skip" || cmd == "next" -> "NEXT"
                cmd == "prev" -> "PREV"
                cmd == "pause" || cmd == "stop" -> "PAUSE"
                else -> "PLAY"
            }
            "ACTION: MEDIA $action"
        },
        
        // Flashlight & Connectivity
        Pattern.compile("(?i)^(turn )?on (the )?flashlight$") to { _ -> "ACTION: FLASHLIGHT ON" },
        Pattern.compile("(?i)^(turn )?off (the )?flashlight$") to { _ -> "ACTION: FLASHLIGHT OFF" },
        Pattern.compile("(?i)^(turn )?on (the )?wifi$") to { _ -> "ACTION: WIFI ON" },
        Pattern.compile("(?i)^(turn )?off (the )?wifi$") to { _ -> "ACTION: WIFI OFF" },
        Pattern.compile("(?i)^(turn )?on (the )?bluetooth$") to { _ -> "ACTION: BLUETOOTH ON" },
        Pattern.compile("(?i)^(turn )?off (the )?bluetooth$") to { _ -> "ACTION: BLUETOOTH OFF" },
        
        // System Settings Toggles
        Pattern.compile("(?i)^(turn )?on (dnd|do not disturb)$") to { _ -> "ACTION: DO_NOT_DISTURB ON" },
        Pattern.compile("(?i)^(turn )?off (dnd|do not disturb)$") to { _ -> "ACTION: DO_NOT_DISTURB OFF" },
        Pattern.compile("(?i)^(turn )?on (battery saver|power saving)$") to { _ -> "ACTION: BATTERY_SAVER ON" },
        Pattern.compile("(?i)^(turn )?off (battery saver|power saving)$") to { _ -> "ACTION: BATTERY_SAVER OFF" },

        // Calls & SMS
        Pattern.compile("(?i)^call (\\+?[\\d -]{7,})$") to { m: List<String> -> "ACTION: CALL ${m[1]}" },
        Pattern.compile("(?i)^(text|sms) (\\+?[\\d -]{7,}) (.+)$") to { m: List<String> -> "ACTION: SMS ${m[2]} | ${m[3]}" },

        // Web & Search
        Pattern.compile("(?i)^(search (the web for )?|google )(.+)$") to { m: List<String> -> "ACTION: SEARCH_WEB ${m[3]}" },
        
        
        // Navigation & UI
        Pattern.compile("(?i)^(go )?home$") to { _ -> "ACTION: GO_HOME" },
        Pattern.compile("(?i)^(go )?back$") to { _ -> "ACTION: GO_BACK" },
        Pattern.compile("(?i)^(open |show )(recent apps|recents|recent)$") to { _ -> "ACTION: OPEN_RECENTS" },
        Pattern.compile("(?i)^(take a )?screenshot$") to { _ -> "ACTION: SCREENSHOT" },
        Pattern.compile("(?i)^(show |open )(notifications|control panel|shade)$") to { _ -> "ACTION: GET_NOTIFICATIONS" },
        
        // Vault Management: only trigger on clearly vault-related objects, so
        // ordinary requests like "show me a poem" stay in normal chat.
        Pattern.compile("(?i)^(store|save|keep) (.+?(password|secret|credential|credentials|api key|card).*) (as|labeled|called|to) (.+)$") to { _ -> "ACTION: VAULT_TRIGGER" },
        Pattern.compile("(?i)^(store|save|keep) (.+) (as|labeled|called) (.+)$") to { _ -> "ACTION: VAULT_TRIGGER" },
        Pattern.compile("(?i)^(get|show|retrieve|unlock|find)( my)? .*(vault|password|secret|credential|credentials|api key|card).*$") to { _ -> "ACTION: VAULT_TRIGGER" },
        Pattern.compile("(?i)^(list|show)( all)?( my)? (secrets|vault|entries)$") to { _ -> "ACTION: VAULT_TRIGGER" },
        Pattern.compile("(?i)^delete (.+) (from vault|from secrets)$") to { _ -> "ACTION: VAULT_TRIGGER" },
        Pattern.compile("(?i)^vault$") to { _ -> "ACTION: VAULT_TRIGGER" },

        // Clipboard & Text
        Pattern.compile("(?i)^copy (.+)$") to { m: List<String> -> "ACTION: COPY ${m[1]}" },
        Pattern.compile("(?i)^paste$") to { _ -> "ACTION: PASTE" },

        // Utility
        Pattern.compile("(?i)^wait (\\d+) (second|seconds|sec|s)$") to { m: List<String> -> 
            val millis = m[1].toLong() * 1000
            "ACTION: WAIT $millis" 
        },
        Pattern.compile("(?i)^wait (\\d+) (minute|minutes|min|m)$") to { m: List<String> -> 
            val millis = m[1].toLong() * 60 * 1000
            "ACTION: WAIT $millis" 
        },
        // Status Queries (Battery, Time)
        Pattern.compile("(?i)^(what's |what is )(the |my )?battery( level| percentage)?$") to { _ -> "ACTION: GET_BATTERY" },
        Pattern.compile("(?i)^(what's |what is )(the )?time$") to { _ -> "ACTION: GET_TIME" }
    )

    fun tryLocalExecution(input: String): String? {
        val cleanInput = input.trim()
        // Quick check: if it's too long, it's probably not a simple local command
        if (cleanInput.length > 70) return null
        
        for ((pattern, actionGenerator) in patterns) {
            val matcher = pattern.matcher(cleanInput)
            if (matcher.matches()) {
                val groups = (0..matcher.groupCount()).map { matcher.group(it) ?: "" }
                return actionGenerator(groups)
            }
        }
        return null
    }
}
