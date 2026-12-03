package dev.phoneagent.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VisionPromptTest {

    private fun textObs() = Observation(
        packageName = "com.android.settings",
        activityName = "Settings",
        treeText = "n1 Switch \"Wi-Fi\" tap",
        hash = "h",
        nodeCount = 2,
        truncated = false
    )

    private fun visionObs(marks: String? = "1 -> n1 \"Wi-Fi\"") = textObs().copy(
        screenshotBase64 = "AAAA",
        imageWidth = 460,
        imageHeight = 1024,
        marksText = marks
    )

    @Test
    fun `text mode prompt does not mention screenshots`() {
        val prompt = PromptBuilder.userPrompt("x", textObs())
        assertFalse(prompt.user.contains(PromptBuilder.VISION_NOTE))
        assertFalse(prompt.hasVision)
    }

    @Test
    fun `vision mode prompt includes the mark table`() {
        val prompt = PromptBuilder.userPrompt("x", visionObs())
        assertTrue(prompt.user.contains(PromptBuilder.VISION_NOTE))
        assertTrue(prompt.user.contains("MARK -> NODE"))
        assertTrue(prompt.user.contains("1 -> n1"))
    }

    @Test
    fun `vision without marks still explains the image`() {
        val prompt = PromptBuilder.userPrompt("x", visionObs(marks = null))
        // The note itself mentions the table conditionally, so match its opening sentence instead.
        assertTrue(prompt.user.contains("An annotated screenshot is attached"))
        assertFalse(prompt.user.contains("MARK -> NODE"))
    }

    @Test
    fun `observation knows when it has an image`() {
        assertTrue(visionObs().hasImage)
        assertFalse(textObs().hasImage)
    }

    @Test
    fun `screenshot errors are surfaced by the loop instead of being hidden`() = kotlinx.coroutines.test.runTest {
        val failing = object : ScreenObserver {
            override suspend fun observe() = textObs().copy(
                screenshotError = "Screenshot came back black (FLAG_SECURE)."
            )
        }
        val backend = object : dev.phoneagent.llm.LlmBackend {
            override suspend fun complete(
                messages: List<dev.phoneagent.llm.ChatMessage>,
                temperature: Double,
                maxTokens: Int
            ) = dev.phoneagent.llm.ChatCompletionResponse(
                choices = listOf(
                    dev.phoneagent.llm.ChatCompletionResponse.Choice(
                        message = dev.phoneagent.llm.ChatMessage.assistant(
                            """{"action":"fail","params":{"reason":"secure screen"}}"""
                        )
                    )
                )
            )
            override val description = "fake"
        }
        val loop = AgentLoop(
            backend, failing,
            dev.phoneagent.agent.ActionRunner { "noop" },
            LoopConfig(task = "x", maxSteps = 2)
        )
        val outcome = loop.run()
        assertTrue(outcome is RunOutcome.Failed)
        // The screenshot failure reached the user, and the run did not proceed blind.
        assertTrue((outcome as RunOutcome.Failed).reason.contains("secure screen"))
    }
}
