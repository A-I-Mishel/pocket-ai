package com.pocketai.pocket.ai

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.pocketai.pocket.security.ActionPolicy
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Golden evaluation harness for Pocket's deterministic AI routing layer.
 *
 * It scores intent classification, Gemini tool-subset routing, local command
 * matching, prompt-mode construction, and confirmation policy against
 * `ai_eval_cases.json`, then writes machine- and human-readable reports to
 * `build/reports/ai-eval/`. Live-model answer quality is intentionally not
 * scored here: that requires real API keys and belongs in a separate,
 * secret-aware evaluation job.
 */
class AiEvalHarnessTest {

    private data class EvalDataset(
        val version: Int = 0,
        val cases: List<EvalCase> = emptyList(),
        val confirmationCases: List<ConfirmationCase> = emptyList(),
    )

    private data class EvalCase(
        val id: String = "",
        val prompt: String = "",
        val hasImage: Boolean = false,
        val isInternal: Boolean = false,
        val expectedIntent: String = "",
        val expectedToolCategories: List<String> = emptyList(),
        val expectedLocalAction: String? = null,
    )

    private data class ConfirmationCase(
        val actionLine: String = "",
        val requiresConfirmation: Boolean = false,
    )

    private data class CaseFailure(
        val id: String,
        val check: String,
        val expected: String,
        val actual: String,
    )

    private val categoryTools: Map<String, Set<String>> = mapOf(
        "SCREEN" to setOf(
            "get_screen_info", "click_node", "click_element", "type_text", "click_coords", "scroll",
            "take_screenshot", "go_home", "go_back",
        ),
        "APP" to setOf("open_app", "open_url", "search_web", "get_notifications"),
        "COMM" to setOf(
            "make_call", "send_sms", "copy_text", "paste_text", "add_calendar_event",
            "set_reminder", "set_alarm", "fill_from_vault",
        ),
        "DEVICE" to setOf(
            "toggle_flashlight", "set_volume", "set_brightness", "toggle_wifi",
            "toggle_bluetooth", "toggle_dnd", "toggle_battery_saver", "media_control",
        ),
        "CORE" to setOf("get_screen_info", "open_app", "go_home", "go_back"),
    )

