package com.pocketai.pocket.vault

import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class VaultState {
    IDLE,
    AWAITING_STORE_LABEL,
    AWAITING_STORE_DATA,
    AWAITING_STORE_QUESTION,
    AWAITING_STORE_ANSWER,
    AWAITING_RETRIEVE_LABEL,
    AWAITING_RETRIEVE_CHALLENGE
}

class VaultManager(private val repository: VaultRepository) {
    var state = VaultState.IDLE
    private var tempLabel = ""
    private var tempCategory = "Secret"
    private var tempData = ""
    private var tempQuestion = ""
    private var isStoringImage = false

    private var activeChallengeEntry: VaultEntry? = null
    private var currentQuestionIndex = 0
    private var lastInteractionTime = 0L

    // Mutex to prevent race conditions in the vault state machine
    private val mutex = Mutex()

    suspend fun handleVaultCommand(input: String, imageUri: Uri? = null): String =
        withContext(Dispatchers.IO) {
            mutex.withLock { handleVaultCommandLocked(input, imageUri) }
        }

    private fun handleVaultCommandLocked(input: String, imageUri: Uri?): String {
        // Auto-timeout: reset to IDLE if more than 2 minutes since last interaction
        val now = System.currentTimeMillis()
        if (state != VaultState.IDLE && (now - lastInteractionTime > 120000)) {
            state = VaultState.IDLE
            activeChallengeEntry = null
            clearTemporaryData()
            return "Vault session timed out. How can I help you with your secrets?"
        }
        lastInteractionTime = now

        val cleanInput = input.lowercase().trim()
        return when (state) {
            VaultState.IDLE -> {
                // One-shot store parsing: "store [data] as [label]"
                val storeMatch = Regex("(?i)(?:store|save|keep)\\s+(.+)\\s+(?:as|labeled|called|to)\\s+(.+)").find(input)
                // One-shot retrieve parsing: "retrieve [label]" or "show my [label]"
                val retrieveMatch = Regex("(?i)(?:show|get|retrieve|unlock|find)(?:\\s+my)?\\s+(.+)").find(input)

                if (storeMatch != null) {
                    tempData = storeMatch.groupValues[1].trim()
                    tempLabel = storeMatch.groupValues[2].trim()
                    isStoringImage = false
                    tempCategory = guessCategory(tempLabel)
                    state = VaultState.AWAITING_STORE_QUESTION
                    "I'll store that as **$tempLabel** under **$tempCategory**. \n\nFor security, please set a **security question** to protect this secret."
                } else if (retrieveMatch != null) {
                    val label = retrieveMatch.groupValues[1].replace(Regex("(?i)vault|secret|password|login"), "").trim()
                    if (label.isBlank()) {
                        state = VaultState.AWAITING_RETRIEVE_LABEL
                        "Which secret should I look for?"
                    } else {
                        startRetrieval(label)
                    }
                } else if (cleanInput.contains("store") || cleanInput.contains("save")) {
                    if (imageUri != null) {
                        tempData = imageUri.toString()
                        isStoringImage = true
                        state = VaultState.AWAITING_STORE_LABEL
                        "I see the image. What should we call this secret entry? (e.g. 'ID Photo')"
                    } else {
                        isStoringImage = false
                        state = VaultState.AWAITING_STORE_LABEL
                        "What should we call this secret? (e.g. 'Bank PIN')"
                    }
                } else if (cleanInput.contains("show") || cleanInput.contains("get") || cleanInput.contains("retrieve")) {
                    val label = cleanInput.replace(Regex("(?i)(show|get|retrieve|my|vault|secret)"), "").trim()
                    if (label.isBlank()) {
                        state = VaultState.AWAITING_RETRIEVE_LABEL
                        "Which secret do you want to see?"
                    } else {
                        startRetrieval(label)
                    }
                } else if (cleanInput == "list" || cleanInput.contains("list my secrets") || cleanInput.contains("what's in my vault")) {
                    // Labels themselves are sensitive metadata. The UI must
                    // authenticate before the list is built.
                    "TRIGGER_VAULT_AUTH:list"
                } else if (cleanInput.startsWith("delete")) {
                    val label = cleanInput.removePrefix("delete").replace("from vault", "").trim()
                    if (label.isBlank()) {
                        "What should I delete from the vault? (e.g., 'delete Netflix')"
                    } else {
                        "TRIGGER_VAULT_AUTH:delete|$label"
                    }
                } else {
                    "**Vault Mode Active** 🔐\n\nI can help you manage your local secrets securely. Try:\n\n• \"Store [secret] as [label]\"\n• \"Show my [label]\"\n• \"List my secrets\"\n• \"Delete [label]\"\n\nEverything in the vault is encrypted on-device and never sent to our servers."
                }
            }
            VaultState.AWAITING_STORE_LABEL -> {
                tempLabel = input
                tempCategory = guessCategory(input)
                lastInteractionTime = now

                if (isStoringImage) {
                    state = VaultState.AWAITING_STORE_QUESTION
                    "Got it. Storing as an **$tempCategory**. Now, set a security question to protect this image."
                } else {
                    state = VaultState.AWAITING_STORE_DATA
                    "Got it. Storing as a **$tempCategory**. Now, what is the secret data you want to store for '$tempLabel'?"
                }
            }
            VaultState.AWAITING_STORE_DATA -> {
                tempData = input
                state = VaultState.AWAITING_STORE_QUESTION
                "Data received. Now, set a security question for this entry."
            }
            VaultState.AWAITING_STORE_QUESTION -> {
                tempQuestion = input
                state = VaultState.AWAITING_STORE_ANSWER
                "And what is the answer to that question?"
            }
            VaultState.AWAITING_STORE_ANSWER -> {
                val savedLabel = tempLabel
                val hashedAnswer = repository.hashAnswer(input)
                val questions = listOf(SecurityQuestion(tempQuestion, hashedAnswer))
                val success = repository.saveEntry(savedLabel, tempData, questions, isStoringImage, tempCategory)
                state = VaultState.IDLE
                clearTemporaryData()
                if (success) "Entry '$savedLabel' has been encrypted and stored in your local vault. ✅" else "Sorry, there was an error saving your secret locally."
            }
            VaultState.AWAITING_RETRIEVE_LABEL -> {
                val label = input.trim()
                if (label.isBlank()) {
                    "Please tell me the label of the secret you want to retrieve."
                } else {
                    startRetrieval(label)
                }
            }
            VaultState.AWAITING_RETRIEVE_CHALLENGE -> {
                verifyAnswer(input)
            }
        }
    }

