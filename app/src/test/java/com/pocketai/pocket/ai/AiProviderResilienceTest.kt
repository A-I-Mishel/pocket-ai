package com.pocketai.pocket.ai

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class AiProviderResilienceTest {

    @After
    fun tearDown() {
        AiProviderHealth.clear()
    }

    @Test
    fun `rate limit classification covers status codes and provider text`() {
        assertTrue(AiProviderErrors.isRateLimit(GroqHttpException(429)))
        assertTrue(AiProviderErrors.isRateLimit(IOException("429 Too Many Requests")))
        assertTrue(AiProviderErrors.isRateLimit(RuntimeException("RESOURCE_EXHAUSTED: quota exceeded")))
        assertTrue(AiProviderErrors.isRateLimit(AiRateLimitedException("gemini", "flash", 10_000)))
        assertFalse(AiProviderErrors.isRateLimit(IOException("connection reset")))
        assertFalse(AiProviderErrors.isRateLimit(RuntimeException("400 invalid argument")))
    }

    @Test
    fun `retry wait comes from exception or provider message`() {
        assertEquals(
            42_000L,
            AiProviderErrors.retryAfterMs(AiRateLimitedException("gemini", "flash", 42_000)),
        )
        assertEquals(
            30_000L,
            AiProviderErrors.retryAfterMs(GroqHttpException(429, 30_000)),
        )
        assertEquals(
            35_000L,
            AiProviderErrors.retryAfterMs(RuntimeException("""{"retryDelay":"35s"}""")),
        )
        assertEquals(
            60_000L,
            AiProviderErrors.retryAfterMs(RuntimeException("Please retry in 60 seconds")),
        )
        assertEquals(
            30_000L,
            AiProviderErrors.retryAfterMs(RuntimeException("retry-after: 30")),
        )
    }

    @Test
    fun `cooldown is clamped to sane bounds`() {
        assertEquals(
            AiProviderErrors.MIN_COOLDOWN_MS,
            AiProviderErrors.cooldownMs(AiRateLimitedException("groq", "m", 0)),
        )
        assertEquals(
            AiProviderErrors.MAX_COOLDOWN_MS,
            AiProviderErrors.cooldownMs(AiRateLimitedException("groq", "m", 60 * 60_000)),
        )
    }

    @Test
    fun `auth and model-not-found are permanent but 429 is not`() {
        assertTrue(AiProviderErrors.isAuthFailure(GroqHttpException(401)))
        assertTrue(AiProviderErrors.isAuthFailure(RuntimeException("API key not valid")))
        assertTrue(AiProviderErrors.isAuthFailure(RuntimeException("PERMISSION_DENIED")))
        assertFalse(AiProviderErrors.isAuthFailure(GroqHttpException(429)))

        assertTrue(AiProviderErrors.isModelNotFound(RuntimeException("model not found")))
        assertTrue(AiProviderErrors.isModelNotFound(GroqHttpException(404)))
        assertTrue(AiProviderErrors.isPermanent(GroqHttpException(400)))
        assertFalse(AiProviderErrors.isPermanent(GroqHttpException(429)))
    }

    @Test
    fun `cooldown is scoped to one model and one key`() {
        AiProviderHealth.markRateLimited(
            provider = "groq",
            model = "openai/gpt-oss-120b",
            retryAfterMs = 30_000,
            nowMs = 1_000,
        )
        assertTrue(AiProviderHealth.isCoolingDown("groq", "openai/gpt-oss-120b", nowMs = 2_000))
        assertFalse(AiProviderHealth.isCoolingDown("groq", "openai/gpt-oss-20b", nowMs = 2_000))
        assertEquals(
            29_000L,
            AiProviderHealth.remainingMs("groq", "openai/gpt-oss-120b", nowMs = 2_000),
        )
        assertEquals(
            0L,
            AiProviderHealth.remainingMs("groq", "openai/gpt-oss-120b", nowMs = 31_000),
        )
        assertFalse(AiProviderHealth.isCoolingDown("groq", "openai/gpt-oss-120b", nowMs = 31_000))

        AiProviderHealth.markRateLimited("gemini", "gemini-3.8-flash", keyIndex = 1, nowMs = 1_000)
        assertTrue(AiProviderHealth.isCoolingDown("gemini", "gemini-3.8-flash", 1, nowMs = 2_000))
        assertFalse(AiProviderHealth.isCoolingDown("gemini", "gemini-3.8-flash", 0, nowMs = 2_000))
    }

    @Test
    fun `success clears cooldown and shortest wait reports the soonest key`() {
        AiProviderHealth.markRateLimited("gemini", "flash", keyIndex = 0, retryAfterMs = 50_000, nowMs = 1_000)
        AiProviderHealth.markRateLimited("gemini", "flash", keyIndex = 1, retryAfterMs = 20_000, nowMs = 1_000)
        assertEquals(20_000L, AiProviderHealth.shortestRemainingMs(nowMs = 1_000))

        AiProviderHealth.markSuccess("gemini", "flash", keyIndex = 1)
        assertEquals(50_000L, AiProviderHealth.shortestRemainingMs(nowMs = 1_000))
    }

    @Test
    fun `temporary server cooling is independent from quota cooldown`() {
        AiProviderHealth.markCoolingDown("groq", "openai/gpt-oss-120b", cooldownMs = 15_000, nowMs = 5_000)
        assertTrue(AiProviderHealth.isCoolingDown("groq", "openai/gpt-oss-120b", nowMs = 10_000))
        assertFalse(AiProviderHealth.isCoolingDown("groq", "openai/gpt-oss-120b", nowMs = 21_000))
    }

    @Test
    fun groqModelLadderKeepsPrimaryFirstAndHasNoDuplicates() {
        assertEquals(GroqRepository.DEFAULT_TEXT_MODEL, GroqRepository.TEXT_MODEL_LADDER.first())
        assertTrue(GroqRepository.LIGHTWEIGHT_TEXT_MODEL in GroqRepository.TEXT_MODEL_LADDER)
        assertEquals(
            GroqRepository.TEXT_MODEL_LADDER.size,
            GroqRepository.TEXT_MODEL_LADDER.distinct().size,
        )
    }

    @Test
    fun `reasoning effort is low only for structured gpt-oss turns`() {
        assertEquals(
            "low",
            GroqRepository.reasoningEffortFor(AiIntent.DEVICE_ACTION, GroqRepository.DEFAULT_TEXT_MODEL),
        )
        assertEquals(
            "low",
            GroqRepository.reasoningEffortFor(AiIntent.INTERNAL, GroqRepository.LIGHTWEIGHT_TEXT_MODEL),
        )
        assertEquals(null, GroqRepository.reasoningEffortFor(AiIntent.CHAT, GroqRepository.DEFAULT_TEXT_MODEL))
        assertEquals(
            null,
            GroqRepository.reasoningEffortFor(AiIntent.DEVICE_ACTION, GroqRepository.LAST_RESORT_TEXT_MODEL),
        )
    }

    @Test
    fun `stream usage chunk exposes prompt completion and cached tokens`() {
        val payload = """
            {"choices":[],"usage":{"prompt_tokens":120,"completion_tokens":8,
            "prompt_tokens_details":{"cached_tokens":96}}}
        """.trimIndent()
        val usage = GroqRepository.parseStreamUsage(payload)
        assertEquals(120, usage?.promptTokens ?: -1)
        assertEquals(8, usage?.completionTokens ?: -1)
        assertEquals(96, usage?.promptTokensDetails?.cachedTokens ?: -1)
    }

    @Test
    fun `empty and done stream payloads have no usage`() {
        assertEquals(null, GroqRepository.parseStreamUsage(""))
        assertEquals(null, GroqRepository.parseStreamUsage("[DONE]"))
        assertEquals(null, GroqRepository.parseStreamUsage("""{"choices":[{"delta":{"content":"hi"}}]}"""))
    }
}
