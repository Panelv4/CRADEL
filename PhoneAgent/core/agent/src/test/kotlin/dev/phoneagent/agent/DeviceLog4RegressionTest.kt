package dev.phoneagent.agent

import dev.phoneagent.llm.ChatCompletionResponse
import dev.phoneagent.llm.ChatMessage
import dev.phoneagent.llm.LlmBackend
import dev.phoneagent.llm.LlmFailure
import dev.phoneagent.llm.RateLimitFallbackBackend
import dev.phoneagent.observation.UiNode
import dev.phoneagent.observation.UiNoiseFilter
import dev.phoneagent.recovery.ProviderRetryPolicy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceLog4RegressionTest {

    // 1. CRADEL's own voice orb / banner are not targets in another app

    private val own = "dev.phoneagent"
    private val youtube = "com.google.android.youtube"
    private val orb = UiNode("n3", "android.view.View", contentDescription = "orb", clickable = true, packageName = own)
    private val app = UiNode("n4", "android.widget.FrameLayout", packageName = youtube)

    @Test
    fun `own overlay is dropped even when it is the focused window`() {
        for (focused in listOf(own, youtube, null)) {
            val kept = UiNoiseFilter.filterRoots(listOf(orb, app), own, focused) { it === orb }
            assertEquals("focused=$focused", listOf(app), kept)
            assertFalse("n3" in UiNoiseFilter.nodeIds(kept.single()))
        }
    }

    @Test
    fun `own activity stays readable and lone overlay is not emptied`() {
        val activity = UiNode("n1", "android.widget.FrameLayout", packageName = own)
        val keyboard = UiNode("n2", "android.view.View", packageName = "com.keyboard")
        assertTrue(activity in UiNoiseFilter.filterRoots(listOf(activity, keyboard), own, own) { false })
        assertEquals(listOf(orb), UiNoiseFilter.filterRoots(listOf(orb), own, own) { true })
    }

    // 2. 429 message and optional fallback

    private val groq429 = "Rate limit reached for model `openai/gpt-oss-120b` on tokens per minute " +
        "(TPM): Limit 8000, Used 6500, Requested 2400. Please try again in 6.7s."

    @Test
    fun `rate limit message names the TPM limit`() {
        val message = ProviderRetryPolicy.rateLimitMessage(groq429)
        assertTrue(message, "TPM (tokens per minute) limit of 8000" in message)
        assertTrue(message, "Wait 6.7s" in message)
        assertTrue("RPD" in ProviderRetryPolicy.rateLimitMessage("on requests per day (RPD): Limit 1000"))
    }

    private fun backend(name: String, failure: LlmFailure? = null) = object : LlmBackend {
        override val description = name
        override suspend fun complete(messages: List<ChatMessage>, temperature: Double, maxTokens: Int): ChatCompletionResponse {
            failure?.let { throw it }
            return ChatCompletionResponse(
                choices = listOf(ChatCompletionResponse.Choice(message = ChatMessage.assistant(name))),
            )
        }
    }

    private suspend fun answer(b: LlmBackend): String = try {
        b.complete(listOf(ChatMessage.user("hi")), 0.0, 8).choices.first().message?.content.toString()
    } catch (h: LlmFailure.Http) {
        "HTTP ${h.code}"
    }

    @Test
    fun `fallback is used only for 429`() = runTest {
        val fallback: suspend () -> RateLimitFallbackBackend.Fallback? =
            { RateLimitFallbackBackend.Fallback(backend("spare"), allowsImages = false) }
        val limited = backend("main", LlmFailure.Http(429, groq429))
        assertEquals("spare", answer(RateLimitFallbackBackend(limited, fallback)))
        assertEquals("HTTP 429", answer(RateLimitFallbackBackend(limited) { null }))
        val broken = backend("main", LlmFailure.Http(500, "boom"))
        assertEquals("HTTP 500", answer(RateLimitFallbackBackend(broken, fallback)))
    }

    // 3. YouTube token trim and the raw-tap rule

    private val tree = """
        n1 FrameLayout #reel_player_page_frame0 [0,0][1080,2400] scroll
        n2 TextView "1.2M views" [0,0][10,10]
        n3 TextView "3 days ago" [0,0][10,10]
        n4 TextView "0:12 / 0:58" [0,0][10,10]
        n5 Button "like this video along with 12,345 other people" [0,0][10,10] tap
        n6 TextView "Funny cats" [0,0][10,10]
    """.trimIndent()

    @Test
    fun `youtube metadata is trimmed but controls and titles stay`() {
        val trimmed = UiNoiseFilter.trimPromptTree(tree, youtube, "play a short")
        for (kept in listOf("reel_player_page_frame0", "n5 Button", "Funny cats")) assertTrue(kept, kept in trimmed)
        for (gone in listOf("1.2M views", "3 days ago", "0:12")) assertFalse(gone, gone in trimmed)
    }

    @Test
    fun `metadata stays when asked for and in other apps`() {
        assertEquals(tree, UiNoiseFilter.trimPromptTree(tree, youtube, "how many views does it have"))
        assertEquals(tree, UiNoiseFilter.trimPromptTree(tree, "com.whatsapp", "play a short"))
    }

    @Test
    fun `system prompt discourages raw taps after a screen change`() {
        assertTrue("repeat it or tap raw x,y" in PromptBuilder.systemPrompt())
    }
}
