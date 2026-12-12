package com.pocketai.pocket.ai

/**
 * Privacy-safe AI performance telemetry.
 *
 * Events deliberately contain only provider/model/intent, token estimates,
 * timings, and tool outcomes. Prompt text, completions, screen contents,
 * vault data, and API keys must never be added here.
 */
data class AiTelemetryEvent(
    val provider: String,
    val model: String,
    val intent: AiIntent,
    val success: Boolean,
    val fallback: Boolean = false,
    val firstTokenMs: Long? = null,
    val totalMs: Long = 0L,
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val cachedTokens: Int = 0,
    val toolName: String? = null,
    val toolSuccess: Boolean? = null,
    val errorKind: String? = null,
    val rateLimited: Boolean = false,
)

data class AiTelemetrySummary(
    val total: Int = 0,
    val successes: Int = 0,
    val fallbacks: Int = 0,
    val promptTokens: Long = 0L,
    val completionTokens: Long = 0L,
    val cachedTokens: Long = 0L,
    val averageTotalMs: Long = 0L,
    val averageFirstTokenMs: Long? = null,
    val toolCalls: Int = 0,
    val toolSuccesses: Int = 0,
    val rateLimitEvents: Int = 0,
)

object AiTelemetry {
    private const val MAX_EVENTS = 200
    private val events = ArrayDeque<AiTelemetryEvent>()

    fun estimateTokens(text: String): Int = if (text.isEmpty()) 0 else (text.length + 3) / 4

    @Synchronized
    fun record(event: AiTelemetryEvent) {
        events.addLast(event)
        while (events.size > MAX_EVENTS) events.removeFirst()
    }

    @Synchronized
    fun snapshot(): List<AiTelemetryEvent> = events.toList()

    @Synchronized
    fun summary(): AiTelemetrySummary {
        if (events.isEmpty()) return AiTelemetrySummary()
        val firstTokenTimings = events.mapNotNull { it.firstTokenMs }
        val positiveTotalTimings = events.map { it.totalMs }.filter { it > 0 }
        val toolEvents = events.filter { it.toolName != null }
        return AiTelemetrySummary(
            total = events.size,
            successes = events.count { it.success },
            fallbacks = events.count { it.fallback },
            promptTokens = events.sumOf { it.promptTokens.toLong() },
            completionTokens = events.sumOf { it.completionTokens.toLong() },
            cachedTokens = events.sumOf { it.cachedTokens.toLong() },
            averageTotalMs = if (positiveTotalTimings.isEmpty()) 0L else positiveTotalTimings.sum() / positiveTotalTimings.size,
            averageFirstTokenMs = firstTokenTimings.takeIf { it.isNotEmpty() }?.let { it.sum() / it.size },
            toolCalls = toolEvents.size,
            toolSuccesses = toolEvents.count { it.toolSuccess == true },
            rateLimitEvents = events.count { it.rateLimited },
        )
    }

    @Synchronized
    fun clear() = events.clear()
}
