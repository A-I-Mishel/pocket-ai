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
    val model: String = GroqRepository.DEFAULT_TEXT_MODEL,
)

private data class GroqStreamChunk(
    @SerializedName("choices") val choices: List<GroqStreamChoice>? = null,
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
        const val DEFAULT_TEXT_MODEL = "openai/gpt-oss-120b"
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
    }

    // No blocking retry interceptor: retries happen in coroutine code below so
    // OkHttp worker threads are never parked with Thread.sleep.
    private val okHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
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
                    model = model,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isRetryable(e) || attempt >= MAX_RETRIES) throw e
                attempt++
                delay(retryDelayMs(attempt, e))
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
        )
        val json = gson.toJson(request)
        val httpRequest = Request.Builder()
            .url(BASE_URL + "v1/chat/completions")
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "text/event-stream")
            .post(json.toRequestBody("application/json".toMediaType()))
            .build()

        val output = StringBuilder()
        var attempt = 0
        while (true) {
            coroutineContext.ensureActive()
            var retryAfterMs: Long? = null
            var retryableStatus = false
            try {
                withContext(Dispatchers.IO) {
                    okHttpClient.newCall(httpRequest).execute().use { response ->
                        if (!response.isSuccessful) {
                            retryableStatus = response.code == 429 || response.code >= 500
                            retryAfterMs = response.headers["Retry-After"]?.toLongOrNull()?.let { it * 1000 }
                            throw IOException("Groq HTTP ${response.code}")
                        }
                        val source = response.body?.source()
                            ?: throw IOException("Empty Groq stream body")
                        while (true) {
                            coroutineContext.ensureActive()
                            val line = source.readUtf8Line() ?: break
                            if (!line.startsWith("data:")) continue
                            val token = parseStreamDelta(line.removePrefix("data:"), gson)
                            if (!token.isNullOrEmpty()) {
                                output.append(token)
                                onToken(token)
                            }
                        }
                    }
                }
                if (output.isEmpty()) throw IOException("Empty Groq stream")
                val text = output.toString()
                return GroqCompletion(
                    text = text,
                    promptTokens = estimatePromptTokens(allMessages),
                    completionTokens = AiTelemetry.estimateTokens(text),
                    model = model,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val canRetry = output.isEmpty() && attempt < MAX_RETRIES &&
                    (retryableStatus || isRetryable(e))
                if (!canRetry) throw e
                attempt++
                delay(retryAfterMs ?: retryDelayMs(attempt, e))
            }
        }
    }

    private fun estimatePromptTokens(messages: List<GroqMessage>): Int =
        messages.sumOf { AiTelemetry.estimateTokens(it.content?.toString().orEmpty()) }

    private fun isRetryable(error: Throwable): Boolean = when (error) {
        is HttpException -> error.code() == 429 || error.code() >= 500
        is IOException -> true
        else -> false
    }

    private fun retryDelayMs(attempt: Int, error: Throwable): Long {
        val retryAfterSeconds = (error as? HttpException)
            ?.response()?.headers()?.get("Retry-After")?.toLongOrNull()
        if (retryAfterSeconds != null) return retryAfterSeconds * 1000
        val backoff = 600L * (1L shl (attempt - 1).coerceAtLeast(0))
        return backoff + Random.nextLong(0, 250)
    }
}
