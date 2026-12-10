package com.pocketai.pocket

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageSerializationTest {

    private val gson = Gson()

    @Test
    fun roundTripPreservesAllFields() {
        val original = Message(
            text = "hello pocket",
            isUser = true,
            timestamp = 1_700_000_000_000L,
            imageUriString = "content://media/external/images/1",
            isEphemeral = false
        )
        val json = gson.toJson(original)
        val restored: Message = gson.fromJson(json, object : TypeToken<Message>() {}.type)
        assertEquals(original, restored)
    }

    @Test
    fun serializedNamesAreStable() {
        // Chat history on disk depends on these names; R8 keeps them via
        // @SerializedName. If a rename happens, old histories break.
        val json = gson.toJson(
            Message(text = "hi", isUser = false, timestamp = 42L, isEphemeral = true)
        )
        assertTrue(json.contains("\"text\":\"hi\""))
        assertTrue(json.contains("\"isUser\":false"))
        assertTrue(json.contains("\"timestamp\":42"))
        assertTrue(json.contains("\"isEphemeral\":true"))
    }

    @Test
    fun ephemeralDefaultsToFalse() {
        val message = Message(text = "persisted", isUser = false)
        assertFalse(message.isEphemeral)
        assertEquals(null, message.imageUriString)
    }
}
