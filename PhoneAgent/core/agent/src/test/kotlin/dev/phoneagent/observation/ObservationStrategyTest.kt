package dev.phoneagent.observation

import dev.phoneagent.data.ObservationMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ObservationStrategyTest {

    private val richTree = "n1 Button \"OK\" #ok [0,0][100,100] tap\n".repeat(10) +
        "n2 TextView \"some readable label\" [0,0][100,50]\n".repeat(10)

    @Test
    fun `text only never captures`() {
        assertFalse(
            ObservationStrategy.shouldCaptureScreenshot(
                ObservationMode.TEXT_ONLY, nodeCount = 0, treeText = "", passwordFieldsPresent = false
            )
        )
        assertFalse(
            ObservationStrategy.shouldCaptureScreenshot(
                ObservationMode.TEXT_ONLY, nodeCount = 50, treeText = richTree,
                passwordFieldsPresent = false
            )
        )
    }

    @Test
    fun `vision always captures when no password field`() {
        assertTrue(
            ObservationStrategy.shouldCaptureScreenshot(
                ObservationMode.VISION, nodeCount = 50, treeText = richTree,
                passwordFieldsPresent = false
            )
        )
    }

    @Test
    fun `password screens never capture in any mode`() {
        for (mode in ObservationMode.entries) {
            assertFalse(
                "mode=$mode must not capture on a password screen",
                ObservationStrategy.shouldCaptureScreenshot(
                    mode, nodeCount = 0, treeText = "", passwordFieldsPresent = true
                )
            )
        }
    }

    @Test
    fun `adaptive captures only when the tree is thin`() {
        // Rich tree: no screenshot.
        assertFalse(
            ObservationStrategy.shouldCaptureScreenshot(
                ObservationMode.ADAPTIVE, nodeCount = 40, treeText = richTree,
                passwordFieldsPresent = false
            )
        )
        // Too few nodes.
        assertTrue(
            ObservationStrategy.shouldCaptureScreenshot(
                ObservationMode.ADAPTIVE, nodeCount = 3, treeText = richTree,
                passwordFieldsPresent = false
            )
        )
        // Almost no text (custom-drawn / loading screen).
        assertTrue(
            ObservationStrategy.shouldCaptureScreenshot(
                ObservationMode.ADAPTIVE, nodeCount = 20, treeText = "…",
                passwordFieldsPresent = false
            )
        )
    }

    @Test
    fun `forceRequested captures even in text-only mode (D26)`() {
        assertTrue(
            ObservationStrategy.shouldCaptureScreenshot(
                ObservationMode.TEXT_ONLY, nodeCount = 50, treeText = richTree,
                passwordFieldsPresent = false, forceRequested = true,
            )
        )
        // and it does not change the unforced decision
        assertFalse(
            ObservationStrategy.shouldCaptureScreenshot(
                ObservationMode.TEXT_ONLY, nodeCount = 50, treeText = richTree,
                passwordFieldsPresent = false, forceRequested = false,
            )
        )
    }

    @Test
    fun `password screen wins over forceRequested — never a capture`() {
        for (mode in ObservationMode.entries) {
            assertFalse(
                "mode=$mode must not capture even when forced",
                ObservationStrategy.shouldCaptureScreenshot(
                    mode, nodeCount = 0, treeText = "",
                    passwordFieldsPresent = true, forceRequested = true,
                )
            )
        }
    }

    @Test
    fun `tree insufficiency thresholds are the documented ones`() {
        assertFalse(
            ObservationStrategy.treeInsufficient(
                ObservationStrategy.MIN_NODES_FOR_TEXT_ONLY, richTree
            )
        )
        assertTrue(
            ObservationStrategy.treeInsufficient(
                ObservationStrategy.MIN_NODES_FOR_TEXT_ONLY - 1, richTree
            )
        )
        assertTrue(ObservationStrategy.treeInsufficient(40, "   "))
        assertFalse(ObservationStrategy.treeInsufficient(40, richTree))
    }
}
