package dev.phoneagent.agent

import kotlin.test.Test
import kotlin.test.assertTrue

class DonePostconditionTest {

    @Test
    fun `generic wifi done is not rewritten`() {
        val slots = TaskSlots.parse("r", "turn on wifi")
        val v = DonePostcondition.evaluate(
            task = "turn on wifi",
            summary = "wifi is on",
            treeText = """n0 Switch "Wi-Fi" #wifi [10,10][100,100] tap""",
            slots = slots,
        )
        assertTrue(v is DonePostcondition.Verdict.Verified)
        assertTrue(v.summary == "wifi is on")
    }

    @Test
    fun `sent claim without tree proof is unverified`() {
        val slots = TaskSlots.parse("r", "Send WhatsApp to Shreya saying hi")
        val v = DonePostcondition.evaluate(
            task = "Send WhatsApp to Shreya saying hi",
            summary = "I've sent the message to Shreya.",
            treeText = """n0 Text "WhatsApp" [0,0][10,10]""",
            slots = slots,
        )
        assertTrue(v is DonePostcondition.Verdict.Unverified)
        assertTrue(v.summary.contains("not verified"), v.summary)
        assertTrue(!v.summary.startsWith("I've sent"), v.summary)
    }

    @Test
    fun `message is verified only with recipient body and sent mark`() {
        val slots = TaskSlots.parse("r", "Send WhatsApp to Shreya saying hi")
        val tree = """
            n0 Text "Shreya" [0,0][10,10]
            n1 Text "hi" [0,20][10,30]
            n2 Text "delivered" [0,40][10,50]
        """.trimIndent()
        assertTrue(DonePostcondition.messageVerified(slots, tree))
        val v = DonePostcondition.evaluate(
            "Send WhatsApp to Shreya saying hi",
            "I've sent the message",
            tree,
            slots,
        )
        assertTrue(v is DonePostcondition.Verdict.Verified)
    }

    @Test
    fun `alarm 4 PM is not verified by 04 00`() {
        val slots = TaskSlots.parse("r", "Set an alarm for 4:00 PM")
        val amTree = """n0 Text "04:00" [0,0][10,10] n1 Text "Alarm" [0,20][10,30]"""
        assertTrue(!DonePostcondition.alarmVerified(slots, amTree))
        val pmTree = """n0 Text "16:00" [0,0][10,10] n1 Switch "On" [0,20][10,30] tap"""
        assertTrue(DonePostcondition.alarmVerified(slots, pmTree))
    }
}
