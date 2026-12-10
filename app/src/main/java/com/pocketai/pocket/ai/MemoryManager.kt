package com.pocketai.pocket.ai

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.pocketai.pocket.vault.EncryptionManager

class MemoryManager(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("pocket_ai_memory", Context.MODE_PRIVATE)

    init {
        // Earlier versions stored memory as plaintext. Re-encrypt it now
        // instead of waiting for the next save.
        migrateLegacyPlaintext("user_insights")
        migrateLegacyPlaintext("mood_summaries")
    }

    private fun migrateLegacyPlaintext(key: String) {
        val stored = prefs.getString(key, "") ?: return
        if (stored.isBlank() || looksEncrypted(stored)) return
        try {
            prefs.edit { putString(key, EncryptionManager.encryptMemory(stored)) }
        } catch (_: Exception) {
            // Keystore unavailable: leave the value alone rather than
            // overwriting it with a value that cannot be decrypted.
        }
    }

    /** Ciphertext is single-line base64; legacy plaintext contains prose. */
    private fun looksEncrypted(value: String): Boolean {
        val compact = value.replace("\n", "").replace("\r", "")
        if (compact.length < 24) return false
        return compact.all { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }
    }

    fun saveUserInsight(insight: String) {
        val cleanInsight = insight.trim()
        if (cleanInsight.isBlank() || cleanInsight.lowercase() == "none") return

        val currentMemory = getUserInsights()

        // Don't save if it's already there (normalized check)
        val normalizedInsight = cleanInsight.replace(Regex("[^a-zA-Z0-9]"), "").lowercase()
        val alreadyExists = currentMemory.split("\n").any {
            it.replace(Regex("[^a-zA-Z0-9]"), "").lowercase() == normalizedInsight
        }
        if (alreadyExists) return

        val updatedMemory = if (currentMemory.isBlank()) cleanInsight else "$currentMemory\n$cleanInsight"

        // Keep only the last 20 insights to prevent prompt bloat
        val lines = updatedMemory.split("\n")
        val limitedMemory = if (lines.size > 20) {
            lines.takeLast(20).joinToString("\n")
        } else {
            updatedMemory
        }

        writeEncrypted("user_insights", limitedMemory)
    }

    fun saveMoodSummary(summary: String) {
        val currentMoods = getMoodSummary()
        val updatedMoods = if (currentMoods.isBlank()) summary else "$currentMoods\n$summary"

        // Keep only last 5 mood summaries
        val lines = updatedMoods.split("\n")
        val limitedMoods = if (lines.size > 5) {
            lines.takeLast(5).joinToString("\n")
        } else {
            updatedMoods
        }

        writeEncrypted("mood_summaries", limitedMoods)
    }

    fun getMoodSummary(): String = readEncrypted("mood_summaries")

    fun getUserInsights(): String = readEncrypted("user_insights")

    /** Clears both facts and mood summaries. Used on sign-out and data reset. */
    fun clearMemory() {
        prefs.edit {
            remove("user_insights")
            remove("mood_summaries")
        }
    }

    private fun writeEncrypted(key: String, value: String) {
        // Encryption failure must never fall back to plaintext. If the
        // Keystore is unavailable the value is simply not persisted.
        try {
            prefs.edit { putString(key, EncryptionManager.encryptMemory(value)) }
        } catch (_: Exception) {
        }
    }

    private fun readEncrypted(key: String): String {
        val stored = prefs.getString(key, "") ?: ""
        if (stored.isBlank()) return ""
        return try {
            EncryptionManager.decryptMemory(stored)
        } catch (_: Exception) {
            // Values written by older versions were plaintext. They are
            // re-encrypted the next time the value is saved.
            stored
        }
    }
}
