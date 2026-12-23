package dev.phoneagent.actions

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import dev.phoneagent.hands.HandEvents
import dev.phoneagent.hands.HandsBus
import dev.phoneagent.hands.ScreenRect

/**
 * Text entry with two strategies:
 *  1. ACTION_SET_TEXT on the target (or currently focused) editable node. Atomic, does not
 *     depend on keyboard layout, and is what we prefer.
 *  2. Clipboard + ACTION_PASTE as a fallback, for views that ignore SET_TEXT (some browsers
 *     and WebViews do).
 *
 * Miniature hands: after each REAL successful text operation a fire-and-forget event is
 * emitted on [HandsBus] with the real field's screen bounds — a selection gesture when the
 * field is really focused, alternating-finger typing synced to the real character count
 * when text is really set, and a source-to-destination transfer when the clipboard path
 * really ran. Emission is non-blocking and strictly post-success: execution is never
 * delayed and the hands never depict typing that did not happen.
 */
class TextInput(private val service: AccessibilityService) {

    sealed interface Outcome {
        data object Success : Outcome
        data class Failure(val reason: String) : Outcome
    }

    fun setText(target: AccessibilityNodeInfo?, text: String): Outcome {
        val node = target ?: focusedEditable()
            ?: return Outcome.Failure("No editable field found. Focus one first, then type.")

        if (!node.isEditable) {
            return Outcome.Failure("Node is not editable (${node.className}).")
        }

        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val bounds = boundsOf(node)
        HandsBus.emit(HandEvents.fieldSelected(bounds))

        val args = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                text
            )
        }
        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            // The text was really set: fingers type exactly this many characters.
            HandsBus.emit(HandEvents.typedText(bounds, text.length))
            return Outcome.Success
        }
        return pasteInto(node, text)
    }

    fun appendText(target: AccessibilityNodeInfo?, text: String): Outcome {
        val existing = target?.text?.toString().orEmpty()
        return setText(target, existing + text)
    }

    fun focus(target: AccessibilityNodeInfo?): Boolean {
        val node = target ?: focusedEditable() ?: return false
        return node.performAction(AccessibilityNodeInfo.ACTION_FOCUS) ||
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    fun clearText(target: AccessibilityNodeInfo?): Outcome = setText(target, "")

    private fun pasteInto(node: AccessibilityNodeInfo, text: String): Outcome {
        val clipboard = service.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return Outcome.Failure("Clipboard unavailable; SET_TEXT was rejected.")
        clipboard.setPrimaryClip(ClipData.newPlainText("phoneagent", text))
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        return if (node.performAction(AccessibilityNodeInfo.ACTION_PASTE)) {
            // A real clipboard copy-then-paste ran: hands travel between source and
            // destination, then type in the pasted length.
            val bounds = boundsOf(node)
            HandsBus.emit(HandEvents.copyTransfer(bounds))
            HandsBus.emit(HandEvents.typedText(bounds, text.length))
            Outcome.Success
        } else {
            Outcome.Failure("Both SET_TEXT and PASTE were rejected by this field.")
        }
    }

    /** The real screen bounds of the field being operated on. */
    private fun boundsOf(node: AccessibilityNodeInfo): ScreenRect? {
        val r = Rect()
        node.getBoundsInScreen(r)
        if (r.right <= r.left || r.bottom <= r.top) return null
        return ScreenRect(r.left, r.top, r.right, r.bottom)
    }

    private fun focusedEditable(): AccessibilityNodeInfo? {
        val root = service.rootInActiveWindow ?: return null
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null && focused.isEditable) return focused

        // Fall back to a breadth-first search for the first editable node.
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var guard = 0
        while (queue.isNotEmpty() && guard++ < 2000) {
            val node = queue.removeFirst()
            if (node.isEditable && node.isVisibleToUser) return node
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }
}