    /** Builds the authenticated vault listing on the IO dispatcher. */
    suspend fun listEntries(): String = withContext(Dispatchers.IO) {
        mutex.withLock { buildListMessage() }
    }

    /** Deletes a matching entry after the UI has authenticated the user. */
    suspend fun deleteEntryByLabel(label: String): String = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (label.isBlank()) return@withLock "What should I delete from the vault?"

            val entries = repository.getEntriesByLabel(label)
            when {
                entries.isEmpty() -> "I couldn't find anything labeled '$label' in your vault."
                entries.size == 1 -> {
                    if (repository.deleteEntry(entries[0].id)) {
                        "Deleted '${entries[0].label}' from your vault. 🗑️"
                    } else {
                        "I couldn't delete '${entries[0].label}'. The vault file could not be read safely."
                    }
                }
                else -> "I found multiple entries: ${entries.joinToString { it.label }}. Which one exactly?"
            }
        }
    }

    /** Clears temporary secrets and challenge state on sign-out. */
    fun resetSession() {
        state = VaultState.IDLE
        activeChallengeEntry = null
        currentQuestionIndex = 0
        lastInteractionTime = 0L
        clearTemporaryData()
    }

    /** Erases the entire local vault. Used only for account deletion. */
    suspend fun eraseAllData(): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            resetSession()
            repository.deleteAll()
        }
    }

    private fun clearTemporaryData() {
        tempLabel = ""
        tempCategory = "Secret"
        tempData = ""
        tempQuestion = ""
        isStoringImage = false
    }

    private fun buildListMessage(): String {
        val entries = repository.getAllEntries()
        return if (entries.isEmpty()) {
            "Your local vault is currently empty. 📭\n\nYou can store something by saying:\n\"Store **my wifi password** as **Home WiFi**\""
        } else {
            val grouped = entries.groupBy { it.category }
            val sb = StringBuilder("### 🔐 Your Vault Entries\n")
            grouped.toSortedMap().forEach { (cat, list) ->
                sb.append("\n**$cat**\n")
                list.forEach { sb.append("• ${it.label}\n") }
            }
            sb.append("\n\n*Tip: Say \"Show my [label]\" to unlock an entry.*")
            sb.toString()
        }
    }

    private fun guessCategory(input: String): String {
        return when {
            input.contains("password", ignoreCase = true) || input.contains("login", ignoreCase = true) -> "Password"
            input.contains("note", ignoreCase = true) || input.contains("memo", ignoreCase = true) -> "Note"
            input.contains("card", ignoreCase = true) || input.contains("visa", ignoreCase = true) -> "Card"
            input.contains("key", ignoreCase = true) || input.contains("api", ignoreCase = true) -> "API Key"
            input.contains("wifi", ignoreCase = true) -> "Network"
            isStoringImage -> "Image"
            else -> "Secret"
        }
    }

    suspend fun getSecretDirectly(label: String): String? = withContext(Dispatchers.IO) {
        val entries = repository.getEntriesByLabel(label)
        if (entries.isEmpty()) return@withContext null
        try {
            EncryptionManager.decrypt(entries.first().encryptedContent)
        } catch (_: Exception) {
            null
        }
    }

    private fun startRetrieval(label: String): String {
        val entries = repository.getEntriesByLabel(label)
        if (entries.isEmpty()) {
            return "I couldn't find any secret labeled '$label' in my local database."
        }
        activeChallengeEntry = entries.first()
        currentQuestionIndex = 0
        state = VaultState.AWAITING_RETRIEVE_CHALLENGE
        // Return a special prefix to trigger Biometric check if possible
        val question = activeChallengeEntry?.securityQuestions?.firstOrNull()?.question ?: ""
        return "TRIGGER_VAULT_RETRIEVE:${activeChallengeEntry?.label}|$question"
    }

    private fun verifyAnswer(answer: String): String {
        val entry = activeChallengeEntry ?: return "Error: No active challenge."
        val question = entry.securityQuestions.getOrNull(currentQuestionIndex)
        if (question == null) {
            state = VaultState.IDLE
            activeChallengeEntry = null
            clearTemporaryData()
            return "This entry has no security question left to verify."
        }

        val isValid = repository.verifyAnswer(answer, question.answerHash)

        return if (isValid) {
            // Transparently upgrade old unsalted SHA-256 hashes.
            if (repository.isLegacyHash(question.answerHash)) {
                repository.upgradeAnswerHash(entry.id, currentQuestionIndex, answer)
            }
            try {
                val decrypted = EncryptionManager.decrypt(entry.encryptedContent)
                state = VaultState.IDLE
                activeChallengeEntry = null
                clearTemporaryData()
                if (entry.isImage) {
                    "Correct! I've unlocked the image. (In a real implementation, I'd display the image from $decrypted now). Your photo is safe. 🖼️"
                } else {
                    "Correct! Your secret for '${entry.label}' is: $decrypted"
                }
            } catch (e: Exception) {
                state = VaultState.IDLE
                activeChallengeEntry = null
                clearTemporaryData()
                "Error decrypting data locally: ${e.message}"
            }
        } else {
            state = VaultState.IDLE
            activeChallengeEntry = null
            clearTemporaryData()
            "Wrong answer. Access denied. Your local data remains encrypted. 🔒"
        }
    }
}
