package com.pocketai.pocket.ai

import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlin.random.Random

data class GroqCompletion(
    val text: String,
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val cachedTokens: Int = 0,
    val model: String = GroqRepository.DEFAULT_TEXT_MODEL,
)

private data class GroqStreamChunk(
    @SerializedName("choices") val choices: List<GroqStreamChoice>? = null,
    @SerializedName("usage") val usage: GroqUsage? = null,
)

private data class GroqStreamChoice(
    @SerializedName("delta") val delta: GroqStreamDelta? = null,
)

private data class GroqStreamDelta(
    @SerializedName("content") val content: String? = null,
)

class GroqRepository(private val apiKey: String) {

    companion object {
        // Groq retired llama-3.3-70b-versatile and the old vision preview.
        // The ladder uses separate free-tier quotas and prompt caching on the
        // gpt-oss models; qwen is the last Groq resort before Gemini.
        const val DEFAULT_TEXT_MODEL = "openai/gpt-oss-120b"
        const val LIGHTWEIGHT_TEXT_MODEL = "openai/gpt-oss-20b"
        const val LAST_RESORT_TEXT_MODEL = "qwen/qwen3.8-27b"
        val TEXT_MODEL_LADDER = listOf(
            DEFAULT_TEXT_MODEL,
            LIGHTWEIGHT_TEXT_MODEL,
            LAST_RESORT_TEXT_MODEL,
        )

        /**
         * gpt-oss exposes a reasoning budget. Device actions and memory
         * extraction are short, structured turns; "low" keeps ACTION output
         * correct while cutting latency and completion tokens. Chat keeps the
         * provider default for answer quality; qwen rejects this parameter.
         */
        internal fun reasoningEffortFor(intent: AiIntent, model: String): String? =
            if (intent != AiIntent.CHAT && model.startsWith("openai/gpt-oss")) "low" else null
        private const val BASE_URL = "https://api.groq.com/openai/"
        private const val MAX_RETRIES = 3

        /** Extracts the text delta from one SSE `data:` payload, if present. */
        internal fun parseStreamDelta(dataPayload: String, gson: Gson = Gson()): String? {
            val payload = dataPayload.trim()
            if (payload.isEmpty() || payload == "[DONE]") return null
            return runCatching {
                gson.fromJson(payload, GroqStreamChunk::class.java)
                    ?.choices?.firstOrNull()?.delta?.content
            }.getOrNull()
        }

        /** Extracts the final usage chunk when `stream_options.include_usage` is set. */
        internal fun parseStreamUsage(dataPayload: String, gson: Gson = Gson()): GroqUsage? {
            val payload = dataPayload.trim()
            if (payload.isEmpty() || payload == "[DONE]") return null
            return runCatching {
                gson.fromJson(payload, GroqStreamChunk::class.java)?.usage
            }.getOrNull()
        }
    }

    // No blocking retry interceptor: retries happen in coroutine code below so
    // OkHttp worker threads are never parked with Thread.sleep.
    private val okHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        // Bounds blocking `execute()` streams too, not just suspend calls.
        .callTimeout(60, TimeUnit.SECONDS)
        .build()

    private val gson = Gson()

    private val api: GroqApiService by lazy {
        Retrofit.Builder()
            .baseUrl(BASE_URL)
            .client(okHttpClient)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(GroqApiService::class.java)
    }

    suspend fun getChatResponse(prompt: String, systemPrompt: String, model: String = DEFAULT_TEXT_MODEL): String =
        getChatResponseWithHistory(listOf(GroqMessage(role = "user", content = prompt)), systemPrompt, model)

    suspend fun getChatResponseWithHistory(
        messages: List<GroqMessage>,
        systemPrompt: String,
        model: String = DEFAULT_TEXT_MODEL,
    ): String = try {
        completeWithHistory(messages, systemPrompt, PromptBuilder.generationProfile(AiIntent.CHAT), model).text
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        "Error: ${e.message}"
    }