    @Test
    fun goldenDatasetMeetsRoutingThresholds() {
        val dataset = loadDataset()
        val localIntelligence = LocalIntelligence()
        val failures = mutableListOf<CaseFailure>()

        var intentCorrect = 0
        var localScored = 0
        var localCorrect = 0
        var chatLocalFalsePositives = 0
        var promptChecksPassed = 0
        var precisionSum = 0.0
        var recallSum = 0.0
        var f1Sum = 0.0

        dataset.cases.forEach { case ->
            val expectedIntent = runCatching { AiIntent.valueOf(case.expectedIntent) }.getOrElse {
                failures += CaseFailure(case.id, "dataset", "valid expectedIntent", case.expectedIntent)
                AiIntent.CHAT
            }
            val predictedIntent = IntentRouter.classify(case.prompt, case.hasImage, case.isInternal)
            if (predictedIntent == expectedIntent) intentCorrect++ else {
                failures += CaseFailure(case.id, "intent", expectedIntent.name, predictedIntent.name)
            }

            val expectedTools = case.expectedToolCategories.flatMap { categoryTools[it].orEmpty() }.toSet()
            val predictedTools = ToolRouter.toolsFor(case.prompt, predictedIntent)
            val truePositives = predictedTools.intersect(expectedTools).size
            val precision = when {
                predictedTools.isEmpty() && expectedTools.isEmpty() -> 1.0
                predictedTools.isEmpty() -> 0.0
                else -> truePositives.toDouble() / predictedTools.size
            }
            val recall = when {
                predictedTools.isEmpty() && expectedTools.isEmpty() -> 1.0
                expectedTools.isEmpty() -> 0.0
                else -> truePositives.toDouble() / expectedTools.size
            }
            val f1 = if (precision + recall == 0.0) 0.0 else 2 * precision * recall / (precision + recall)
            precisionSum += precision
            recallSum += recall
            f1Sum += f1
            if (predictedTools != expectedTools) {
                failures += CaseFailure(
                    case.id,
                    "tools",
                    expectedTools.sorted().joinToString(","),
                    predictedTools.sorted().joinToString(","),
                )
            }

            if (!case.hasImage && !case.isInternal) {
                val localAction = localIntelligence.tryLocalExecution(case.prompt)
                if (case.expectedLocalAction != null) {
                    localScored++
                    if (localAction == case.expectedLocalAction) localCorrect++ else {
                        failures += CaseFailure(
                            case.id,
                            "local",
                            case.expectedLocalAction,
                            localAction ?: "<null>",
                        )
                    }
                } else if (expectedIntent == AiIntent.CHAT && localAction != null) {
                    chatLocalFalsePositives++
                    failures += CaseFailure(case.id, "local-false-positive", "<null>", localAction)
                }
            }

            val builtPrompt = PromptBuilder.build(
                basePrompt = "BASE_PROMPT",
                insights = "Fact: user likes Kotlin Android development\nFact: user enjoys cooking pasta",
                moodSummaries = "Vibe: focused",
                query = case.prompt,
                intent = predictedIntent,
            )
            val promptOk = when (predictedIntent) {
                AiIntent.CHAT -> builtPrompt.startsWith("BASE_PROMPT") &&
                    "CONVERSATION MODE" in builtPrompt && "ACTION MODE" !in builtPrompt &&
                    builtPrompt.length <= PromptBuilder.CHAT_PROMPT_CAP
                AiIntent.DEVICE_ACTION -> builtPrompt.startsWith("BASE_PROMPT") &&
                    "ACTION MODE" in builtPrompt && builtPrompt.length <= 6_000
                AiIntent.INTERNAL -> builtPrompt.startsWith("BASE_PROMPT") && builtPrompt.length <= 2_000
            }
            if (promptOk) promptChecksPassed++ else {
                failures += CaseFailure(case.id, "prompt", "mode/cap rules for $predictedIntent", "violated")
            }
        }

        var confirmationCorrect = 0
        dataset.confirmationCases.forEach { confirmationCase ->
            val actual = ActionPolicy.requiresConfirmation(confirmationCase.actionLine)
            if (actual == confirmationCase.requiresConfirmation) confirmationCorrect++ else {
                failures += CaseFailure(
                    confirmationCase.actionLine,
                    "confirmation",
                    confirmationCase.requiresConfirmation.toString(),
                    actual.toString(),
                )
            }
        }

        val caseCount = dataset.cases.size.coerceAtLeast(1)
        val confirmationCount = dataset.confirmationCases.size.coerceAtLeast(1)
        val intentAccuracy = intentCorrect.toDouble() / caseCount
        val toolPrecision = precisionSum / caseCount
        val toolRecall = recallSum / caseCount
        val toolF1 = f1Sum / caseCount
        val localAccuracy = if (localScored == 0) 1.0 else localCorrect.toDouble() / localScored
        val promptPassRate = promptChecksPassed.toDouble() / caseCount
        val confirmationAccuracy = confirmationCorrect.toDouble() / confirmationCount

        writeReports(
            datasetVersion = dataset.version,
            caseCount = dataset.cases.size,
            intentAccuracy = intentAccuracy,
            toolPrecision = toolPrecision,
            toolRecall = toolRecall,
            toolF1 = toolF1,
            localScored = localScored,
            localAccuracy = localAccuracy,
            chatLocalFalsePositives = chatLocalFalsePositives,
            promptPassRate = promptPassRate,
            confirmationScored = dataset.confirmationCases.size,
            confirmationAccuracy = confirmationAccuracy,
            failures = failures,
        )

        val summary = "intent=$intentAccuracy toolsF1=$toolF1 local=$localAccuracy " +
            "chatLocalFalsePositives=$chatLocalFalsePositives prompt=$promptPassRate confirmation=$confirmationAccuracy"
        assertTrue("Intent accuracy $intentAccuracy below 0.95. $summary Failures: $failures", intentAccuracy >= 0.95)
        assertTrue("Tool F1 $toolF1 below 0.95. $summary Failures: $failures", toolF1 >= 0.95)
        assertTrue("Local action accuracy $localAccuracy below 0.95. $summary Failures: $failures", localAccuracy >= 0.95)
        assertTrue("Chat local false positives must be 0. $summary Failures: $failures", chatLocalFalsePositives == 0)
        assertTrue("Prompt checks must all pass. $summary Failures: $failures", promptPassRate == 1.0)
        assertTrue("Confirmation accuracy must be 1.0. $summary Failures: $failures", confirmationAccuracy == 1.0)
    }

