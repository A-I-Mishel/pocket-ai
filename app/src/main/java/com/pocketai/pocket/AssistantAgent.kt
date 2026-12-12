package com.pocketai.pocket

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.pocketai.pocket.ai.AiIntent
import com.pocketai.pocket.ai.AiProviderErrors
import com.pocketai.pocket.ai.AiProviderHealth
import com.pocketai.pocket.ai.AiTelemetry
import com.pocketai.pocket.ai.AiTelemetryEvent
import com.pocketai.pocket.ai.ContextTurn
import com.pocketai.pocket.ai.ConversationContextBuilder
import com.pocketai.pocket.ai.GenerationProfile
import com.pocketai.pocket.ai.GroqHttpException
import com.pocketai.pocket.ai.GroqRepository
import com.pocketai.pocket.ai.IntentRouter
import com.pocketai.pocket.ai.PromptBuilder
import com.pocketai.pocket.ai.ToolRouter
import com.pocketai.pocket.phonecontrol.PhoneActionManager
import com.pocketai.pocket.security.ActionPolicy
import com.google.ai.client.generativeai.GenerativeModel
import com.google.ai.client.generativeai.type.FunctionResponsePart
import com.google.ai.client.generativeai.type.Schema
import com.google.ai.client.generativeai.type.Tool
import com.google.ai.client.generativeai.type.UsageMetadata
import com.google.ai.client.generativeai.type.content
import com.google.ai.client.generativeai.type.defineFunction
import com.google.ai.client.generativeai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

