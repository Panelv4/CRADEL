package dev.phoneagent.observation

import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class UiChangeSignalTest {
    @Test
    fun `new events invalidate captured revision and conflate without a queue`() = runTest {
        val signal = UiChangeSignal { testScheduler.currentTime }
        val first = signal.revisions.value
        repeat(1000) { signal.invalidate() }
        assertFalse(signal.isCurrent(first))
        assertEquals(1000L, signal.revisions.value.number)
        assertTrue(signal.isCurrent(signal.revisions.value))
    }

    @Test
    fun `no prior event is immediately quiet`() = runTest {
        val signal = UiChangeSignal { testScheduler.currentTime }
        assertEquals(UiChangeSignal.QuietResult.QUIET, signal.awaitQuiet(250, 3000))
    }

    @Test
    fun `new event extends quiet period without polling`() = runTest {
        val signal = UiChangeSignal { testScheduler.currentTime }
        signal.invalidate()
        val waiting = async { signal.awaitQuiet(250, 3000) }
        runCurrent()
        advanceTimeBy(200)
        signal.invalidate()
        runCurrent()
        advanceTimeBy(249)
        runCurrent()
        assertFalse(waiting.isCompleted)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(UiChangeSignal.QuietResult.QUIET, waiting.await())
    }

    @Test
    fun `event storm stops at the bounded timeout`() = runTest {
        val signal = UiChangeSignal { testScheduler.currentTime }
        signal.invalidate()
        val waiting = async { signal.awaitQuiet(250, 500) }
        val events = launch {
            repeat(10) {
                kotlinx.coroutines.delay(100)
                signal.invalidate()
            }
        }
        advanceTimeBy(500)
        runCurrent()
        assertEquals(UiChangeSignal.QuietResult.TIMED_OUT, waiting.await())
        events.cancelAndJoin()
    }

    @Test
    fun `wait is cancellable`() = runTest {
        val signal = UiChangeSignal { testScheduler.currentTime }
        signal.invalidate()
        val waiting = launch { signal.awaitQuiet(250, 3000) }
        runCurrent()
        waiting.cancelAndJoin()
        assertTrue(waiting.isCancelled)
    }
    @Test
    fun `await after catches events that arrived before subscription`() = runTest {
        val signal = UiChangeSignal { testScheduler.currentTime }
        val revision = signal.revisions.value.number
        signal.invalidate()
        assertTrue(signal.awaitAfter(revision, 200))
    }

    @Test
    fun `await after is bounded if no event arrives`() = runTest {
        val signal = UiChangeSignal { testScheduler.currentTime }
        val wait = async { signal.awaitAfter(0, 200) }
        advanceTimeBy(200)
        runCurrent()
        assertFalse(wait.await())
    }

}
