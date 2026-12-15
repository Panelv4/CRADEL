package dev.phoneagent.observation

import dev.phoneagent.data.ObservationMode

/**
 * Pure decision logic for adaptive observation (spec: adaptive vision).
 *
 * The rule: the accessibility tree is the primary observation; a screenshot is captured
 * only when the tree is too thin to act on, or the user forced VISION mode. Screenshots
 * are the expensive resource (tokens, OEM rate limits, latency), so TEXT_ONLY/ADAPTIVE
 * never pay for one the tree can already answer.
 *
 * Password screens are ALWAYS excluded — that gate is not negotiable and lives here as an
 * explicit parameter so no call site can forget it.
 */
object ObservationStrategy {

    /** Below this many interesting nodes the tree is considered insufficient on its own. */
    const val MIN_NODES_FOR_TEXT_ONLY: Int = 8

    /** Below this many characters of tree text the screen is probably blank/custom-rendered. */
    const val MIN_TREE_CHARS_FOR_TEXT_ONLY: Int = 240

    fun shouldCaptureScreenshot(
        mode: ObservationMode,
        nodeCount: Int,
        treeText: String,
        passwordFieldsPresent: Boolean,
        /**
         * P5-3 (D26): the model asked via `request_screenshot`. Forces a capture in
         * ANY mode — except a password screen, which stays an absolute no (checked
         * first, before this flag can matter).
         */
        forceRequested: Boolean = false,
    ): Boolean {
        if (passwordFieldsPresent) return false
        if (forceRequested) return true
        return when (mode) {
            ObservationMode.TEXT_ONLY -> false
            ObservationMode.VISION -> true
            ObservationMode.ADAPTIVE -> treeInsufficient(nodeCount, treeText)
        }
    }

    /**
     * True when the accessibility tree alone is unlikely to be enough to pick the next
     * action: almost no nodes, or almost no text (custom-drawn UI, loading spinner,
     * game-like screens).
     */
    fun treeInsufficient(nodeCount: Int, treeText: String): Boolean =
        nodeCount < MIN_NODES_FOR_TEXT_ONLY || treeText.trim().length < MIN_TREE_CHARS_FOR_TEXT_ONLY
}
