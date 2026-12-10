package com.pocketai.pocket.ai

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit

class GroqRepository(private val apiKey: String) {

    private companion object {
        // Groq retired llama-3.3-70b-versatile and the old vision preview.
        const val DEFAULT_TEXT_MODEL = "openai/gpt-oss-120b"
    }

    // Fix #11: Configure OkHttpClient with proper timeouts (AI responses can be slow)
    private val okHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            var request = chain.request()
            var response = chain.proceed(request)
            var tryCount = 0
            var delayMs = 1000L
            while (!response.isSuccessful && response.code == 429 && tryCount < 3) {
                tryCount++
                response.close()
                Thread.sleep(delayMs)
                delayMs *= 2
                response = chain.proceed(request)
            }
            response
        }
        .build()

    private val api: GroqApiService by lazy {
        Retrofit.Builder()
            .baseUrl("https://api.groq.com/openai/")
            .client(okHttpClient) // Fix #11: Attach the configured client
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(GroqApiService::class.java)
    }

    suspend fun getChatResponse(prompt: String, systemPrompt: String, model: String = DEFAULT_TEXT_MODEL): String =
        getChatResponseWithHistory(listOf(GroqMessage(role = "user", content = prompt)), systemPrompt, model)

    suspend fun getChatResponseWithHistory(
        messages: List<GroqMessage>,
        systemPrompt: String,
        model: String = DEFAULT_TEXT_MODEL
    ): String = withContext(Dispatchers.IO) {
        try {
            val allMessages = mutableListOf<GroqMessage>()
            allMessages.add(GroqMessage(role = "system", content = systemPrompt))
            allMessages.addAll(messages)

            val request = GroqRequest(
                model = model,
                messages = allMessages,
                temperature = 0.85,
                topP = 0.95
            )
            val response = api.getChatCompletion("Bearer $apiKey", request)
            response.choices.firstOrNull()?.message?.content ?: "No response from AI."
        } catch (e: Exception) {
            "Error: ${e.message}"
        }
    }
}
