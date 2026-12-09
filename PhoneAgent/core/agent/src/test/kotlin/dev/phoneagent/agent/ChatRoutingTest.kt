package dev.phoneagent.agent

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * P1 routing invariants: conversation never reaches the task pipeline, explicit device
 * instructions always do, and ambiguous input always comes back as a question.
 */
class ChatRoutingTest {

    @Test
    fun `conversation route can never start device execution`() {
        val intent = ConversationIntent(
            ConversationIntent.Kind.CONVERSATION,
            "Bluetooth is a short-range wireless standard…",
        )
        val route = ChatRouter.route(intent)
        assertTrue(route is ChatRoute.Reply, "conversation must be a plain reply, was $route")
        assertEquals("Bluetooth is a short-range wireless standard…", (route as ChatRoute.Reply).text)
    }

    @Test
    fun `explicit device instruction routes to the task pipeline`() {
        val intent = ConversationIntent(
            ConversationIntent.Kind.DEVICE_TASK,
            "On it.",
            task = "Launch WhatsApp",
        )
        val route = ChatRouter.route(intent)
        assertTrue(route is ChatRoute.StartTask, "device task must start execution, was $route")
        route as ChatRoute.StartTask
        assertEquals("Launch WhatsApp", route.task)
        assertEquals("On it.", route.ack)
    }

    @Test
    fun `ambiguous instruction routes to a clarification question, never to execution`() {
        val intent = ConversationIntent(
            ConversationIntent.Kind.CLARIFICATION_REQUIRED,
            "What exactly should I look at?",
        )
        val route = ChatRouter.route(intent)
        assertTrue(route is ChatRoute.AskClarification, "ambiguous input must ask, was $route")
        assertEquals("What exactly should I look at?", (route as ChatRoute.AskClarification).question)
    }

    @Test
    fun `task route never degrades into a conversational substitute`() {
        // Even with a blank task, DEVICE_TASK stays a StartTask (the UI falls back to
        // the raw user text) — it must not become a Reply.
        val intent = ConversationIntent(ConversationIntent.Kind.DEVICE_TASK, "On it.", task = null)
        val route = ChatRouter.route(intent)
        assertTrue(route is ChatRoute.StartTask, "was $route")
    }
}