    /** Non-streaming completion with intent-specific generation limits and retry/backoff. */
    suspend fun completeWithHistory(
        messages: List<GroqMessage>,
        systemPrompt: String,
        profile: GenerationProfile,
        model: String = DEFAULT_TEXT_MODEL,
        reasoningEffort: String? = null,
    ): GroqCompletion {
        val allMessages = mutableListOf(GroqMessage(role = "system", content = systemPrompt))
        allMessages.addAll(messages)
        val request = GroqRequest(
            model = model,
            messages = allMessages,
            temperature = profile.temperature,
            topP = profile.topP,
            maxTokens = profile.maxTokens,
            stream = false,
            reasoningEffort = reasoningEffort,
        )

        var attempt = 0
        while (true) {
            try {
                val response = withContext(Dispatchers.IO) { api.getChatCompletion("Bearer $apiKey", request) }
                val text = response.choices.firstOrNull()?.message?.content ?: "No response from AI."
                return GroqCompletion(
                    text = text,
                    promptTokens = response.usage?.promptTokens ?: estimatePromptTokens(allMessages),
                    completionTokens = response.usage?.completionTokens ?: AiTelemetry.estimateTokens(text),
                    cachedTokens = response.usage?.promptTokensDetails?.cachedTokens ?: 0,
                    model = model,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A 429 is a quota signal, not a transient blip. Sleeping for a
                // provider-supplied Retry-After can freeze the user's turn for
                // minutes; hand control back so the model ladder can fall back.
                if (AiProviderErrors.isRateLimit(e)) {
                    throw AiRateLimitedException(
                        provider = "groq",
                        model = model,
                        retryAfterMs = AiProviderErrors.cooldownMs(e),
                        cause = e,
                    )
                }
                if (!isRetryable(e) || attempt >= MAX_RETRIES) throw e
                attempt++
                delay(retryDelayMs(attempt))
            }
        }
    }

    /**
     * Streams a Groq chat completion as SSE deltas.
     *
     * Retries only before the first token has been emitted; once partial text
     * is visible to the UI, a retry would duplicate output, so failures are
     * surfaced to the caller's fallback path instead.
     */
    suspend fun streamChatWithHistory(
        messages: List<GroqMessage>,
        systemPrompt: String,
        profile: GenerationProfile,
        model: String = DEFAULT_TEXT_MODEL,
        reasoningEffort: String? = null,
        onToken: suspend (String) -> Unit,
    ): GroqCompletion {
        val allMessages = mutableListOf(GroqMessage(role = "system", content = systemPrompt))
        allMessages.addAll(messages)
        val request = GroqRequest(
            model = model,
            messages = allMessages,
            temperature = profile.temperature,
            topP = profile.topP,
            maxTokens = profile.maxTokens,
            stream = true,
            streamOptions = GroqStreamOptions(includeUsage = true),
            reasoningEffort = reasoningEffort,
        )
        val json = gson.toJson(request)
        val httpRequest = Request.Builder()
            .url(BASE_URL + "v1/chat/completions")
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "text/event-stream")
            .post(json.toRequestBody("application/json".toMediaType()))
            .build()

        val output = StringBuilder()
        var streamUsage: GroqUsage? = null
        var attempt = 0
        while (true) {
            coroutineContext.ensureActive()
            try {
                withContext(Dispatchers.IO) {
                    okHttpClient.newCall(httpRequest).execute().use { response ->
                        if (!response.isSuccessful) {
                            val retryAfterMs = response.headers["Retry-After"]
                                ?.toLongOrNull()?.let { it * 1000 }
                            throw GroqHttpException(response.code, retryAfterMs)
                        }
                        val source = response.body?.source()
                            ?: throw IOException("Empty Groq stream body")
                        while (true) {
                            coroutineContext.ensureActive()
                            val line = source.readUtf8Line() ?: break
                            if (!line.startsWith("data:")) continue
                            val payload = line.removePrefix("data:")
                            val token = parseStreamDelta(payload, gson)
                            if (!token.isNullOrEmpty()) {
                                output.append(token)
                                onToken(token)
                            }
                            parseStreamUsage(payload, gson)?.let { streamUsage = it }
                        }
                    }
                }
                if (output.isEmpty()) throw IOException("Empty Groq stream")
                val text = output.toString()
                return GroqCompletion(
                    text = text,
                    promptTokens = streamUsage?.promptTokens ?: estimatePromptTokens(allMessages),
                    completionTokens = streamUsage?.completionTokens ?: AiTelemetry.estimateTokens(text),
                    cachedTokens = streamUsage?.promptTokensDetails?.cachedTokens ?: 0,
                    model = model,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Same policy as non-streaming: never park the turn on a
                // 429 Retry-After, let the caller try the next model/key.
                if (AiProviderErrors.isRateLimit(e)) {
                    throw AiRateLimitedException(
                        provider = "groq",
                        model = model,
                        retryAfterMs = AiProviderErrors.cooldownMs(e),
                        cause = e,
                    )
                }
                // Retry only before any token is visible to the UI, otherwise
                // a second stream would duplicate text in the placeholder.
                val canRetry = output.isEmpty() && attempt < MAX_RETRIES && isRetryable(e)
                if (!canRetry) throw e
                attempt++
                delay(retryDelayMs(attempt))
            }
        }
    }

    private fun estimatePromptTokens(messages: List<GroqMessage>): Int =
        messages.sumOf { AiTelemetry.estimateTokens(it.content?.toString().orEmpty()) }

    private fun isRetryable(error: Throwable): Boolean = when (error) {
        is AiRateLimitedException -> false
        is GroqHttpException -> error.statusCode >= 500
        is HttpException -> error.code() >= 500
        is IOException -> true
        else -> false
    }

    /**
     * In-turn retries are capped at 1.5s. Longer waits belong to the model
     * ladder/cooldown path, not to a frozen chat turn.
     */
    private fun retryDelayMs(attempt: Int): Long {
        val backoff = 600L * (1L shl (attempt - 1).coerceAtLeast(0))
        return (backoff + Random.nextLong(0, 250)).coerceAtMost(1_500L)
    }
}
