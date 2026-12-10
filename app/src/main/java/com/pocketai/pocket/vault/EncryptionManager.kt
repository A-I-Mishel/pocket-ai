package com.pocketai.pocket.vault

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object EncryptionManager {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "PocketVaultKey"
    // Separate key aliases per data domain so a weakness in one does not
    // automatically expose another.
    private const val FILE_KEY_ALIAS = "PocketVaultFileKey"
    private const val CHAT_KEY_ALIAS = "PocketChatFileKey"
    private const val MEMORY_KEY_ALIAS = "PocketMemoryKey"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    init {
        generateKeyIfMissing(KEY_ALIAS)
        generateKeyIfMissing(FILE_KEY_ALIAS)
        generateKeyIfMissing(CHAT_KEY_ALIAS)
        generateKeyIfMissing(MEMORY_KEY_ALIAS)
    }

    private fun generateKeyIfMissing(alias: String) {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (!keyStore.containsAlias(alias)) {
            val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            val keyGenParameterSpec = KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
            keyGenerator.init(keyGenParameterSpec)
            keyGenerator.generateKey()
        }
    }

    private fun getSecretKey(alias: String): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return (keyStore.getEntry(alias, null) as KeyStore.SecretKeyEntry).secretKey
    }

    private fun encryptWithAlias(data: String, alias: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getSecretKey(alias))
        val iv = cipher.iv
        val encryptedData = cipher.doFinal(data.toByteArray(Charsets.UTF_8))
        val combined = iv + encryptedData
        return Base64.encodeToString(combined, Base64.DEFAULT)
    }

    private fun decryptWithAlias(encryptedBase64: String, alias: String): String {
        val combined = Base64.decode(encryptedBase64, Base64.DEFAULT)
        require(combined.size > 12) { "Invalid encrypted payload" }
        val iv = combined.sliceArray(0 until 12)
        val encryptedData = combined.sliceArray(12 until combined.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val spec = GCMParameterSpec(128, iv)
        cipher.init(Cipher.DECRYPT_MODE, getSecretKey(alias), spec)
        return String(cipher.doFinal(encryptedData), Charsets.UTF_8)
    }

    // Encrypts a single field value (e.g. vault secret content)
    fun encrypt(data: String): String = encryptWithAlias(data, KEY_ALIAS)

    // Decrypts a single field value
    fun decrypt(encryptedBase64: String): String = decryptWithAlias(encryptedBase64, KEY_ALIAS)

    // Encrypts the entire vault JSON file (protects metadata: labels, questions, timestamps)
    fun encryptVaultFile(jsonData: String): String = encryptWithAlias(jsonData, FILE_KEY_ALIAS)

    // Decrypts the entire vault JSON file
    fun decryptVaultFile(encryptedBase64: String): String =
        decryptWithAlias(encryptedBase64, FILE_KEY_ALIAS)

    // Chat history at rest
    fun encryptChatFile(jsonData: String): String = encryptWithAlias(jsonData, CHAT_KEY_ALIAS)

    fun decryptChatFile(encryptedBase64: String): String =
        decryptWithAlias(encryptedBase64, CHAT_KEY_ALIAS)

    // Long-term memory and mood summaries at rest
    fun encryptMemory(data: String): String = encryptWithAlias(data, MEMORY_KEY_ALIAS)

    fun decryptMemory(encryptedBase64: String): String =
        decryptWithAlias(encryptedBase64, MEMORY_KEY_ALIAS)
}
