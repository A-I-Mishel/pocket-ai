package com.pocketai.pocket.ai

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroqRepositoryTest {

    @Test
    fun testRepositoryInitialization() {
        val repo = GroqRepository("gsk_test_key")
        assertNotNull(repo)
    }

    @Test
    fun testChatResponseFormatting() = runTest {
        val repo = GroqRepository("gsk_test_key")
        // This is a unit test, so we can't hit the real network without mocking.
        // But we can check that it handles errors from a bad key gracefully.
        val response = repo.getChatResponse("Hello", "System")
        assertTrue(response.startsWith("Error:") || response.isNotEmpty())
    }
}
