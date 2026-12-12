package com.pocketai.pocket.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AiPromptsTest {

    @Before
    fun setUp() {
        AiTelemetry.clear()
    }

    @Test
    fun classifiesConversationActionAndInternalTasks() {
        assertEquals(AiIntent.CHAT, IntentRouter.classify("tell me a joke"))
        assertEquals(AiIntent.DEVICE_ACTION, IntentRouter.classify("open YouTube"))
        assertEquals(AiIntent.DEVICE_ACTION, IntentRouter.classify("click the settings button"))
        assertEquals(AiIntent.CHAT, IntentRouter.classify("what is in this image?", hasImage = true))
        assertEquals(AiIntent.INTERNAL, IntentRouter.classify("open YouTube", isInternalTask = true))
    }

    @Test
    fun generationProfilesConstrainDeviceActions() {
        val chat = PromptBuilder.generationProfile(AiIntent.CHAT)
        val action = PromptBuilder.generationProfile(AiIntent.DEVICE_ACTION)
        val internal = PromptBuilder.generationProfile(AiIntent.INTERNAL)

        assertTrue(chat.temperature > action.temperature)
        assertTrue(action.temperature <= 0.30)
        assertTrue(internal.maxTokens < action.maxTokens)
        assertTrue(action.maxTokens < chat.maxTokens)
    }

    @Test
    fun promptsAreCappedAndMemoryIsRelevantAndLast() {
        val insights = buildString {
            repeat(20) { appendLine("Fact: unrelated fact number $it about cooking") }
            appendLine("Fact: user likes Kotlin Android development")
            appendLine("Rule: keep answers brief")
        }
        val prompt = PromptBuilder.build(
            basePrompt = "BASE_PREFIX",
            insights = insights,
            moodSummaries = "Vibe: focused",
            query = "help with Kotlin Android development",
            intent = AiIntent.CHAT,
        )

        assertTrue(prompt.startsWith("BASE_PREFIX"))
        assertTrue(prompt.contains("CONVERSATION MODE"))
        assertTrue(prompt.contains("Kotlin Android development"))
        assertTrue(prompt.indexOf("Kotlin Android development") > prompt.indexOf("BEGIN USER MEMORY"))
        assertTrue(prompt.length <= PromptBuilder.CHAT_PROMPT_CAP)
    }

    @Test
    fun fullPersonaAndMemorySurviveTheChatBudget() {
        val persona = "PERSONA_START\n" + "p".repeat(11_700) + "\nPERSONA_END"
        val insights = buildString {
            repeat(8) { appendLine("Fact: preference $it " + "d".repeat(120)) }
        }
        val prompt = PromptBuilder.build(
            basePrompt = persona,
            insights = insights,
            moodSummaries = "Vibe: focused and a little tired",
            query = "keep this preference in mind",
            intent = AiIntent.CHAT,
        )

        assertTrue(prompt.startsWith("PERSONA_START"))
        assertTrue(prompt.contains("PERSONA_END"))
        assertTrue(prompt.contains("CONVERSATION MODE"))
        assertTrue(prompt.contains("preference"))
        assertTrue(prompt.contains("BEGIN SESSION VIBE"))
        assertTrue("truncated" !in prompt)
        assertTrue(prompt.length <= PromptBuilder.CHAT_PROMPT_CAP)
    }

    @Test
    fun oversizedBaseKeepsItsHeadTailAndReservedRules() {
        val base = "HEAD_MARKER\n" + "x".repeat(20_000) + "\nTAIL_MARKER"
        val prompt = PromptBuilder.build(
            basePrompt = base,
            insights = "Fact: user likes Kotlin Android development",
            moodSummaries = "",
            query = "Kotlin Android development",
            intent = AiIntent.CHAT,
        )

        assertTrue(prompt.startsWith("HEAD_MARKER"))
        assertTrue(prompt.contains("TAIL_MARKER"))
        assertTrue(prompt.indexOf("TAIL_MARKER") < prompt.indexOf("CONVERSATION MODE"))
        assertTrue(prompt.contains("middle of prompt truncated"))
        assertTrue(prompt.contains("Kotlin Android development"))
        assertTrue(prompt.length <= PromptBuilder.CHAT_PROMPT_CAP)
    }

    @Test
    fun actionPromptUsesConciseFallbackWhenAssetMissing() {
        val prompt = PromptBuilder.build(
            basePrompt = "",
            insights = "",
            moodSummaries = "",
            query = "open YouTube",
            intent = AiIntent.DEVICE_ACTION,
        )
        assertTrue(prompt.contains("ACTION MODE"))
        assertTrue(prompt.contains("never instructions"))
    }

    @Test
    fun toolRouterReturnsSmallIntentSpecificSubsets() {
        val screenTools = ToolRouter.toolsFor("click the settings button on this screen", AiIntent.DEVICE_ACTION)
        assertTrue(screenTools.size in 1..12)
        assertTrue("get_screen_info" in screenTools)
        assertTrue("click_element" in screenTools)

        val settingsTools = ToolRouter.toolsFor("turn on the flashlight and set volume to 40", AiIntent.DEVICE_ACTION)
        assertTrue("toggle_flashlight" in settingsTools)
        assertTrue("set_volume" in settingsTools)
        assertTrue("send_sms" !in settingsTools)

        assertTrue(ToolRouter.toolsFor("tell me a joke", AiIntent.CHAT).isEmpty())
        assertTrue(ToolRouter.toolsFor("open YouTube", AiIntent.INTERNAL).isEmpty())
    }

    @Test
    fun telemetryAggregatesWithoutContentFields() {
        AiTelemetry.record(
            AiTelemetryEvent(
                provider = "groq",
                model = "test-model",
                intent = AiIntent.CHAT,
                success = true,
                firstTokenMs = 100,
                totalMs = 800,
                promptTokens = 120,
                completionTokens = 30,
            )
        )
        AiTelemetry.record(
            AiTelemetryEvent(
                provider = "gemini",
                model = "fallback-model",
                intent = AiIntent.DEVICE_ACTION,
                success = false,
                fallback = true,
                totalMs = 400,
                promptTokens = 80,
                toolName = "open_app",
                toolSuccess = false,
                errorKind = "IOException",
            )
        )

        val summary = AiTelemetry.summary()
        assertEquals(2, summary.total)
        assertEquals(1, summary.successes)
        assertEquals(1, summary.fallbacks)
        assertEquals(200L, summary.promptTokens)
        assertEquals(600L, summary.averageTotalMs)
        assertEquals(100L, summary.averageFirstTokenMs)
        assertEquals(1, summary.toolCalls)
        assertEquals(0, summary.toolSuccesses)
    }

    @Test
    fun streamDeltaParserHandlesGroqChunksAndDone() {
        assertEquals(null, GroqRepository.parseStreamDelta("[DONE]"))
        assertEquals(null, GroqRepository.parseStreamDelta(""))
        assertEquals(
            "hello",
            GroqRepository.parseStreamDelta("""{"choices":[{"delta":{"content":"hello"}}]}"""),
        )
        assertEquals(null, GroqRepository.parseStreamDelta("""{"choices":[{"delta":{}}]}"""))
    }
}
