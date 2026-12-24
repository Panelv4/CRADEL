package dev.phoneagent.observation

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tier-3 scraping pruning contract: off-screen invisible subtrees are skipped
 * entirely (latency), while invisible on-screen wrappers are still walked
 * (their children may be visible — the deliberate existing behaviour).
 */
class ScrapePlanTest {

    @Test
    fun `visible nodes are never pruned`() {
        assertFalse(ScrapePlan.pruneSubtree(visibleToUser = true, boundsEmpty = false, intersectsScreen = true))
        assertFalse(ScrapePlan.pruneSubtree(visibleToUser = true, boundsEmpty = false, intersectsScreen = false))
    }

    @Test
    fun `invisible fully off-screen subtrees are pruned`() {
        assertTrue(ScrapePlan.pruneSubtree(visibleToUser = false, boundsEmpty = false, intersectsScreen = false))
    }

    @Test
    fun `invisible on-screen wrappers are still walked for visible children`() {
        assertFalse(ScrapePlan.pruneSubtree(visibleToUser = false, boundsEmpty = false, intersectsScreen = true))
    }

    @Test
    fun `nodes without usable bounds are still walked`() {
        assertFalse(ScrapePlan.pruneSubtree(visibleToUser = false, boundsEmpty = true, intersectsScreen = false))
        assertFalse(ScrapePlan.pruneSubtree(visibleToUser = false, boundsEmpty = true, intersectsScreen = true))
    }
}
