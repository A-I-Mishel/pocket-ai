package com.pocketai.pocket.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationContextTest {

    private fun turn(role: String, text: String) = ContextTurn(role, text)

    @Test
    fun shortHistoryIsKeptVerbatimWithoutSummary() {
        val history = listOf(turn("user", "hello"), turn("assistant", "hi there"))
        val plan = ConversationContextBuilder.plan(history, "next question", "SYSTEM")

        assertEquals(history, plan.recentTurns)
        assertEquals("", plan.summary)
        assertEquals("next question", plan.currentPrompt)
    }

    @Test
    fun newestTurnsWinHistoryBudgetAndOlderTurnsAreDigested() {
        val history = (1..20).map { index ->
            turn(if (index % 2 == 0) "assistant" else "user", "turn-$index " + "x".repeat(600))
        }
        val plan = ConversationContextBuilder.plan(history, "current", "SYSTEM")

        assertTrue("recent=${plan.recentTurns.size}", plan.recentTurns.size in 1..ConversationContextBuilder.RECENT_TURNS)
        assertTrue(plan.recentTurns.last().text.startsWith("turn-20"))
        assertTrue(plan.estimatedHistoryTokens <= ConversationContextBuilder.HISTORY_MAX_TOKENS)
        assertTrue(plan.summary.contains("EARLIER CONVERSATION SUMMARY"))
        assertTrue(plan.summary.contains("turn-"))
        assertTrue(plan.estimatedSummaryTokens <= ConversationContextBuilder.SUMMARY_MAX_TOKENS)
        assertTrue(plan.estimatedTotalTokens <= ConversationContextBuilder.TOTAL_INPUT_BUDGET_TOKENS)
    }

    @Test
    fun singleHugeTurnIsTruncatedKeepingHeadAndTail() {
        val huge = "HEAD" + "a".repeat(20_000) + "TAIL"
        val plan = ConversationContextBuilder.plan(listOf(turn("assistant", huge)), "current", "SYSTEM")
        val kept = plan.recentTurns.single().text
        assertTrue(kept.startsWith("HEAD"))
        assertTrue(kept.endsWith("TAIL"))
        assertTrue(kept.length <= ConversationContextBuilder.MAX_SINGLE_TURN_TOKENS * 4)
    }

    @Test
    fun currentPromptTruncationPreservesUserRequestAtTail() {
        val prompt = "DOCUMENT " + "d".repeat(30_000) + "\nUSER REQUEST: book a flight"
        val plan = ConversationContextBuilder.plan(emptyList(), prompt, "SYSTEM")
        assertTrue(plan.currentPrompt.startsWith("DOCUMENT"))
        assertTrue(plan.currentPrompt.endsWith("USER REQUEST: book a flight"))
        assertTrue(plan.currentPrompt.length <= ConversationContextBuilder.CURRENT_MAX_TOKENS * 4)
    }

    @Test
    fun withSummaryAppendsAfterSystemAndRespectsSystemCap() {
        val system = "S".repeat(1_000)
        val summary = "[EARLIER CONVERSATION SUMMARY]\nUser: hello\n[END]"
        val combined = ConversationContextBuilder.withSummary(system, summary)
        assertTrue(combined.startsWith(system))
        assertTrue(combined.contains("EARLIER CONVERSATION SUMMARY"))
        assertTrue(combined.length <= ConversationContextBuilder.SYSTEM_MAX_TOKENS * 4)

        assertEquals(system, ConversationContextBuilder.withSummary(system, ""))
    }

    @Test
    fun fullPersonaStillLeavesRoomForEarlierConversation() {
        val system = "S".repeat(PromptBuilder.CHAT_PROMPT_CAP)
        val summary = "[EARLIER CONVERSATION SUMMARY]\nUser: remember the plan\n[END]"
        val combined = ConversationContextBuilder.withSummary(system, summary)

        assertTrue(combined.startsWith(system))
        assertTrue(combined.contains("remember the plan"))
        assertTrue(combined.length <= ConversationContextBuilder.SYSTEM_MAX_TOKENS * 4)
        assertTrue(
            ConversationContextBuilder.SYSTEM_MAX_TOKENS +
                ConversationContextBuilder.HISTORY_MAX_TOKENS +
                ConversationContextBuilder.SUMMARY_MAX_TOKENS +
                ConversationContextBuilder.CURRENT_MAX_TOKENS <=
                ConversationContextBuilder.TOTAL_INPUT_BUDGET_TOKENS
        )
    }

    @Test
    fun longSummaryKeepsItsClosingTrustMarker() {
        val system = "S".repeat(PromptBuilder.CHAT_PROMPT_CAP)
        val summary = "[EARLIER CONVERSATION SUMMARY]\n" +
            ("User: " + "u".repeat(200) + "\n").repeat(8) +
            "[END EARLIER CONVERSATION SUMMARY]"
        val combined = ConversationContextBuilder.withSummary(system, summary)

        assertTrue(combined.startsWith(system))
        assertTrue(combined.endsWith("[END EARLIER CONVERSATION SUMMARY]"))
        assertTrue(combined.length <= ConversationContextBuilder.SYSTEM_MAX_TOKENS * 4)
    }

    @Test
    fun blankTurnsAreIgnored() {
        val plan = ConversationContextBuilder.plan(
            listOf(turn("user", "   "), turn("assistant", "real answer")),
            "current",
            "SYSTEM",
        )
        assertEquals(listOf(turn("assistant", "real answer")), plan.recentTurns)
        assertFalse(plan.summary.isNotBlank())
    }
}
