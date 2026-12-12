package com.pocketai.pocket

import android.app.Application
import com.pocketai.pocket.ai.MemoryManager

class PocketApp : Application() {

    // Keys come from BuildConfig (sourced from local.properties, never source control).
    private val groqApiKey get() = BuildConfig.GROQ_API_KEY
    private val geminiApiKeys get() = listOf(
        BuildConfig.GEMINI_API_KEY,
        BuildConfig.GEMINI_API_KEY_2,
        BuildConfig.GEMINI_API_KEY_3,
        BuildConfig.GEMINI_API_KEY_4,
    ).filter { it.isNotBlank() && it != "YOUR_KEY_HERE" }

    val memoryManager: MemoryManager by lazy { MemoryManager(this) }

    /**
     * Building the AI tool schema, key list and OkHttp client is relatively
     * expensive, so it is deferred until the first message instead of blocking
     * application startup.
     */
    val assistantAgent: AssistantAgent by lazy {
        AssistantAgent(
            geminiApiKeys,
            groqApiKey,
            getSystemPrompt(),
            memoryManager,
            getActionPrompt(),
        )
    }

    private fun getSystemPrompt(): String {
        return try {
            assets.open("system_prompt.txt").bufferedReader().use { it.readText() }
        } catch (_: Exception) {
            "You are Pocket, a helpful AI assistant."
        }
    }

    private fun getActionPrompt(): String {
        return try {
            assets.open("action_prompt.txt").bufferedReader().use { it.readText() }
        } catch (_: Exception) {
            ""
        }
    }
}
