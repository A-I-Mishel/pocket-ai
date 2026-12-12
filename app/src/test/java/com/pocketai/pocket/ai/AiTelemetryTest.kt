package com.pocketai.pocket.ai

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test

class AiTelemetryTest {

    @Before
    fun setUp() {
        AiTelemetry.clear()
    }

    @After
    fun tearDown() {
        AiTelemetry.clear()
    }

    @Test
    fun `summary aggregates tokens cache fallbacks and rate limits`() {
        AiTelemetry.record(
            AiTelemetryEvent(
                provider = "groq",
                model = "openai/gpt-oss-120b",
                intent = AiIntent.CHAT,
                success = true,
                firstTokenMs = 120,
                totalMs = 900,
                promptTokens = 100,
                completionTokens = 20,
                cachedTokens = 80,
            )
        )
        AiTelemetry.record(
            AiTelemetryEvent(
                provider = "gemini",
                model = "gemini-3.8-flash",
                intent = AiIntent.CHAT,
                success = false,
                fallback = true,
                totalMs = 500,
                promptTokens = 50,
                errorKind = "429",
                rateLimited = true,
            )
        )
        AiTelemetry.record(
            AiTelemetryEvent(
                provider = "groq",
                model = "openai/gpt-oss-120b",
                intent = AiIntent.DEVICE_ACTION,
                success = true,
                totalMs = 300,
                promptTokens = 10,
                completionTokens = 5,
                toolName = "open_app",
                toolSuccess = true,
            )
        )

        val summary = AiTelemetry.summary()
        assertEquals(3, summary.total)
        assertEquals(2, summary.successes)
        assertEquals(1, summary.fallbacks)
        assertEquals(160L, summary.promptTokens)
        assertEquals(25L, summary.completionTokens)
        assertEquals(80L, summary.cachedTokens)
        assertEquals(1, summary.rateLimitEvents)
        assertEquals(1, summary.toolCalls)
        assertEquals(1, summary.toolSuccesses)
        assertNotNull(summary.averageFirstTokenMs)
    }

    @Test
    fun `empty summary is all zero`() {
        val summary = AiTelemetry.summary()
        assertEquals(0, summary.total)
        assertEquals(0L, summary.cachedTokens)
        assertEquals(null, summary.averageFirstTokenMs)
    }

    @Test
    fun `token estimate rounds up and handles empty text`() {
        assertEquals(0, AiTelemetry.estimateTokens(""))
        assertEquals(1, AiTelemetry.estimateTokens("ab"))
        assertEquals(3, AiTelemetry.estimateTokens("123456789"))
    }

    @Test
    fun `event buffer keeps at most two hundred events`() {
        repeat(230) { index ->
            AiTelemetry.record(
                AiTelemetryEvent(
                    provider = "groq",
                    model = "m",
                    intent = AiIntent.CHAT,
                    success = true,
                    promptTokens = index,
                )
            )
        }
        assertEquals(200, AiTelemetry.snapshot().size)
        assertEquals(200, AiTelemetry.summary().total)
    }
}
