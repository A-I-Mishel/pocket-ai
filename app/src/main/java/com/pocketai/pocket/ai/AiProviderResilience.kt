package com.pocketai.pocket.ai

import retrofit2.HttpException
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/**
 * Provider returned an explicit rate-limit/quota response.
 *
 * Callers should not sleep through a long `Retry-After`: free-tier users
 * deserve an immediate fallback to the next model instead of a stalled turn.
 * The wait is remembered in [AiProviderHealth] and the model is skipped while
 * it cools down.
 */
class AiRateLimitedException(
    val provider: String,
    val model: String,
    val retryAfterMs: Long,
    cause: Throwable? = null,
) : IOException("$provider rate limited ($model)", cause)

/** Non-429 HTTP failure from a provider that does not use Retrofit. */
class GroqHttpException(
    val statusCode: Int,
    retryAfterMs: Long? = null,
) : IOException("Groq HTTP $statusCode") {
    val retryAfterMs: Long? = retryAfterMs
}

/**
 * Error classification shared by Groq and Gemini.
 *
 * Messages are inspected only to classify failures. Prompt text, completions,
 * screen contents, and API keys must never be logged from here.
 */
object AiProviderErrors {
    const val DEFAULT_COOLDOWN_MS = 60_000L
    const val MIN_COOLDOWN_MS = 5_000L
    const val MAX_COOLDOWN_MS = 15 * 60_000L

    private val retryDelayRegex =
        Regex("""retry(?:Delay)?"?\s*[:=]\s*"?([\d.]+)\s*s""", RegexOption.IGNORE_CASE)
    private val retryInRegex =
        Regex("""retry (?:in|after) ([\d.]+)\s*(?:s|sec|secs|seconds)\b""", RegexOption.IGNORE_CASE)
    private val retryAfterSecondsRegex =
        Regex("""retry-after[:\s]+(\d+)""", RegexOption.IGNORE_CASE)

    fun isRateLimit(error: Throwable): Boolean {
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < 6) {
            if (current is AiRateLimitedException) return true
            if (current is HttpException && current.code() == 429) return true
            if (current is GroqHttpException && current.statusCode == 429) return true
            val message = current.message.orEmpty()
            if (message.contains("429") ||
                message.contains("RESOURCE_EXHAUSTED", ignoreCase = true) ||
                message.contains("rate limit", ignoreCase = true) ||
                message.contains("quota exceeded", ignoreCase = true) ||
                message.contains("too many requests", ignoreCase = true)
            ) {
                return true
            }
            current = current.cause
            depth++
        }
        return false
    }

    /** Best-effort wait from headers or provider error text, in milliseconds. */
    fun retryAfterMs(error: Throwable, nowMs: Long = System.currentTimeMillis()): Long? {
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < 6) {
            if (current is AiRateLimitedException) return current.retryAfterMs
            if (current is GroqHttpException && current.retryAfterMs != null) {
                return current.retryAfterMs
            }
            if (current is HttpException) {
                val headers = current.response()?.headers()
                parseRetryAfterHeader(headers?.get("Retry-After"), nowMs)?.let { return it }
            }
            val message = current.message.orEmpty()
            parseRetryAfterText(message)?.let { return it }
            current = current.cause
            depth++
        }
        return null
    }

    /** Cooldown to apply for a rate-limited model/key. */
    fun cooldownMs(error: Throwable, nowMs: Long = System.currentTimeMillis()): Long =
        (retryAfterMs(error, nowMs) ?: DEFAULT_COOLDOWN_MS)
            .coerceIn(MIN_COOLDOWN_MS, MAX_COOLDOWN_MS)

    /**
     * True for failures that will not improve by trying another key of the
     * same model (bad request, invalid key, unknown model). 429 is excluded:
     * another key/model may still have free quota.
     */
    fun isPermanent(error: Throwable): Boolean {
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < 6) {
            if (current is GroqHttpException) {
                if (current.statusCode != 429 && current.statusCode in 400..499) return true
            }
            if (current is HttpException) {
                val code = current.code()
                if (code != 429 && code in 400..499) return true
            }
            val message = current.message.orEmpty()
            if (message.contains("API key not valid", ignoreCase = true) ||
                message.contains("API_KEY_INVALID", ignoreCase = true) ||
                message.contains("PERMISSION_DENIED", ignoreCase = true) ||
                message.contains("INVALID_ARGUMENT", ignoreCase = true) ||
                message.contains("model not found", ignoreCase = true) ||
                message.contains("unsupported model", ignoreCase = true)
            ) {
                return true
            }
            current = current.cause
            depth++
        }
        return false
    }

    fun isAuthFailure(error: Throwable): Boolean {
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < 6) {
            if (current is GroqHttpException && current.statusCode in setOf(401, 403)) return true
            if (current is HttpException && current.code() in setOf(401, 403)) return true
            val message = current.message.orEmpty()
            if (message.contains("API key not valid", ignoreCase = true) ||
                message.contains("API_KEY_INVALID", ignoreCase = true) ||
                message.contains("PERMISSION_DENIED", ignoreCase = true) ||
                message.contains("UNAUTHENTICATED", ignoreCase = true)
            ) {
                return true
            }
            current = current.cause
            depth++
        }
        return false
    }

    fun isModelNotFound(error: Throwable): Boolean {
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < 6) {
            if (current is GroqHttpException && current.statusCode == 404) return true
            if (current is HttpException && current.code() == 404) return true
            val message = current.message.orEmpty()
            if (message.contains("404") ||
                message.contains("model not found", ignoreCase = true) ||
                message.contains("unsupported model", ignoreCase = true)
            ) {
                return true
            }
            current = current.cause
            depth++
        }
        return false
    }

    private fun parseRetryAfterHeader(value: String?, nowMs: Long): Long? {
        val raw = value?.trim().orEmpty()
        if (raw.isEmpty()) return null
        raw.toLongOrNull()?.let { seconds -> return (seconds * 1000).coerceAtLeast(0) }
        return try {
            val target = ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME)
                .toInstant().toEpochMilli()
            (target - nowMs).coerceAtLeast(0)
        } catch (_: DateTimeParseException) {
            null
        }
    }

    private fun parseRetryAfterText(message: String): Long? {
        if (message.isBlank()) return null
        retryDelayRegex.find(message)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let {
            return (it * 1000).toLong().coerceAtLeast(0)
        }
        retryInRegex.find(message)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let {
            return (it * 1000).toLong().coerceAtLeast(0)
        }
        retryAfterSecondsRegex.find(message)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let {
            return (it * 1000).coerceAtLeast(0)
        }
        return null
    }
}

