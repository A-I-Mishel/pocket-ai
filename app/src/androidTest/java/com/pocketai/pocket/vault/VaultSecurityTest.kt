package com.pocketai.pocket.vault

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
class VaultSecurityTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val repository = VaultRepository(context)
    private val vaultFile = File(context.filesDir, "pocket_vault.json")

    @Before
    fun setUp() {
        repository.deleteAll()
    }

    @After
    fun tearDown() {
        repository.deleteAll()
    }

    @Test
    fun encryptionRoundTripsEveryDomain() {
        val secret = "correct horse battery staple"
        assertEquals(secret, EncryptionManager.decrypt(EncryptionManager.encrypt(secret)))
        assertEquals(secret, EncryptionManager.decryptVaultFile(EncryptionManager.encryptVaultFile(secret)))
        assertEquals(secret, EncryptionManager.decryptChatFile(EncryptionManager.encryptChatFile(secret)))
        assertEquals(secret, EncryptionManager.decryptMemory(EncryptionManager.encryptMemory(secret)))
    }

    @Test
    fun ciphertextDoesNotContainPlaintext() {
        val secret = "my-bank-password-123"
        val encrypted = EncryptionManager.encrypt(secret)
        assertFalse(encrypted.contains(secret))
        assertFalse(encrypted.contains("password"))
    }

    @Test
    fun domainsUseSeparateKeys() {
        val secret = "domain isolation check"
        val memoryCiphertext = EncryptionManager.encryptMemory(secret)
        try {
            EncryptionManager.decryptChatFile(memoryCiphertext)
            fail("Cross-domain decryption must fail")
        } catch (_: Exception) {
            // Expected: different Keystore alias.
        }
    }

    @Test
    fun answerHashingIsSaltedPbkdf2AndVerifies() {
        val hash1 = repository.hashAnswer("Answer42")
        val hash2 = repository.hashAnswer("Answer42")
        assertFalse(hash1 == hash2) // random salt per hash
        assertFalse(repository.isLegacyHash(hash1))
        assertTrue(repository.verifyAnswer("Answer42", hash1))
        assertTrue(repository.verifyAnswer("  answer42  ", hash1)) // trimmed + case-insensitive
        assertFalse(repository.verifyAnswer("wrong", hash1))
        assertFalse(repository.verifyAnswer("Answer42", "pbkdf2\$bad"))
        assertFalse(repository.verifyAnswer("Answer42", ""))
    }

    @Test
    fun vaultFileIsEncryptedAtRestAndEntriesRoundTrip() {
        val secret = "vault-secret-value"
        val saved = repository.saveEntry(
            label = "EmailLogin",
            plainText = secret,
            questions = listOf(
                SecurityQuestion(question = "Pet?", answerHash = repository.hashAnswer("rex"))
            )
        )
        assertTrue(saved)

        val raw = vaultFile.readText()
        assertFalse("label must not be readable at rest", raw.contains("EmailLogin"))
        assertFalse("secret must not be readable at rest", raw.contains(secret))

        val entries = repository.getEntriesByLabel("emaillogin")
        assertEquals(1, entries.size)
        assertEquals(secret, EncryptionManager.decrypt(entries.single().encryptedContent))
        assertTrue(repository.verifyAnswer("rex", entries.single().securityQuestions.single().answerHash))
    }

    @Test
    fun deleteAllWipesVaultFile() {
        assertTrue(repository.saveEntry("Label", "data", emptyList()))
        assertTrue(vaultFile.exists())
        assertTrue(repository.deleteAll())
        assertFalse(vaultFile.exists())
        assertTrue(repository.getAllEntries().isEmpty())
    }

    @Test
    fun legacyHashIsUpgradedToPbkdf2() {
        val legacyHash = legacySha256Hex("rex")
        assertTrue(repository.isLegacyHash(legacyHash))
        assertTrue(repository.verifyAnswer("Rex", legacyHash)) // legacy verify, case-insensitive

        assertTrue(
            repository.saveEntry(
                label = "Legacy",
                plainText = "data",
                questions = listOf(SecurityQuestion(question = "Pet?", answerHash = legacyHash))
            )
        )
        val entry = repository.getAllEntries().single()
        assertTrue(repository.upgradeAnswerHash(entry.id, 0, "rex"))

        val upgraded = repository.getAllEntries().single().securityQuestions.single().answerHash
        assertFalse(repository.isLegacyHash(upgraded))
        assertTrue(repository.verifyAnswer("rex", upgraded))
    }

    private fun legacySha256Hex(answer: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val hashBytes = digest.digest(answer.trim().lowercase().toByteArray(Charsets.UTF_8))
        return hashBytes.joinToString("") { "%02x".format(it) }
    }
}
