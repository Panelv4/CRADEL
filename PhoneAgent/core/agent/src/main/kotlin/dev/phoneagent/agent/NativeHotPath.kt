package dev.phoneagent.agent

import dev.phoneagent.actions.Action

/**
 * Compile a first device action from typed slots — no model round-trip.
 *
 * Speculation (partial speech) may only **open** an app. Commit may fire
 * AlarmClock / calendar insert intents. Send / save / SKIP_UI side effects
 * that deliver a message are never produced here.
 */
object NativeHotPath {

    private val NOT_A_PERSON = setOf(
        "me", "you", "him", "her", "them", "us", "someone", "somebody",
        "please", "the", "my", "your",
    )

    /**
     * Mid-utterance: open the target app so it is warming while they finish.
     * Never SetAlarm / CreateEvent / Send.
     */
    fun speculate(transcript: String): Action? {
        val slots = TaskSlots.parse("partial", transcript)
        return openOnly(slots)
    }

    /**
     * Final utterance / agent-loop step 0. Alarm and calendar use native
     * intents when time is unambiguous. Messaging still only opens the app
     * (ActionOrder still owns Send).
     */
    fun commit(slots: TaskSlots): Action? {
        return when (slots.kind) {
            TaskSlots.Kind.ALARM -> {
                val t = slots.time
                if (t == null || slots.timeAmbiguous) {
                    Action.OpenApp(slots.app ?: "Clock")
                } else {
                    Action.SetAlarm(hour24 = t.hour24, minute = t.minute, message = slots.title)
                }
            }
            TaskSlots.Kind.CALENDAR -> {
                val t = slots.time
                val title = slots.title
                if (t == null || slots.timeAmbiguous || title.isNullOrBlank()) {
                    Action.OpenApp(slots.app ?: "Calendar")
                } else {
                    Action.CreateEvent(title = title, hour24 = t.hour24, minute = t.minute)
                }
            }
            TaskSlots.Kind.MESSAGE -> openOnly(slots)
            TaskSlots.Kind.OTHER -> null
        }
    }

    private fun openOnly(slots: TaskSlots): Action? {
        return when (slots.kind) {
            TaskSlots.Kind.MESSAGE -> {
                val who = slots.recipient ?: return null
                if (who.length < 3 || who.lowercase() in NOT_A_PERSON) return null
                Action.OpenApp(slots.app ?: "WhatsApp")
            }
            TaskSlots.Kind.ALARM -> Action.OpenApp(slots.app ?: "Clock")
            TaskSlots.Kind.CALENDAR -> Action.OpenApp(slots.app ?: "Calendar")
            TaskSlots.Kind.OTHER -> null
        }
    }
}
