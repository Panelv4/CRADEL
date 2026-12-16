// Standalone JVM smoke test + synthetic pacing microbenchmark; no Android or device claims.
import dev.phoneagent.observation.UiChangeSignal
import kotlinx.coroutines.*
import kotlin.math.ceil

private fun report(name: String, samples: List<Double>) {
    val ordered = samples.sorted()
    fun p(value: Double) = ordered[ceil(value * ordered.size).toInt() - 1]
    println("$name n=${ordered.size} mean=%.2f p50=%.2f p95=%.2f p99=%.2f ms".format(
        ordered.average(), p(.5), p(.95), p(.99)))
}

fun main() = runBlocking {
    val signal = UiChangeSignal()
    val first = signal.revisions.value
    check(signal.awaitQuiet(10, 100) == UiChangeSignal.QuietResult.QUIET)
    signal.invalidate()
    check(!signal.isCurrent(first))
    check(signal.awaitAfter(first.number, 50)) // event occurred before subscription
    val duplicateBase = signal.revisions.value.number
    repeat(2) { signal.invalidate() }
    check(signal.revisions.value.number == duplicateBase + 2)
    val noEvent = signal.revisions.value.number
    check(!signal.awaitAfter(noEvent, 20)) // missing event
    val lateBase = signal.revisions.value.number
    val late = launch { delay(60); signal.invalidate() }
    check(!signal.awaitAfter(lateBase, 20)) // late event cannot satisfy an expired wait
    late.join()
    check(signal.awaitAfter(lateBase, 20)) // but it invalidates a subsequent read
    val cancelBase = signal.revisions.value.number
    val waiting = launch { signal.awaitAfter(cancelBase, 1000) }
    yield()
    waiting.cancelAndJoin()
    check(waiting.isCancelled)
    // The signal deliberately cannot distinguish an unrelated event. This must not be
    // interpreted as evidence of task success or used to bypass a screen observation.
    val unrelatedBase = signal.revisions.value.number
    signal.invalidate()
    check(signal.awaitAfter(unrelatedBase, 20))
    println("PASS: quiet, revision, missed, late, duplicate, pre-subscription, cancellation; unrelated event wakes (known limitation)")

    // Isolates wait duration only. The event is deliberately simulated after ~5 ms;
    // this does not include screen settling, model inference or real UI behavior.
    val baseline = mutableListOf<Double>()
    val event = mutableListOf<Double>()
    repeat(24) { i ->
        suspend fun baselineTrial() {
            val start = System.nanoTime()
            delay(40)
            baseline += (System.nanoTime() - start) / 1_000_000.0
        }
        suspend fun eventTrial() {
            val base = signal.revisions.value.number
            val emit = launch { delay(5); signal.invalidate() }
            val start = System.nanoTime()
            check(signal.awaitAfter(base, 40))
            event += (System.nanoTime() - start) / 1_000_000.0
            emit.join()
        }
        if (i % 2 == 0) { baselineTrial(); eventTrial() }
        else { eventTrial(); baselineTrial() }
    }
    report("baseline fixed wait", baseline)
    report("event wait simulated", event)
}