/**
 * In-memory circuit breaker for free-tier quotas.
 *
 * Keys are provider/model/key-index scoped so one exhausted Groq model does
 * not disable the rest of the ladder, and one exhausted Gemini key does not
 * disable the other configured project keys. State is intentionally volatile:
 * a process restart is a reasonable point to probe providers again.
 */
object AiProviderHealth {
    private val cooldowns = mutableMapOf<String, Long>()

    internal fun storageKey(provider: String, model: String?, keyIndex: Int?): String =
        buildString {
            append(provider.lowercase())
            model?.takeIf { it.isNotBlank() }?.let { append('/').append(it) }
            keyIndex?.let { append("#k").append(it) }
        }

    @Synchronized
    fun markRateLimited(
        provider: String,
        model: String? = null,
        keyIndex: Int? = null,
        retryAfterMs: Long? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): Long {
        val cooldown = (retryAfterMs ?: AiProviderErrors.DEFAULT_COOLDOWN_MS)
            .coerceIn(AiProviderErrors.MIN_COOLDOWN_MS, AiProviderErrors.MAX_COOLDOWN_MS)
        cooldowns[storageKey(provider, model, keyIndex)] = nowMs + cooldown
        return cooldown
    }

    /** Temporary circuit break for timeouts or server errors, not quota. */
    @Synchronized
    fun markCoolingDown(
        provider: String,
        model: String? = null,
        keyIndex: Int? = null,
        cooldownMs: Long = 30_000L,
        nowMs: Long = System.currentTimeMillis(),
    ): Long {
        val cooldown = cooldownMs.coerceIn(1_000L, AiProviderErrors.MAX_COOLDOWN_MS)
        cooldowns[storageKey(provider, model, keyIndex)] = nowMs + cooldown
        return cooldown
    }

    @Synchronized
    fun markSuccess(
        provider: String,
        model: String? = null,
        keyIndex: Int? = null,
    ) {
        cooldowns.remove(storageKey(provider, model, keyIndex))
    }

    @Synchronized
    fun remainingMs(
        provider: String,
        model: String? = null,
        keyIndex: Int? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): Long {
        val key = storageKey(provider, model, keyIndex)
        val until = cooldowns[key] ?: return 0L
        val remaining = until - nowMs
        if (remaining <= 0L) {
            cooldowns.remove(key)
            return 0L
        }
        return remaining
    }

    fun isCoolingDown(
        provider: String,
        model: String? = null,
        keyIndex: Int? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean = remainingMs(provider, model, keyIndex, nowMs) > 0L

    /** Shortest wait across all cooled-down models/keys, for user messaging. */
    @Synchronized
    fun shortestRemainingMs(nowMs: Long = System.currentTimeMillis()): Long {
        val iterator = cooldowns.entries.iterator()
        var shortest = Long.MAX_VALUE
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val remaining = entry.value - nowMs
            if (remaining <= 0L) {
                iterator.remove()
            } else if (remaining < shortest) {
                shortest = remaining
            }
        }
        return if (shortest == Long.MAX_VALUE) 0L else shortest
    }

    @Synchronized
    fun clear() = cooldowns.clear()
}