class AssistantAgent(
    private val geminiApiKeys: List<String>,
    groqApiKey: String,
    private val systemPrompt: String,
    private val memoryManager: com.pocketai.pocket.ai.MemoryManager,
    private val actionPrompt: String = "",
) {
    private val groqRepository = GroqRepository(groqApiKey)
    private val localIntelligence = com.pocketai.pocket.ai.LocalIntelligence()

    private companion object {
        const val GROQ_STREAM_TIMEOUT_MS = 60_000L
        const val GROQ_COMPLETION_TIMEOUT_MS = 30_000L
        const val GROQ_SERVER_COOLDOWN_MS = 15_000L
        const val GEMINI_ATTEMPT_TIMEOUT_MS = 75_000L
        const val GEMINI_TOTAL_BUDGET_MS = 100_000L
        const val GEMINI_MODEL_COOLDOWN_MS = 20_000L
        const val GEMINI_KEY_COOLDOWN_MS = 10 * 60_000L
        const val RETIRED_MODEL_COOLDOWN_MS = 10 * 60_000L
        val GEMINI_CHAT_MODEL_LADDER = listOf("gemini-3.8-flash", "gemini-3.5-flash-lite")
    }

    /**
     * Free-tier downgrade ladder. Each Groq model has its own quota, so a
     * rate-limited primary can fall back to a lighter model before leaving the
     * provider. Device actions skip qwen because Gemini's real function
     * calling is safer than text-parsed actions when the primary fails.
     */
    private fun groqModelLadder(intent: AiIntent): List<String> = when (intent) {
        AiIntent.CHAT -> GroqRepository.TEXT_MODEL_LADDER
        AiIntent.DEVICE_ACTION -> listOf(
            GroqRepository.DEFAULT_TEXT_MODEL,
            GroqRepository.LIGHTWEIGHT_TEXT_MODEL,
        )
        AiIntent.INTERNAL -> listOf(
            GroqRepository.LIGHTWEIGHT_TEXT_MODEL,
            GroqRepository.DEFAULT_TEXT_MODEL,
        )
    }

    /**
     * Flash-Lite answers the real action prompt correctly in about a second;
     * Flash's thinking mode took 75.5s on the same request, close to the 75s
     * attempt timeout. Actions therefore try Lite first, while chat and vision
     * keep the more capable Flash tier as the primary fallback.
     */
    private fun geminiModelLadder(intent: AiIntent): List<String> = when (intent) {
        AiIntent.DEVICE_ACTION ->
            listOf("gemini-3.5-flash-lite", "gemini-3.8-flash")
        else -> GEMINI_CHAT_MODEL_LADDER
    }

    /**
     * PDFBox resource initialization is expensive, so the document parser is
     * created lazily and only when a file is actually attached.
     */
    @Volatile
    private var documentManager: com.pocketai.pocket.ai.DocumentManager? = null

    private fun documentManager(context: Context): com.pocketai.pocket.ai.DocumentManager =
        documentManager ?: com.pocketai.pocket.ai.DocumentManager(context.applicationContext)
            .also { documentManager = it }

    private fun buildSystemInstruction(intent: AiIntent, query: String): String {
        if (intent == AiIntent.INTERNAL) {
            return "You are a helpful AI assistant performing an internal task. Be concise and accurate."
        }
        val basePrompt = if (intent == AiIntent.DEVICE_ACTION) actionPrompt else systemPrompt
        return PromptBuilder.build(
            basePrompt = basePrompt,
            insights = memoryManager.getUserInsights(),
            moodSummaries = memoryManager.getMoodSummary(),
            query = query,
            intent = intent,
        )
    }

    private fun isImage(context: Context, uri: Uri): Boolean {
        val mimeType = context.contentResolver.getType(uri) ?: return false
        return mimeType.startsWith("image/")
    }

    private val allToolFunctions = listOf(
            defineFunction(
                name = "get_screen_info",
                description = "Get the text contents and clickable elements of the current screen to understand what the user is looking at.",
                parameters = listOf()
            ),
            defineFunction(
                name = "click_element",
                description = "Click on a UI element (button, link, etc.) that contains the specified text.",
                parameters = listOf(Schema.str("text", "The exact text or content description of the element to click."))
            ),
            defineFunction(
                name = "click_node",
                description = "Click a screen element by the node ID from the most recent get_screen_info graph (for example n7). Prefer this over click_element when an ID is available.",
                parameters = listOf(Schema.str("id", "The graph node ID to click, such as n7."))
            ),
            defineFunction(
                name = "type_text",
                description = "Type text into the currently focused input field.",
                parameters = listOf(Schema.str("text", "The text to type."))
            ),
            defineFunction(
                name = "go_home",
                description = "Go back to the Android home screen.",
                parameters = listOf()
            ),
            defineFunction(
                name = "open_app",
                description = "Open a specific application by its name.",
                parameters = listOf(Schema.str("app_name", "The name of the application to open."))
            ),
            defineFunction(
                name = "open_url",
                description = "Open a URL in the web browser.",
                parameters = listOf(Schema.str("url", "The full URL to open."))
            ),
            defineFunction(
                name = "copy_text",
                description = "Copy text to the device clipboard.",
                parameters = listOf(Schema.str("text", "The text to copy."))
            ),
            defineFunction(
                name = "paste_text",
                description = "Paste text from the clipboard into the focused field.",
                parameters = listOf()
            ),
            defineFunction(
                name = "add_calendar_event",
                description = "Add an event to the device calendar.",
                parameters = listOf(
                    Schema.str("title", "The title of the event."),
                    Schema.str("description", "A brief description of the event."),
                    Schema.str("start_time", "The start time in milliseconds (Long as string)."),
                    Schema.str("end_time", "The end time in milliseconds (Long as string), optional.")
                )
            ),
            defineFunction(
                name = "take_screenshot",
                description = "Take a screenshot of the current device screen to see visual details.",
                parameters = listOf()
            ),
            defineFunction(
                name = "fill_from_vault",
                description = "Request to fill a secret (like a password) from the vault. This will trigger a secure biometric check.",
                parameters = listOf(Schema.str("label", "The name of the secret to retrieve."))
            ),
            defineFunction(
                name = "set_reminder",
                description = "Set a simple reminder or note.",
                parameters = listOf(Schema.str("text", "The content of the reminder."))
            ),
            defineFunction(
                name = "wait",
                description = "Wait for a specified duration (in milliseconds).",
                parameters = listOf(Schema.str("millis", "The duration to wait in milliseconds."))
            ),
            defineFunction(
                name = "set_alarm",
                description = "Set an alarm for a specific time.",
                parameters = listOf(
                    Schema.str("time", "The time for the alarm (format HH:MM in 24h)."),
                    Schema.str("label", "Optional label for the alarm.")
                )
            ),
            defineFunction(
                name = "go_back",
                description = "Go back to the previous screen.",
                parameters = listOf()
            ),
            defineFunction(
                name = "make_call",
                description = "Open the phone dialer with a number prefilled. The user still presses the call button.",
                parameters = listOf(Schema.str("phone_number", "The phone number to dial."))
            ),
            defineFunction(
                name = "send_sms",
                description = "Open the messaging app with a recipient and message prefilled. The user still presses send.",
                parameters = listOf(
                    Schema.str("phone_number", "The phone number to text."),
                    Schema.str("message", "The message content.")
                )
            ),
            defineFunction(
                name = "toggle_flashlight",
                description = "Turn the flashlight ON or OFF.",
                parameters = listOf(Schema.str("state", "ON or OFF"))
            ),
            defineFunction(
                name = "set_volume",
                description = "Set the device media volume level.",
                parameters = listOf(Schema.int("level", "Volume level from 0 to 100."))
            ),
            defineFunction(
                name = "get_notifications",
                description = "Open the notification shade / control panel.",
                parameters = listOf()
            ),
            defineFunction(
                name = "toggle_wifi",
                description = "Open WiFi settings.",
                parameters = listOf()
            ),
            defineFunction(
                name = "toggle_bluetooth",
                description = "Open Bluetooth settings.",
                parameters = listOf()
            ),
            defineFunction(
                name = "toggle_dnd",
                description = "Open Do Not Disturb settings.",
                parameters = listOf()
            ),
            defineFunction(
                name = "toggle_battery_saver",
                description = "Open Battery Saver settings.",
                parameters = listOf()
            ),
            defineFunction(
                name = "click_coords",
                description = "Click on specific screen coordinates.",
                parameters = listOf(
                    Schema.int("x", "X coordinate."),
                    Schema.int("y", "Y coordinate.")
                )
            ),
            defineFunction(
                name = "scroll",
                description = "Scroll the screen content.",
                parameters = listOf(Schema.str("direction", "UP or DOWN"))
            ),
            defineFunction(
                name = "set_brightness",
                description = "Set the screen brightness level.",
                parameters = listOf(Schema.int("level", "Brightness level from 0 to 100."))
            ),
            defineFunction(
                name = "search_web",
                description = "Search the web for a specific query.",
                parameters = listOf(Schema.str("query", "The search terms."))
            ),
            defineFunction(
                name = "media_control",
                description = "Control media playback (PLAY, PAUSE, NEXT, PREV).",
                parameters = listOf(Schema.str("action", "The media action."))
            )
    )

    private data class CachedGeminiModel(
        val instructionHash: Int,
        val model: GenerativeModel,
    )

    /** Final/streamed text plus provider-reported usage (0 when unavailable). */
    private data class GeminiResult(
        val text: String,
        val promptTokens: Int = 0,
        val completionTokens: Int = 0,
    )

    private val geminiModelCache = mutableMapOf<String, CachedGeminiModel>()

    private fun geminiTools(intent: AiIntent, query: String): List<Tool> {
        val names = ToolRouter.toolsFor(query, intent)
        if (names.isEmpty()) return emptyList()
        val selected = allToolFunctions.filter { it.name in names }
        return if (selected.isEmpty()) emptyList() else listOf(Tool(selected))
    }

    private fun geminiModel(
        modelName: String,
        apiKey: String,
        keyIndex: Int,
        systemInstruction: String,
        intent: AiIntent,
        profile: GenerationProfile,
        query: String,
    ): GenerativeModel {
        val tools = geminiTools(intent, query)
        val toolNames = tools.flatMap { tool -> tool.functionDeclarations.orEmpty().map { it.name } }.sorted()
        val cacheKey = listOf(
            modelName,
            keyIndex.toString(),
            intent.name,
            profile.temperature.toString(),
            profile.maxTokens.toString(),
            toolNames.joinToString(","),
        ).joinToString("|")
        val instructionHash = systemInstruction.hashCode()
        return synchronized(geminiModelCache) {
            val cached = geminiModelCache[cacheKey]
            if (cached != null && cached.instructionHash == instructionHash) {
                return@synchronized cached.model
            }
            // Dynamic memory/summary changes each turn. Replace the entry
            // instead of accumulating one model per instruction hash.
            GenerativeModel(
                modelName = modelName,
                apiKey = apiKey,
                tools = tools,
                systemInstruction = content { text(systemInstruction) },
                generationConfig = generationConfig {
                    temperature = profile.temperature.toFloat()
                    topP = profile.topP.toFloat()
                    maxOutputTokens = profile.maxTokens
                    if (intent == AiIntent.CHAT) topK = 40
                },
            ).also { model ->
                geminiModelCache[cacheKey] = CachedGeminiModel(instructionHash, model)
            }
        }
    }

    suspend fun processUserCommand(
        context: Context,
        prompt: String,
        attachmentUri: Uri? = null,
        isInternalTask: Boolean = false,
        // Fix #5: Accept the original (unenriched) prompt separately for local intelligence
        originalPrompt: String = prompt,
        history: List<Message> = emptyList(),
        onToken: (suspend (String) -> Unit)? = null,
    ): String {
        val actionManager = PhoneActionManager(context)
        val interpreter = com.pocketai.pocket.ai.CommandInterpreter(actionManager)
        val startedAtNanos = System.nanoTime()
        val intent = IntentRouter.classify(
            originalPrompt = originalPrompt,
            hasImage = attachmentUri != null,
            isInternalTask = isInternalTask,
        )
        val profile = PromptBuilder.generationProfile(intent)
        var systemInstruction = buildSystemInstruction(intent, originalPrompt)

        var enrichedPrompt = prompt
        var finalUri: Uri? = attachmentUri

        if (attachmentUri != null && !isImage(context, attachmentUri)) {
            // Parsing untrusted PDFs/Office files is blocking CPU and I/O work.
            val docText = withContext(Dispatchers.IO) {
                documentManager(context).extractTextFromUri(attachmentUri)
            }
            enrichedPrompt = "[DOCUMENT CONTENT]\n${docText.take(12_000)}\n[END DOCUMENT]\n\n$prompt"
            finalUri = null
        }

        // Fix #5: Pass the original short prompt (not the enriched one) to LocalIntelligence
        // so the 50-char check actually works and "Offline Genius" is no longer dead code.
        if (finalUri == null && !isInternalTask) {
            localIntelligence.tryLocalExecution(originalPrompt)?.let { localAction ->
                // Risky actions must be confirmed by the UI, never executed here.
                if (ActionPolicy.requiresConfirmation(localAction)) return localAction
                val result = interpreter.interpretAndExecute(localAction)
                return result ?: "Done. (Offline Genius ✓)"
            }
        }

        // Shared history for current turn (Groq -> Gemini hand-off), bounded by
        // ConversationContextBuilder: recent turns verbatim within budget,
        // older turns as an extractive digest appended to the instructions,
        // and the current prompt capped while preserving its tail (the
        // user's actual request ends enriched prompts).
        val contextPlan = ConversationContextBuilder.plan(
            history = history.map { msg ->
                ContextTurn(role = if (msg.isUser) "user" else "assistant", text = msg.text)
            },
            currentPrompt = enrichedPrompt,
            systemInstruction = systemInstruction,
        )
        systemInstruction = ConversationContextBuilder.withSummary(systemInstruction, contextPlan.summary)
        val turnHistory = contextPlan.recentTurns
            .map { turn -> com.pocketai.pocket.ai.GroqMessage(turn.role, turn.text) }
            .toMutableList()
        turnHistory.add(com.pocketai.pocket.ai.GroqMessage("user", contextPlan.currentPrompt))

        var sawRateLimit = false
        var interruptedAfterTokens = false
        if (finalUri == null) {
            val groqModels = groqModelLadder(intent)
            val primaryGroqModel = groqModels.first()
            for (model in groqModels) {
                if (AiProviderHealth.isCoolingDown("groq", model)) {
                    android.util.Log.d("AssistantAgent", "Skipping cooled-down Groq model $model")
                    continue
                }
                val attemptStartedAtNanos = System.nanoTime()
                var emittedToken = false
                var actionExecuted = false
                try {
                    if (intent == AiIntent.CHAT && !isInternalTask && onToken != null) {
                        var firstTokenAtNanos: Long? = null
                        val completion = withTimeout(GROQ_STREAM_TIMEOUT_MS) {
                            groqRepository.streamChatWithHistory(
                                messages = turnHistory,
                                systemPrompt = systemInstruction,
                                profile = profile,
                                model = model,
                                reasoningEffort = GroqRepository.reasoningEffortFor(intent, model),
                            ) { token ->
                                emittedToken = true
                                if (firstTokenAtNanos == null) firstTokenAtNanos = System.nanoTime()
                                onToken(token)
                            }
                        }
                        AiProviderHealth.markSuccess("groq", model)
                        AiTelemetry.record(
                            AiTelemetryEvent(
                                provider = "groq",
                                model = completion.model,
                                intent = intent,
                                success = true,
                                fallback = model != primaryGroqModel,
                                firstTokenMs = firstTokenAtNanos?.let { (it - startedAtNanos) / 1_000_000 },
                                totalMs = (System.nanoTime() - startedAtNanos) / 1_000_000,
                                promptTokens = completion.promptTokens,
                                completionTokens = completion.completionTokens,
                                cachedTokens = completion.cachedTokens,
                            )
                        )
                        return completion.text
                    }

                    val maxSteps = if (intent == AiIntent.DEVICE_ACTION) 4 else 2
                    repeat(maxSteps) {
                        val completion = withTimeout(GROQ_COMPLETION_TIMEOUT_MS) {
                            groqRepository.completeWithHistory(
                                messages = turnHistory,
                                systemPrompt = systemInstruction,
                                profile = profile,
                                model = model,
                                reasoningEffort = GroqRepository.reasoningEffortFor(intent, model),
                            )
                        }
                        AiProviderHealth.markSuccess("groq", model)
                        AiTelemetry.record(
                            AiTelemetryEvent(
                                provider = "groq",
                                model = completion.model,
                                intent = intent,
                                success = true,
                                fallback = model != primaryGroqModel,
                                totalMs = (System.nanoTime() - startedAtNanos) / 1_000_000,
                                promptTokens = completion.promptTokens,
                                completionTokens = completion.completionTokens,
                                cachedTokens = completion.cachedTokens,
                            )
                        )
                        val response = completion.text

                        turnHistory.add(com.pocketai.pocket.ai.GroqMessage("assistant", response))

                        if (isInternalTask) return response

                        val actionLine = ActionPolicy.extractActionLine(response) ?: return response
                        // Never execute risky actions inside the agent. Hand the
                        // response back so ChatViewModel can ask the user first.
                        if (ActionPolicy.requiresConfirmation(actionLine)) return response

                        val actionResult = interpreter.interpretAndExecute(actionLine) ?: return response
                        actionExecuted = true
                        AiTelemetry.record(
                            AiTelemetryEvent(
                                provider = "groq",
                                model = completion.model,
                                intent = intent,
                                success = true,
                                fallback = model != primaryGroqModel,
                                totalMs = (System.nanoTime() - startedAtNanos) / 1_000_000,
                                promptTokens = completion.promptTokens,
                                completionTokens = completion.completionTokens,
                                cachedTokens = completion.cachedTokens,
                                toolName = ActionPolicy.actionName(actionLine),
                                toolSuccess = !actionResult.contains("Invalid", ignoreCase = true),
                            )
                        )
                        if (intent != AiIntent.DEVICE_ACTION) return response

                        turnHistory.add(com.pocketai.pocket.ai.GroqMessage("user", "[ACTION RESULT: $actionResult]\nWhat's the next step?"))
                    }
                } catch (e: TimeoutCancellationException) {
                    AiProviderHealth.markCoolingDown(
                        provider = "groq",
                        model = model,
                        cooldownMs = GROQ_SERVER_COOLDOWN_MS,
                    )
                    AiTelemetry.record(
                        AiTelemetryEvent(
                            provider = "groq",
                            model = model,
                            intent = intent,
                            success = false,
                            fallback = true,
                            totalMs = (System.nanoTime() - startedAtNanos) / 1_000_000,
                            promptTokens = AiTelemetry.estimateTokens(systemInstruction),
                            errorKind = "Timeout",
                        )
                    )
                    android.util.Log.w("AssistantAgent", "Groq model $model timed out")
                    if (actionExecuted) {
                        return "I stopped after completing part of that action because the AI timed out. Check the screen before trying again."
                    }
                    if (emittedToken) {
                        interruptedAfterTokens = true
                        break
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val rateLimited = AiProviderErrors.isRateLimit(e)
                    if (rateLimited) {
                        sawRateLimit = true
                        AiProviderHealth.markRateLimited(
                            provider = "groq",
                            model = model,
                            retryAfterMs = AiProviderErrors.retryAfterMs(e),
                        )
                    } else if (e is GroqHttpException && e.statusCode >= 500) {
                        AiProviderHealth.markCoolingDown(
                            provider = "groq",
                            model = model,
                            cooldownMs = GROQ_SERVER_COOLDOWN_MS,
                        )
                    } else if (AiProviderErrors.isModelNotFound(e)) {
                        AiProviderHealth.markCoolingDown(
                            provider = "groq",
                            model = model,
                            cooldownMs = RETIRED_MODEL_COOLDOWN_MS,
                        )
                    }
                    AiTelemetry.record(
                        AiTelemetryEvent(
                            provider = "groq",
                            model = model,
                            intent = intent,
                            success = false,
                            fallback = true,
                            totalMs = (System.nanoTime() - startedAtNanos) / 1_000_000,
                            promptTokens = AiTelemetry.estimateTokens(systemInstruction),
                            errorKind = e.javaClass.simpleName,
                            rateLimited = rateLimited,
                        )
                    )
                    android.util.Log.w(
                        "AssistantAgent",
                        "Groq model $model failed (${e.javaClass.simpleName}); trying next fallback"
                    )
                    // Replaying an action-bearing turn on another model could
                    // duplicate a real side effect. Stop instead.
                    if (actionExecuted) {
                        return "I hit a snag after completing part of that action, so I stopped to avoid repeating it. Please check the screen."
                    }
                    if (emittedToken) {
                        // Partial text is already visible; falling through to
                        // Gemini would append a second answer.
                        interruptedAfterTokens = true
                        break
                    }
                    // An invalid Groq key will fail every model; go straight
                    // to the independent Gemini keys.
                    if (AiProviderErrors.isAuthFailure(e)) break
                }
            }
        }

        if (interruptedAfterTokens) {
            return "The AI response was interrupted. Please try again."
        }

        // Gemini fallback with key rotation and preserved turnHistory.
        // Current Gemini flash tiers (Dec 2026). The 1.5/2.0 models are gone.
        // A total deadline prevents a dead endpoint from holding the turn for
        // minutes when several keys are configured.
        val geminiDeadlineNanos = System.nanoTime() + GEMINI_TOTAL_BUDGET_MS * 1_000_000
        geminiModels@ for (modelName in geminiModelLadder(intent)) {
            // Try every available key for each model before giving up.
            for (keyIndex in geminiApiKeys.indices) {
                if (System.nanoTime() >= geminiDeadlineNanos) break@geminiModels
                if (AiProviderHealth.isCoolingDown("gemini", modelName, keyIndex) ||
                    AiProviderHealth.isCoolingDown("gemini", null, keyIndex)
                ) {
                    android.util.Log.d("AssistantAgent", "Skipping cooled-down Gemini model $modelName key $keyIndex")
                    continue
                }
                val attemptStartedAtNanos = System.nanoTime()
                var emittedToken = false
                var firstTokenAtNanos: Long? = null
                val streamedCallback: (suspend (String) -> Unit)? = onToken?.let { callback ->
                    { token ->
                        if (firstTokenAtNanos == null) firstTokenAtNanos = System.nanoTime()
                        emittedToken = true
                        callback(token)
                    }
                }
                try {
                    val apiKey = geminiApiKeys[keyIndex]
                    android.util.Log.d("AssistantAgent", "Attempting $modelName with key index $keyIndex")
                    val result = withTimeout(GEMINI_ATTEMPT_TIMEOUT_MS) {
                        processWithGemini(
                            context = context,
                            actionManager = actionManager,
                            modelName = modelName,
                            apiKey = apiKey,
                            keyIndex = keyIndex,
                            systemInstruction = systemInstruction,
                            turnHistory = turnHistory,
                            isInternalTask = isInternalTask,
                            imageUri = finalUri,
                            intent = intent,
                            profile = profile,
                            query = originalPrompt,
                            onToken = streamedCallback,
                        )
                    }
                    AiProviderHealth.markSuccess("gemini", modelName, keyIndex)
                    AiTelemetry.record(
                        AiTelemetryEvent(
                            provider = "gemini",
                            model = modelName,
                            intent = intent,
                            success = true,
                            fallback = true,
                            firstTokenMs = firstTokenAtNanos?.let { (it - attemptStartedAtNanos) / 1_000_000 },
                            totalMs = (System.nanoTime() - attemptStartedAtNanos) / 1_000_000,
                            promptTokens = result.promptTokens.takeIf { it > 0 }
                                ?: (AiTelemetry.estimateTokens(systemInstruction) +
                                    turnHistory.sumOf { AiTelemetry.estimateTokens(it.content?.toString().orEmpty()) }),
                            completionTokens = result.completionTokens.takeIf { it > 0 }
                                ?: AiTelemetry.estimateTokens(result.text),
                        )
                    )
                    return result.text
                } catch (e: TimeoutCancellationException) {
                    AiProviderHealth.markCoolingDown(
                        provider = "gemini",
                        model = modelName,
                        keyIndex = keyIndex,
                        cooldownMs = GEMINI_MODEL_COOLDOWN_MS,
                    )
                    AiTelemetry.record(
                        AiTelemetryEvent(
                            provider = "gemini",
                            model = modelName,
                            intent = intent,
                            success = false,
                            fallback = true,
                            totalMs = (System.nanoTime() - attemptStartedAtNanos) / 1_000_000,
                            promptTokens = AiTelemetry.estimateTokens(systemInstruction),
                            errorKind = "Timeout",
                        )
                    )
                    android.util.Log.w("AssistantAgent", "Gemini model $modelName key $keyIndex timed out")
                    if (emittedToken) {
                        interruptedAfterTokens = true
                        break@geminiModels
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val rateLimited = AiProviderErrors.isRateLimit(e)
                    when {
                        rateLimited -> {
                            sawRateLimit = true
                            AiProviderHealth.markRateLimited(
                                provider = "gemini",
                                model = modelName,
                                keyIndex = keyIndex,
                                retryAfterMs = AiProviderErrors.retryAfterMs(e),
                            )
                        }
                        AiProviderErrors.isAuthFailure(e) -> AiProviderHealth.markCoolingDown(
                            provider = "gemini",
                            model = null,
                            keyIndex = keyIndex,
                            cooldownMs = GEMINI_KEY_COOLDOWN_MS,
                        )
                    }
                    AiTelemetry.record(
                        AiTelemetryEvent(
                            provider = "gemini",
                            model = modelName,
                            intent = intent,
                            success = false,
                            fallback = true,
                            totalMs = (System.nanoTime() - attemptStartedAtNanos) / 1_000_000,
                            promptTokens = AiTelemetry.estimateTokens(systemInstruction),
                            errorKind = e.javaClass.simpleName,
                            rateLimited = rateLimited,
                        )
                    )
                    android.util.Log.e(
                        "AssistantAgent",
                        "Gemini model $modelName with key index $keyIndex failed (${e.javaClass.simpleName})"
                    )
                    // Partial text is already visible in the chat placeholder;
                    // replaying the turn on another key or model would duplicate
                    // it. Stop and report the interruption instead.
                    if (emittedToken) {
                        interruptedAfterTokens = true
                        break@geminiModels
                    }
                    // Unknown model: no point trying more keys for this model.
                    if (AiProviderErrors.isModelNotFound(e)) {
                        break
                    }
                }
            }
        }

        if (interruptedAfterTokens) {
            return "The AI response was interrupted. Please try again."
        }
        val waitMs = AiProviderHealth.shortestRemainingMs()
        val waitText = when {
            waitMs <= 0L -> "a moment"
            waitMs < 60_000L -> "${(waitMs + 999L) / 1000L}s"
            else -> "${(waitMs + 59_999L) / 60_000L} min"
        }
        if (!sawRateLimit) {
            return if (waitMs <= 0L) {
                "AI is unavailable right now. Check your connection and try again - device actions still work offline."
            } else {
                "AI providers are having trouble right now. Try again in about $waitText - device actions still work offline."
            }
        }
        return "Free-tier AI limit reached. Try again in about $waitText - device actions still work offline."
    }

    private suspend fun processWithGemini(
        context: Context,
        actionManager: PhoneActionManager,
        modelName: String,
        apiKey: String,
        keyIndex: Int,
        systemInstruction: String,
        turnHistory: List<com.pocketai.pocket.ai.GroqMessage>,
        isInternalTask: Boolean,
        imageUri: Uri?,
        intent: AiIntent,
        profile: GenerationProfile,
        query: String,
        onToken: (suspend (String) -> Unit)? = null,
    ): GeminiResult {
        val model = geminiModel(modelName, apiKey, keyIndex, systemInstruction, intent, profile, query)
        
        // Convert shared turnHistory to Gemini format
        val chatHistory = turnHistory.dropLast(1).map { msg ->
            content(if (msg.role == "user") "user" else "model") { text(msg.content as String) }
        }
        
        val chat = model.startChat(chatHistory)
        val lastUserMsg = turnHistory.last()
        
        val attachmentBitmap = imageUri?.let { uri ->
            withContext(Dispatchers.IO) { decodeUriToBitmap(context, uri) }
        }
        val userContent = content {
            attachmentBitmap?.let { image(it) }
            text(lastUserMsg.content as String)
        }

        // Free-tier fallback should feel as responsive as Groq. The SDK emits
        // incremental chunks and commits chat history only when the flow
        // completes. Tools are exposed only for DEVICE_ACTION turns, so a CHAT
        // stream cannot produce a function call that needs the loop below.
        if (onToken != null && intent == AiIntent.CHAT) {
            val streamed = StringBuilder()
            var streamUsage: UsageMetadata? = null
            chat.sendMessageStream(userContent).collect { chunk ->
                chunk.usageMetadata?.let { streamUsage = it }
                val token = chunk.text
                if (!token.isNullOrEmpty()) {
                    streamed.append(token)
                    onToken(token)
                }
            }
            return GeminiResult(
                text = streamed.toString().ifBlank { "I've processed your request." },
                promptTokens = streamUsage?.promptTokenCount ?: 0,
                completionTokens = streamUsage?.candidatesTokenCount ?: 0,
            )
        }

        var promptTokens = 0
        var completionTokens = 0
        var response = chat.sendMessage(userContent)
        response.usageMetadata?.let {
            promptTokens += it.promptTokenCount
            completionTokens += it.candidatesTokenCount
        }

        var steps = 0
        while (steps < 6) {
            steps++
            val functionCall = response.functionCalls.firstOrNull() ?: break

            // Risky tool calls are converted to ACTION lines and returned to
            // ChatViewModel, where the user must explicitly confirm them.
            ActionPolicy.actionFromFunction(functionCall.name, functionCall.args)?.let { actionLine ->
                return GeminiResult(actionLine, promptTokens, completionTokens)
            }

            val result = when (functionCall.name) {
                "get_screen_info" -> actionManager.getScreen()
                "click_node" -> actionManager.clickNode(functionCall.args["id"] ?: "")
                "go_home" -> actionManager.goHome()
                "open_app" -> actionManager.openApp(functionCall.args["app_name"] ?: "")
                "copy_text" -> actionManager.copyToClipboard(functionCall.args["text"] ?: "")
                "take_screenshot" -> actionManager.takeScreenshot()
                "set_reminder" -> actionManager.setReminder(functionCall.args["text"] ?: "")
                "wait" -> actionManager.wait(functionCall.args["millis"]?.toLongOrNull() ?: 1000L)
                "set_alarm" -> actionManager.setAlarm(functionCall.args["time"] ?: "", functionCall.args["label"])
                "go_back" -> actionManager.goBack()
                "toggle_flashlight" -> actionManager.toggleFlashlight(functionCall.args["state"] ?: "OFF")
                "set_volume" -> actionManager.setVolume(functionCall.args["level"]?.toIntOrNull() ?: 50)
                "get_notifications" -> actionManager.getNotifications()
                "toggle_wifi" -> actionManager.toggleWifi()
                "toggle_bluetooth" -> actionManager.toggleBluetooth()
                "toggle_dnd" -> actionManager.toggleDND("ON")
                "toggle_battery_saver" -> actionManager.toggleBatterySaver("ON")
                "scroll" -> actionManager.scroll(functionCall.args["direction"] ?: "DOWN")
                "set_brightness" -> actionManager.setBrightness(functionCall.args["level"]?.toIntOrNull() ?: 50)
                "search_web" -> actionManager.openUrl("https://www.google.com/search?q=${functionCall.args["query"] ?: ""}")
                "media_control" -> actionManager.mediaControl(functionCall.args["action"] ?: "PLAY")
                "fill_from_vault" -> return GeminiResult(
                    "TRIGGER_VAULT_FILL:${functionCall.args["label"] ?: ""}",
                    promptTokens,
                    completionTokens,
                )
                else -> "Unknown function"
            }

            AiTelemetry.record(
                AiTelemetryEvent(
                    provider = "gemini",
                    model = modelName,
                    intent = intent,
                    success = true,
                    fallback = true,
                    totalMs = 0L,
                    toolName = functionCall.name,
                    toolSuccess = result != "Unknown function",
                )
            )

            response = chat.sendMessage(
                content("function") {
                    part(FunctionResponsePart(functionCall.name, JSONObject().apply { put("result", result) }))
                }
            )
            response.usageMetadata?.let {
                promptTokens += it.promptTokenCount
                completionTokens += it.candidatesTokenCount
            }
        }

        return GeminiResult(
            text = response.text ?: "I've processed your request.",
            promptTokens = promptTokens,
            completionTokens = completionTokens,
        )
    }

    private fun decodeUriToBitmap(context: Context, uri: Uri): Bitmap? {
        return try {
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
        } catch (_: Exception) { null }
    }
}
