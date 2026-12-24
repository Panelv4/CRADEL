package dev.phoneagent.observation

/**
 * Pure scraping decisions for the accessibility-tree walk (Tier 3 fallback).
 *
 * Kept free of Android imports so CI unit tests prove the pruning rules that
 * [dev.phoneagent.observation.UiTreeBuilder] applies to every node:
 *  - a fully off-screen subtree cannot be seen or gestured on, so it is skipped
 *    entirely instead of being walked property-by-property;
 *  - an invisible node that is on screen (or has no usable bounds) is still
 *    walked, because its children may be visible — the deliberate existing
 *    behaviour for transparent wrappers.
 */
object ScrapePlan {

    /**
     * True when the whole subtree may be skipped without walking its children.
     *
     * Only invisible, non-empty, fully off-screen nodes are pruned: descendants of a
     * node whose bounds lie completely outside the screen are off-screen too, so no
     * descendant can be visible-to-user or receive a gesture.
     */
    fun pruneSubtree(
        visibleToUser: Boolean,
        boundsEmpty: Boolean,
        intersectsScreen: Boolean,
    ): Boolean = !visibleToUser && !boundsEmpty && !intersectsScreen
}
