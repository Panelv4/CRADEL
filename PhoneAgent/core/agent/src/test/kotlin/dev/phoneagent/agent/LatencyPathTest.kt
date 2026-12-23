package dev.phoneagent.agent

import dev.phoneagent.actions.Action
import dev.phoneagent.llm.ChatCompletionRequest
import dev.phoneagent.llm.ChatCompletionResponse
import dev.phoneagent.llm.ChatMessage
import dev.phoneagent.llm.LlmBackend
import dev.phoneagent.llm.resolveReasoningEffort
import dev.phoneagent.observation.UiChangeSignal
import dev.phoneagent.observation.awaitUiUpdate
import dev.phoneagent.tools.LookupCache
import dev.phoneagent.tools.ToolResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LatencyPathTest {

    private class Backend : LlmBackend {
        var calls = 0
        override val description = "fake"
        override suspend fun complete(
            messages: List<ChatMessage>,
            temperature: Double,
            maxTokens: Int,
        ): ChatCompletionResponse {
            calls++
            val reply = """{"action":"done","params":{"summary":"ok"}}"""
            return ChatCompletionResponse(
                choices = listOf(ChatCompletionResponse.Choice(message = ChatMessage.assistant(reply))),
            )
        }
    }

    private class Screen : ScreenObserver {
        var reads = 0
        override suspend fun observe(): Observation {
            reads++
            return Observation("com.example", "Main", "n0 Button \"x\" tap", "h$reads", 1, false)
        }
    }

    private class NativeRunner(private val handedOff: Boolean = false) : ActionRunner {
        val actions = mutableListOf<Action>()
        override suspend fun run(action: Action): String {
            actions.add(action)
            return "OK"
        }
        override fun handlesNative() = true
        override fun handlesNatively(action: Action) = action is Action.SetAlarm
        override fun lastToolResult(): ToolResult =
            ToolResult.Success(data = mapOf("handedOff" to handedOff), summary = "Alarm intent sent")
    }

    private fun config(task: String) =
        LoopConfig(task = task, maxSteps = 4, maxRuntimeMs = 60_000, historyKeepVerbatim = 2, loopAbortThreshold = 3)

    // ---- (a) hot path / Tier 1 skip observe and settle

    @Test
    fun `hot path alarm never observes, settles or calls the model`() = runTest {
        val backend = Backend()
        val screen = Screen()
        val logs = mutableListOf<String>()
        val loop = AgentLoop(
            backend, screen, NativeRunner(), config("Set an alarm for 4:00 PM"),
            options = AgentLoopOptions(finishSingleNativeCommand = true, stepLog = { logs.add(it) }),
        )
        val outcome = loop.run()

        assertTrue("$outcome", outcome is RunOutcome.Success)
        assertEquals(0, screen.reads)
        assertEquals(0, backend.calls)
        assertEquals(0L, currentTime)
        val latencies = loop.state.value.steps.single().latenciesMs!!
        assertEquals(0L, latencies["observe"])
        assertEquals(0L, latencies["settle"])
        for (stage in listOf("hotpath", "llm", "policy", "execute")) assertTrue(stage, stage in latencies)
        assertTrue(logs.single().contains("observe=0ms"))
        assertEquals(RunStatus.UNVERIFIED, loop.state.value.status)
    }

    @Test
    fun `compound alarm task still goes back to the model without observing`() = runTest {
        val backend = Backend()
        val screen = Screen()
        AgentLoop(
            backend, screen, NativeRunner(), config("Set an alarm for 4:00 PM and then open Maps"),
            options = AgentLoopOptions(finishSingleNativeCommand = true),
        ).run()
        assertEquals(0, screen.reads)
        assertEquals(1, backend.calls)
    }

    @Test
    fun `a refused foreground falls back to the normal observe path`() = runTest {
        val screen = Screen()
        AgentLoop(
            Backend(), screen, NativeRunner(), config("Set an alarm for 4:00 PM"),
            options = AgentLoopOptions(nativeStartAllowed = { false }),
        ).run()
        assertTrue(screen.reads >= 1)
    }

    @Test
    fun `hot path handoff is verified by the next observation only`() = runTest {
        val screen = Screen()
        val loop = AgentLoop(
            Backend(), screen, NativeRunner(handedOff = true), config("Set an alarm for 4:00 PM"),
        )
        loop.run()
        assertEquals(1, screen.reads)
        assertEquals(0L, loop.state.value.steps.first().latenciesMs!!["settle"])
    }

    @Test
    fun `single command matcher is strict`() {
        assertTrue(SingleCommand.isPlainAlarm("Set an alarm for 7:30 am"))
        assertTrue(SingleCommand.isPlainAlarm("please wake me up at 6"))
        assertFalse(SingleCommand.isPlainAlarm("set an alarm for 7 and text Mom"))
        assertFalse(SingleCommand.isPlainAlarm("set an alarm for 7 tomorrow"))
    }

    // ---- (b) event wait

    @Test
    fun `event wait returns as soon as the UI changes`() = runTest {
        val signal = UiChangeSignal { testScheduler.currentTime }
        val revision = signal.revisions.value.number
        launch { delay(30); signal.invalidate() }
        awaitUiUpdate(revision, 450) { r, t -> signal.awaitAfter(r, t) }
        assertEquals(30L, currentTime)
    }

    @Test
    fun `event wait times out cleanly without an event`() = runTest {
        val signal = UiChangeSignal { testScheduler.currentTime }
        awaitUiUpdate(signal.revisions.value.number, 450) { r, t -> signal.awaitAfter(r, t) }
        assertEquals(450L, currentTime)
    }

    // ---- (c) lookup cache

    @Test
    fun `cache hit avoids a repeat lookup until invalidated`() {
        var loads = 0
        val cache = LookupCache { loads++; mapOf("maps" to "com.google.android.apps.maps") }
        cache.get()
        cache.get()
        assertEquals(1, loads)
        cache.invalidate()
        cache.get()
        assertEquals(2, loads)
    }

    @Test
    fun `failed load is not cached`() {
        var loads = 0
        val cache = LookupCache<String> { loads++; null }
        assertNull(cache.get())
        assertNull(cache.get())
        assertEquals(2, loads)
    }

    // ---- reasoning_effort flag

    @Test
    fun `reasoning effort is opt-in and omitted from the wire when unset`() {
        assertEquals("low", resolveReasoningEffort("", "openai/gpt-oss-120b"))
        assertNull(resolveReasoningEffort("", "gemini-3.1-flash-lite"))
        assertNull(resolveReasoningEffort("off", "openai/gpt-oss-120b"))
        assertEquals("high", resolveReasoningEffort("High", "anything"))
        val json = Json { explicitNulls = false; encodeDefaults = true }
        val request = ChatCompletionRequest(model = "m", messages = emptyList())
        assertFalse("reasoning_effort" in json.encodeToString(ChatCompletionRequest.serializer(), request))
        assertTrue(
            "\"reasoning_effort\":\"low\"" in json.encodeToString(
                ChatCompletionRequest.serializer(), request.copy(reasoningEffort = "low"),
            ),
        )
    }
}
