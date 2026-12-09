package dev.phoneagent.agent

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reproducible prompt-size benchmark.
 *
 * Builds a battery of representative prompts with the real [PromptBuilder] and records
 * measured character counts and estimated tokens. Inputs are fixed so the same test can be
 * run before and after an optimisation and the numbers compared honestly.
 *
 * What is measured here: prompt size (chars, estimated tokens).
 * What is NOT measured here: wall-clock inference time, tokens/s, task success — those need
 * a live model and are collected on-device via RunMetrics / the audit log. No timing numbers
 * are fabricated in this file.
 *
 * Output: `build/reports/prompt-benchmark.md` (the CI workflow copies it to `docs/reports/benchmark/`).
 */
class PromptBenchmarkTest {

    private data class Scenario(
        val name: String,
        val task: String,
        val observation: Observation,
        val history: List<String>,
        val lastError: String?,
        val screenBudgetChars: Int,
        val stepIndex: Int,
        val maxSteps: Int
    )

    /** Deterministic synthetic tree: `nodes` lines in the real formatter line shape. */
    private fun tree(nodes: Int): String = buildString {
        repeat(nodes) { i ->
            val cls = when (i % 3) {
                0 -> "Button"
                1 -> "TextView"
                else -> "Switch"
            }
            val flags = if (i % 4 == 0) " tap" else ""
            append("n").append(i).append(' ').append(cls).append(" \"element ")
            append(i).append('"').append(" #id").append(i).append(" [")
            append((i * 7) % 1000).append(",100][")
            append(((i * 7) % 1000) + 90).append(",160]").append(flags).append('\n')
        }
    }

    private fun obs(treeText: String, nodes: Int, image: Boolean = false) = Observation(
        packageName = "com.android.settings",
        activityName = "Settings",
        treeText = treeText,
        hash = "benchmark",
        nodeCount = nodes,
        truncated = false,
        screenshotBase64 = if (image) "QUJD" else null,
        imageWidth = if (image) 460 else 0,
        imageHeight = if (image) 1024 else 0,
        marksText = if (image) "1 -> n0 \"element 0\"\n2 -> n4 \"element 4\"" else null
    )

    @Test
    fun `benchmark prompt sizes across representative scenarios`() {
        val scenarios = listOf(
            Scenario(
                name = "first-step-small-screen",
                task = "Turn on Wi-Fi",
                observation = obs(tree(8), 8),
                history = emptyList(),
                lastError = null,
                screenBudgetChars = 4000,
                stepIndex = 0,
                maxSteps = 30
            ),
            Scenario(
                name = "mid-run-medium-screen",
                task = "Open the calendar and create an event tomorrow at 9am titled Team sync",
                observation = obs(tree(45), 45),
                history = listOf(
                    PromptBuilder.historyLine(0, "open_app Calendar", "opened com.android.calendar", true),
                    PromptBuilder.historyLine(1, "tap_node n4", "tapped", true),
                    PromptBuilder.historyLine(2, "type_text \"Team sync\"", "typed", false)
                ),
                lastError = null,
                screenBudgetChars = 4000,
                stepIndex = 6,
                maxSteps = 30
            ),
            Scenario(
                name = "late-run-large-screen",
                task = "Enable dark mode in the system settings",
                observation = obs(tree(120), 120).copy(truncated = true),
                history = (0 until 4).map { i ->
                    PromptBuilder.historyLine(i, "scroll direction down", "scrolled", false)
                } + PromptBuilder.historyLine(
                    4, "tap_node n7", "tapped; screen did not change", false
                ),
                lastError = null,
                screenBudgetChars = 4000,
                stepIndex = 20,
                maxSteps = 30
            ),
            Scenario(
                name = "vision-annotated",
                task = "Tap the first result in the list",
                observation = obs(tree(30), 30, image = true),
                history = listOf(
                    PromptBuilder.historyLine(0, "open_app Search", "opened", true)
                ),
                lastError = null,
                screenBudgetChars = 4000,
                stepIndex = 2,
                maxSteps = 30
            ),
            Scenario(
                name = "retry-after-rejection",
                task = "Reply to the latest message with \"on my way\"",
                observation = obs(tree(20), 20),
                history = listOf(
                    PromptBuilder.historyLine(0, "open_app Messages", "opened", true)
                ),
                lastError = "Missing \"action\". Use one of: tap, tap_node, swipe, scroll, " +
                    "type_text, press, open_app, open_url, wait, ask_user, done, fail",
                screenBudgetChars = 4000,
                stepIndex = 3,
                maxSteps = 30
            )
        )

        val rows = scenarios.map { s ->
            val prompt = PromptBuilder.userPrompt(
                task = s.task,
                observation = s.observation,
                history = s.history,
                lastError = s.lastError,
                screenBudgetChars = s.screenBudgetChars,
                stepIndex = s.stepIndex,
                maxSteps = s.maxSteps
            )
            Row(
                name = s.name,
                systemChars = prompt.system.length,
                userChars = prompt.user.length,
                totalChars = prompt.estimatedChars,
                estTokens = TokenBudget.estimateTokens(prompt.system + "\n" + prompt.user)
            )
        }

        val systemChars = rows.first().systemChars
        val markdown = buildString {
            appendLine("# Prompt benchmark (measured in unit tests)")
            appendLine()
            appendLine("Generated by `PromptBenchmarkTest` from the real `PromptBuilder` output.")
            appendLine("Sizes are literal character counts of the built prompts; tokens use")
            appendLine("`TokenBudget.estimateTokens` (chars/4 + 1 — an estimate, not a tokenizer).")
            appendLine("Wall-clock inference numbers are NOT produced here; they are collected")
            appendLine("on-device per run via RunMetrics and the audit log.")
            appendLine()
            appendLine("| Scenario | System chars | User chars | Total chars | Est. tokens |")
            appendLine("|---|---:|---:|---:|---:|")
            for (r in rows) {
                appendLine("| ${r.name} | ${r.systemChars} | ${r.userChars} | ${r.totalChars} | ${r.estTokens} |")
            }
            appendLine()
            appendLine("Fixed overhead: system prompt = $systemChars chars.")
        }

        val out = File(
            System.getProperty("benchmark.out") ?: "build/reports/prompt-benchmark.md"
        )
        out.parentFile?.mkdirs()
        out.writeText(markdown)

        // Sanity budgets: with default screen/history budgets no representative prompt may
        // blow past the LoopConfig.maxPromptChars ceiling (7000 + system + framing).
        for (r in rows) {
            assertTrue(
                "${r.name}: ${r.totalChars} chars exceeds the prompt ceiling",
                r.totalChars < 10_000
            )
            assertTrue(
                "${r.name}: est tokens ${r.estTokens} exceeds 3000",
                r.estTokens < 3_000
            )
        }
        assertTrue(out.isFile && out.readText().contains("first-step-small-screen"))
    }

    private data class Row(
        val name: String,
        val systemChars: Int,
        val userChars: Int,
        val totalChars: Int,
        val estTokens: Int
    )
}
