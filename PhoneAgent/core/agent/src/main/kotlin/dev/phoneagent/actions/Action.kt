package dev.phoneagent.actions

import dev.phoneagent.observation.Rect2

/**
 * The complete action vocabulary. One action per model step, matching the JSON schema in
 * the system prompt. Kept Android-free so parsing/validation is unit tested.
 */
sealed interface Action {
    val name: String

    data class Tap(val x: Int, val y: Int) : Action {
        override val name = "tap"
    }

    /** Preferred over [Tap]: resolved against the last snapshot by node id. */
    data class TapNode(val nodeId: String) : Action {
        override val name = "tap_node"
    }

    data class Swipe(
        val x1: Int, val y1: Int, val x2: Int, val y2: Int, val durationMs: Long = 300
    ) : Action {
        override val name = "swipe"
    }

    /** Scrolls a container (by node id) or the screen when nodeId is null. */
    data class Scroll(val nodeId: String?, val direction: String, val amount: Int = 1) : Action {
        override val name = "scroll"
    }

    data class TypeText(val text: String, val nodeId: String? = null) : Action {
        override val name = "type_text"
    }

    /** back | home | recents | notifications | quick_settings | lock. */
    data class Press(val button: String) : Action {
        override val name = "press"
    }

    data class OpenApp(val packageOrName: String) : Action {
        override val name = "open_app"
    }

    data class OpenUrl(val url: String) : Action {
        override val name = "open_url"
    }

    data class Wait(val ms: Long) : Action {
        override val name = "wait"
    }

    data class AskUser(val question: String) : Action {
        override val name = "ask_user"
    }

    data class Done(val summary: String) : Action {
        override val name = "done"
    }

    data class Fail(val reason: String) : Action {
        override val name = "fail"
    }

    /**
     * P5-3 (D16/D26): ask for a fresh screenshot in the NEXT observation — the
     * TEXT_ONLY escape hatch. Not a device action: nothing is tapped or changed;
     * capture still obeys the password-screen gate and the P2-4 consent gate.
     */
    data object RequestScreenshot : Action {
        override val name = "request_screenshot"
    }

    /**
     * P4: read-only file inspection. Never writes, never executes. `path` is an
     * absolute filesystem path (app dirs read directly; shared storage goes through
     * a user-granted Storage Access Framework tree). `query` is an optional
     * case-insensitive search over the file's lines (grep-style); on a directory it
     * filters the listing. The result is TEXT fed back to the model as untrusted
     * data — inspecting a file can never authorize anything.
     */
    data class ReadFile(val path: String, val query: String? = null) : Action {
        override val name = "read_file"
    }

    /**
     * Android AlarmClock.ACTION_SET_ALARM. Faster than tapping Clock.
     * Still not proof the alarm exists — DonePostcondition checks the tree.
     */
    data class SetAlarm(
        val hour24: Int,
        val minute: Int,
        val message: String? = null,
    ) : Action {
        override val name = "set_alarm"
    }

    /**
     * Calendar insert intent (pre-filled editor or provider write).
     * Not proof the event was saved — DonePostcondition checks the tree.
     */
    data class CreateEvent(
        val title: String,
        val hour24: Int,
        val minute: Int,
    ) : Action {
        override val name = "create_event"
    }

    /**
     * Look up phone numbers for a contact by name (Tier-1 ContentProvider query —
     * no UI traversal). Single match → Success; several numbers → Ambiguous.
     */
    data class SearchContacts(val query: String) : Action {
        override val name = "search_contacts"
    }

    /**
     * Send an SMS to [recipient] (contact name or number) with [message].
     * Tier-1: SEND_SMS permission → SmsManager, else ACTION_SENDTO handoff.
     */
    data class SendSms(
        val recipient: String,
        val message: String,
    ) : Action {
        override val name = "send_sms"
    }

    /**
     * Open a WhatsApp chat with [recipient] (contact name or number), [message]
     * prefilled. Tier-1 intent handoff — never claims a headless send.
     */
    data class SendWhatsApp(
        val recipient: String,
        val message: String,
    ) : Action {
        override val name = "send_whatsapp"
    }
}

/** Bounds-checked text for a node's on-screen box. */
fun Rect2.contains(x: Int, y: Int): Boolean =
    x >= left && x <= right && y >= top && y <= bottom