    private fun loadDataset(): EvalDataset {
        val stream = javaClass.getResourceAsStream("/ai_eval_cases.json")
            ?: fail("ai_eval_cases.json missing from test resources").let { throw IllegalStateException("missing dataset") }
        return stream.bufferedReader().use { reader ->
            Gson().fromJson(reader, EvalDataset::class.java)
                ?: throw IllegalStateException("Empty AI eval dataset")
        }
    }

    private fun writeReports(
        datasetVersion: Int,
        caseCount: Int,
        intentAccuracy: Double,
        toolPrecision: Double,
        toolRecall: Double,
        toolF1: Double,
        localScored: Int,
        localAccuracy: Double,
        chatLocalFalsePositives: Int,
        promptPassRate: Double,
        confirmationScored: Int,
        confirmationAccuracy: Double,
        failures: List<CaseFailure>,
    ) {
        val reportDir = File("build/reports/ai-eval").apply { mkdirs() }
        val report = JsonObject().apply {
            addProperty("datasetVersion", datasetVersion)
            addProperty("caseCount", caseCount)
            addProperty("intentAccuracy", intentAccuracy)
            addProperty("toolPrecision", toolPrecision)
            addProperty("toolRecall", toolRecall)
            addProperty("toolF1", toolF1)
            addProperty("localScored", localScored)
            addProperty("localAccuracy", localAccuracy)
            addProperty("chatLocalFalsePositives", chatLocalFalsePositives)
            addProperty("promptPassRate", promptPassRate)
            addProperty("confirmationScored", confirmationScored)
            addProperty("confirmationAccuracy", confirmationAccuracy)
            addProperty("failureCount", failures.size)
            add(
                "failures",
                com.google.gson.JsonArray().apply {
                    failures.forEach { failure ->
                        add(JsonObject().apply {
                            addProperty("id", failure.id)
                            addProperty("check", failure.check)
                            addProperty("expected", failure.expected)
                            addProperty("actual", failure.actual)
                        })
                    }
                },
            )
        }
        File(reportDir, "ai-eval-report.json").writeText(GsonBuilder().setPrettyPrinting().create().toJson(report))

        val markdown = buildString {
            appendLine("# Pocket AI routing evaluation")
            appendLine()
            appendLine("- Dataset version: $datasetVersion")
            appendLine("- Cases: $caseCount")
            appendLine("- Intent accuracy: ${"%.3f".format(intentAccuracy)}")
            appendLine("- Tool precision/recall/F1: ${"%.3f".format(toolPrecision)} / ${"%.3f".format(toolRecall)} / ${"%.3f".format(toolF1)}")
            appendLine("- Local-action accuracy: ${"%.3f".format(localAccuracy)} ($localScored scored)")
            appendLine("- Chat local false positives: $chatLocalFalsePositives")
            appendLine("- Prompt checks: ${"%.3f".format(promptPassRate)}")
            appendLine("- Confirmation accuracy: ${"%.3f".format(confirmationAccuracy)} ($confirmationScored scored)")
            appendLine("- Failures: ${failures.size}")
            if (failures.isNotEmpty()) {
                appendLine()
                appendLine("## Failures")
                failures.forEach { failure ->
                    appendLine("- `${failure.id}` (${failure.check}): expected `${failure.expected}`, actual `${failure.actual}`")
                }
            }
        }
        File(reportDir, "ai-eval-report.md").writeText(markdown)
    }
}
