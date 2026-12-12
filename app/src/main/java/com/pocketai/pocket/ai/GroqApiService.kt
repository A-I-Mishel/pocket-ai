package com.pocketai.pocket.ai

import com.google.gson.annotations.SerializedName
import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.POST

interface GroqApiService {
    @POST("v1/chat/completions")
    suspend fun getChatCompletion(
        @Header("Authorization") apiKey: String,
        @Body request: GroqRequest
    ): GroqResponse
}

data class GroqRequest(
    @SerializedName("model")
    val model: String,
    @SerializedName("messages")
    val messages: List<GroqMessage>,
    @SerializedName("temperature")
    val temperature: Double = 1.0,
    @SerializedName("top_p")
    val topP: Double = 0.95,
    @SerializedName("max_tokens")
    val maxTokens: Int? = null,
    @SerializedName("stream")
    val stream: Boolean = false,
    @SerializedName("stream_options")
    val streamOptions: GroqStreamOptions? = null,
    @SerializedName("reasoning_effort")
    val reasoningEffort: String? = null,
)

data class GroqStreamOptions(
    @SerializedName("include_usage")
    val includeUsage: Boolean = true,
)

data class GroqMessage(
    @SerializedName("role")
    val role: String,
    @SerializedName("content")
    val content: Any
)

data class GroqResponse(
    @SerializedName("choices")
    val choices: List<Choice>,
    @SerializedName("usage")
    val usage: GroqUsage? = null,
)

data class GroqUsage(
    @SerializedName("prompt_tokens")
    val promptTokens: Int? = null,
    @SerializedName("completion_tokens")
    val completionTokens: Int? = null,
    @SerializedName("total_tokens")
    val totalTokens: Int? = null,
    @SerializedName("prompt_tokens_details")
    val promptTokensDetails: GroqPromptTokensDetails? = null,
)

data class GroqPromptTokensDetails(
    @SerializedName("cached_tokens")
    val cachedTokens: Int? = null,
)

data class Choice(
    @SerializedName("message")
    val message: GroqResponseMessage
)

data class GroqResponseMessage(
    @SerializedName("role")
    val role: String,
    @SerializedName("content")
    val content: String
)
