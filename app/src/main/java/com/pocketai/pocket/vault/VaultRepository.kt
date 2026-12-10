package com.pocketai.pocket.vault

import android.content.Context
import android.util.Base64
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.google.gson.reflect.TypeToken
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

data class VaultEntry(
    @SerializedName("id")
    val id: String = java.util.UUID.randomUUID().toString(),
    @SerializedName("label")
    val label: String = "",
    @SerializedName("category")
    val category: String = "Secret", // e.g., Password, Note, Card, API Key
    @SerializedName("encryptedContent")
    val encryptedContent: String = "",
    @SerializedName("securityQuestions")
    val securityQuestions: List<SecurityQuestion> = listOf(),
    @SerializedName("timestamp")
    val timestamp: Long = System.currentTimeMillis(),
    @SerializedName("isImage")
    val isImage: Boolean = false
)

data class SecurityQuestion(
    @SerializedName("question")
    val question: String = "",
    @SerializedName("answerHash")
    val answerHash: String = "" // PBKDF2-HMAC-SHA256 (or legacy unsalted SHA-256)
)

class VaultRepository(private val context: Context) {
    private companion object {
        const val PBKDF2_PREFIX = "pbkdf2"
        const val PBKDF2_ITERATIONS = 210_000
        const val KEY_LENGTH_BITS = 256
        const val SALT_BYTES = 16
    }

    private val gson = Gson()
    private val vaultFile = File(context.filesDir, "pocket_vault.json")

    /** Set when an encrypted vault could not be read, to prevent overwriting it. */
    private var loadFailed = false

    /**
     * Hashes a security answer with a random per-entry salt using
     * PBKDF2-HMAC-SHA256. The stored format is:
     * `pbkdf2$<iterations>$<base64 salt>$<base64 hash>`.
     */
    fun hashAnswer(answer: String): String {
        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        val hash = deriveAnswer(answer, salt, PBKDF2_ITERATIONS)
        return listOf(
            PBKDF2_PREFIX,
            PBKDF2_ITERATIONS.toString(),
            Base64.encodeToString(salt, Base64.NO_WRAP),
            Base64.encodeToString(hash, Base64.NO_WRAP)
        ).joinToString("$")
    }

    /**
     * Verifies both new PBKDF2 hashes and legacy unsalted SHA-256 hashes.
     * Legacy hashes are upgraded by the caller after a successful check.
     */
    fun verifyAnswer(answer: String, storedHash: String): Boolean {
        return try {
            if (storedHash.startsWith("$PBKDF2_PREFIX$")) {
                val parts = storedHash.split("$")
                if (parts.size != 4) return false
                val iterations = parts[1].toIntOrNull() ?: return false
                if (iterations <= 0) return false
                val salt = Base64.decode(parts[2], Base64.NO_WRAP)
                val expected = Base64.decode(parts[3], Base64.NO_WRAP)
                val actual = deriveAnswer(answer, salt, iterations)
                MessageDigest.isEqual(expected, actual)
            } else {
                val expected = legacySha256(answer).toByteArray(Charsets.UTF_8)
                val actual = storedHash.toByteArray(Charsets.UTF_8)
                MessageDigest.isEqual(expected, actual)
            }
        } catch (_: Exception) {
            false
        }
    }

    fun isLegacyHash(storedHash: String): Boolean =
        !storedHash.startsWith("$PBKDF2_PREFIX$")

    /**
     * Replaces a legacy hash with a salted PBKDF2 hash after a successful
     * answer check. Returns false if the entry is gone or the vault could not
     * be read safely.
     */
    fun upgradeAnswerHash(entryId: String, questionIndex: Int, answer: String): Boolean {
        val entries = loadEntries()
        if (loadFailed) return false
        val entryIndex = entries.indexOfFirst { it.id == entryId }
        if (entryIndex < 0) return false
        val entry = entries[entryIndex]
        if (questionIndex !in entry.securityQuestions.indices) return false

        val updatedQuestions = entry.securityQuestions.toMutableList()
        updatedQuestions[questionIndex] = updatedQuestions[questionIndex].copy(
            answerHash = hashAnswer(answer)
        )
        entries[entryIndex] = entry.copy(securityQuestions = updatedQuestions)
        saveEntries(entries)
        return true
    }

    private fun deriveAnswer(answer: String, salt: ByteArray, iterations: Int): ByteArray {
        val normalized = answer.trim().lowercase(Locale.ROOT)
        val spec = PBEKeySpec(
            normalized.toCharArray(),
            salt,
            iterations,
            KEY_LENGTH_BITS
        )
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec)
                .encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun legacySha256(answer: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val hashBytes = digest.digest(answer.trim().lowercase(Locale.ROOT).toByteArray(Charsets.UTF_8))
        return hashBytes.joinToString("") { "%02x".format(it) }
    }

    // Decrypts the vault file before parsing, encrypts after writing
    private fun loadEntries(): MutableList<VaultEntry> {
        loadFailed = false
        if (!vaultFile.exists()) return mutableListOf()
        return try {
            val encryptedBase64 = vaultFile.readText()
            if (encryptedBase64.isBlank()) return mutableListOf()
            val json = EncryptionManager.decryptVaultFile(encryptedBase64)
            val type = object : TypeToken<MutableList<VaultEntry>>() {}.type
            gson.fromJson(json, type) ?: mutableListOf()
        } catch (_: Exception) {
            // Legacy fallback: only accept a real plaintext JSON array. If the
            // file is encrypted but cannot be decrypted (lost Keystore key,
            // corruption), treat it as unreadable rather than overwritable.
            try {
                val raw = vaultFile.readText()
                if (!raw.trimStart().startsWith("[")) {
                    loadFailed = true
                    return mutableListOf()
                }
                val type = object : TypeToken<MutableList<VaultEntry>>() {}.type
                val entries: MutableList<VaultEntry> = gson.fromJson(raw, type) ?: mutableListOf()
                // Migrate: re-save with encryption right away
                saveEntries(entries)
                entries
            } catch (_: Exception) {
                loadFailed = true
                mutableListOf()
            }
        }
    }

    private fun saveEntries(entries: List<VaultEntry>) {
        try {
            val json = gson.toJson(entries)
            val encryptedBase64 = EncryptionManager.encryptVaultFile(json)
            vaultFile.writeText(encryptedBase64)
        } catch (_: Exception) {}
    }

    fun saveEntry(
        label: String,
        plainText: String,
        questions: List<SecurityQuestion>,
        isImage: Boolean = false,
        category: String = "Secret"
    ): Boolean {
        return try {
            val encrypted = EncryptionManager.encrypt(plainText)
            val entries = loadEntries()
            if (loadFailed) return false
            val entry = VaultEntry(
                label = label,
                category = category,
                encryptedContent = encrypted,
                securityQuestions = questions,
                isImage = isImage
            )
            entries.add(entry)
            saveEntries(entries)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun getEntriesByLabel(label: String): List<VaultEntry> {
        return loadEntries().filter { it.label.contains(label, ignoreCase = true) }
    }

    fun getAllEntries(): List<VaultEntry> {
        return loadEntries()
    }

    fun deleteEntry(id: String): Boolean {
        val entries = loadEntries()
        if (loadFailed) return false
        val removed = entries.removeIf { it.id == id }
        if (removed) saveEntries(entries)
        return removed
    }

    /** Deletes the entire local vault. Used only for account deletion. */
    fun deleteAll(): Boolean {
        return try {
            if (vaultFile.exists()) vaultFile.delete() else true
        } catch (_: Exception) {
            false
        }
    }
}
