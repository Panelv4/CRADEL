package dev.phoneagent.agent

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConversationIntentParserTest {
    @Test
    fun `greeting stays a conversation`() {
        val parsed = ConversationIntentParser.parse(
            """{"intent":"conversation","reply":"I'm doing well! How's your day going?","task":""}""",
            "Hey, how are you?"
        )
        assertEquals(ConversationIntent.Kind.CONVERSATION, parsed.kind)
        assertTrue(parsed.reply.contains("day"))
    }

    @Test
    fun `explicit task carries normalized task`() {
        val parsed = ConversationIntentParser.parse(
            """{"intent":"device_task","reply":"On it.","task":"Open Settings and turn on Wi-Fi"}""",
            "Please turn on Wi-Fi in Settings"
        )
        assertEquals(ConversationIntent.Kind.DEVICE_TASK, parsed.kind)
        assertEquals("Open Settings and turn on Wi-Fi", parsed.task)
    }

    @Test
    fun `imperative action fallback works when model ignores json`() {
        val parsed = ConversationIntentParser.parse("Sure, opening Settings now.", "Open Settings")
        assertEquals(ConversationIntent.Kind.DEVICE_TASK, parsed.kind)
        assertEquals("Open Settings", parsed.task)
    }

    @Test
    fun `polite device command is recognized when the model omits json`() {
        val parsed = ConversationIntentParser.parse("Sure, I'll do that.", "Could you open Settings?")
        assertEquals(ConversationIntent.Kind.DEVICE_TASK, parsed.kind)
        assertEquals("Could you open Settings?", parsed.task)
    }

    @Test
    fun `unstructured chat does not become a device action`() {
        val parsed = ConversationIntentParser.parse("That sounds like a lovely idea.", "What do you think about taking a walk?")
        assertEquals(ConversationIntent.Kind.CONVERSATION, parsed.kind)
        assertEquals("That sounds like a lovely idea.", parsed.reply)
    }

    // ---------------------------------------------------------------- P1 conversation examples

    @Test
    fun `ordinary questions stay conversation`() {
        for (question in listOf(
            "What is Bluetooth?",
            "Tell me about artificial intelligence.",
            "What do you think about my productivity?",
            "Explain what this application does.",
        )) {
            val parsed = ConversationIntentParser.parse(
                """{"intent":"conversation","reply":"Here is a thoughtful answer.","task":""}""",
                question,
            )
            assertEquals(
                ConversationIntent.Kind.CONVERSATION, parsed.kind,
                "expected conversation for: $question",
            )
        }
    }

    // ---------------------------------------------------------------- P1 device task examples

    @Test
    fun `explicit device instructions become device tasks`() {
        for (command in listOf(
            "Open Bluetooth settings.",
            "Launch WhatsApp.",
            "Open my Downloads folder.",
            "Turn on dark mode.",
        )) {
            val parsed = ConversationIntentParser.parse("On it.", command)
            assertEquals(
                ConversationIntent.Kind.DEVICE_TASK, parsed.kind,
                "expected device task for: $command",
            )
            assertEquals(command, parsed.task)
        }
    }

    // ---------------------------------------------------------------- P1 clarification

    @Test
    fun `model can ask for clarification directly`() {
        val parsed = ConversationIntentParser.parse(
            """{"intent":"clarification","reply":"Which app should I open?","task":""}""",
            "Open it",
        )
        assertEquals(ConversationIntent.Kind.CLARIFICATION_REQUIRED, parsed.kind)
        assertTrue(parsed.reply.contains("Which app"))
    }

    @Test
    fun `ambiguous exploration requests require clarification even when model calls them a task`() {
        for (text in listOf(
            "Explore my phone.",
            "See what's on my phone.",
            "Do whatever you want.",
        )) {
            val parsed = ConversationIntentParser.parse(
                """{"intent":"device_task","reply":"On it.","task":"Explore everything"}""",
                text,
            )
            assertEquals(
                ConversationIntent.Kind.CLARIFICATION_REQUIRED, parsed.kind,
                "expected clarification for: $text",
            )
            assertTrue(parsed.reply.contains("scoped request"), "must demand an explicit scope")
        }
    }

    @Test
    fun `ambiguous exploration requests are not answered as plain chat either`() {
        val parsed = ConversationIntentParser.parse(
            "Sure, tell me more about yourself!",
            "Go through my phone and tell me what you find.",
        )
        assertEquals(ConversationIntent.Kind.CLARIFICATION_REQUIRED, parsed.kind)
    }

    // ---------------------------------------------------------------- A: "task:" prefix

    @Test
    fun `task prefix forces a device task even when the model calls it chat`() {
        val parsed = ConversationIntentParser.parse(
            """{"intent":"conversation","reply":"Hmm, sure.","task":""}""",
            "task: open Clock",
        )
        assertEquals(ConversationIntent.Kind.DEVICE_TASK, parsed.kind)
        assertEquals("open Clock", parsed.task)
        val route = ChatRouter.route(parsed)
        assertTrue(route is ChatRoute.StartTask, "prefix must reach the agent loop")
    }

    @Test
    fun `task prefix survives a plain-text model reply and keeps the whole task`() {
        val parsed = ConversationIntentParser.parse(
            "Sure.",
            "task: Create a note called hello world",
        )
        assertEquals(ConversationIntent.Kind.DEVICE_TASK, parsed.kind)
        assertEquals("Create a note called hello world", parsed.task)
        assertTrue(parsed.reply.contains("device task"), "ack must say a task is starting")
    }

    @Test
    fun `task prefix does not hijack ordinary chat`() {
        val parsed = ConversationIntentParser.parse(
            """{"intent":"conversation","reply":"Nice weather today.","task":""}""",
            "tell me a joke",
        )
        // No prefix: the model's classification still decides (fallback rules unchanged).
        assertEquals(ConversationIntent.Kind.CONVERSATION, parsed.kind)
        assertEquals("Nice weather today.", parsed.reply)
    }

    // ---------------------------------------------------------------- B: profile goals

    @Test
    fun `profile goals route to the built-in setup flow not chat`() {
        val parsed = ConversationIntentParser.parse(
            """{"intent":"conversation","reply":"Sure!","task":""}""",
            "learn about me using my device",
        )
        assertEquals(ConversationIntent.Kind.PROFILE_SETUP, parsed.kind)
        assertTrue(parsed.reply.contains("Profile & memory"), "must point at the built-in flow")
        assertTrue(parsed.reply.contains("never read messages"), "must state the privacy line")
        assertTrue(ChatRouter.route(parsed) is ChatRoute.ProfileSetup)
    }

    @Test
    fun `task prefix still yields to a profile goal`() {
        val parsed = ConversationIntentParser.parse(
            """{"intent":"device_task","reply":"On it.","task":"Explore"}""",
            "task: learn about me using my device...",
        )
        assertEquals(ConversationIntent.Kind.PROFILE_SETUP, parsed.kind)
    }

    @Test
    fun `set up my profile routes to the profile flow`() {
        val parsed = ConversationIntentParser.parse(
            "Whatever you like.",
            "please set up my profile",
        )
        assertEquals(ConversationIntent.Kind.PROFILE_SETUP, parsed.kind)
    }

    // ---------------------------------------------------------------- advice vs action

    @Test
    fun `advice questions stay conversation even if the model starts a task`() {
        for (text in listOf(
            "How would I send a WhatsApp to Shreya?",
            "What calendar system should I use?",
            "I should probably message Ray",
        )) {
            val parsed = ConversationIntentParser.parse(
                """{"intent":"device_task","reply":"On it.","task":"$text"}""",
                text,
            )
            assertEquals(
                ConversationIntent.Kind.CONVERSATION,
                parsed.kind,
                "expected conversation for: $text",
            )
        }
    }

    @Test
    fun `explicit send still starts a device task`() {
        val parsed = ConversationIntentParser.parse(
            """{"intent":"device_task","reply":"On it.","task":"Send WhatsApp to Shreya saying hi"}""",
            "Send WhatsApp to Shreya saying hi",
        )
        assertEquals(ConversationIntent.Kind.DEVICE_TASK, parsed.kind)
        assertEquals("Send WhatsApp to Shreya saying hi", parsed.task)
    }

    @Test
    fun `premature done claims are rewritten to an honest ack`() {
        val parsed = ConversationIntentParser.parse(
            """{"intent":"device_task","reply":"I've sent the message to Shreya.","task":"Send hi to Shreya"}""",
            "Send hi to Shreya on WhatsApp",
        )
        assertEquals(ConversationIntent.Kind.DEVICE_TASK, parsed.kind)
        assertTrue(parsed.reply.contains("verified"), parsed.reply)
        assertFalse(parsed.reply.contains("I've sent"), parsed.reply)
    }

    @Test
    fun `task prefix premature done is also rewritten`() {
        val parsed = ConversationIntentParser.parse(
            """{"intent":"device_task","reply":"The alarm is set.","task":""}""",
            "task: set an alarm for 4:00 PM",
        )
        assertEquals(ConversationIntent.Kind.DEVICE_TASK, parsed.kind)
        assertEquals("set an alarm for 4:00 PM", parsed.task)
        assertTrue(parsed.reply.contains("verified"), parsed.reply)
    }

    @Test
    fun `a short answer to a pending time question continues the task`() {
        val parsed = ConversationIntentParser.parse(
            """{"intent":"conversation","reply":"Okay.","task":""}""",
            "4:00 PM",
            pendingClarification = "What time should I set the alarm?",
        )
        assertEquals(ConversationIntent.Kind.DEVICE_TASK, parsed.kind)
        assertTrue(parsed.task!!.contains("4:00 PM"), parsed.task)
        assertFalse(parsed.task!!.contains("04:00"), "must not rewrite 4:00 PM to 04:00")
    }

    @Test
    fun `a topic switch does not continue the pending task`() {
        val parsed = ConversationIntentParser.parse(
            """{"intent":"conversation","reply":"Sunny.","task":""}""",
            "anyway, how's the weather",
            pendingClarification = "What time should I set the alarm?",
        )
        assertEquals(ConversationIntent.Kind.CONVERSATION, parsed.kind)
    }
}
