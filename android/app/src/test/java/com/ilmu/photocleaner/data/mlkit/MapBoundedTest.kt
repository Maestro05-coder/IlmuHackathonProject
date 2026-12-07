package com.ilmu.photocleaner.data.mlkit

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Pins [mapBounded]'s contract: at most `limit` blocks in flight, results
 * in input order regardless of completion order, limit = 1 fully
 * sequential, and caller cancellation reaching in-flight blocks.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MapBoundedTest {

    @Test
    fun `at most limit blocks are in flight`() = runTest {
        val items = (1..10).toList()
        val gate = CompletableDeferred<Unit>()
        var concurrent = 0
        var maxConcurrent = 0
        var result: List<Int>? = null

        val job = launch {
            result = mapBounded(items, 3) { item ->
                concurrent++
                maxConcurrent = maxOf(maxConcurrent, concurrent)
                gate.await()
                concurrent--
                item
            }
        }
        advanceUntilIdle()

        // Three blocks are in flight (suspended on the gate); the other
        // seven have not started. The counter never exceeded the limit.
        assertEquals(3, maxConcurrent)
        assertEquals(3, concurrent)

        gate.complete(Unit)
        job.join()

        // The remaining seven ran (again capped at 3) and all completed.
        assertEquals(0, concurrent)
        assertEquals(items, result)
    }

    @Test
    fun `results are in input order regardless of completion order`() = runTest {
        val items = (0..9).toList()
        // Each block suspends on its own gate, so completion order is
        // exactly the order the gates are completed in.
        val gates = items.map { CompletableDeferred<Unit>() }
        var result: List<Int>? = null

        val job = launch {
            result = mapBounded(items, 4) { item ->
                gates[item].await()
                item
            }
        }
        advanceUntilIdle()

        // Release in an order deliberately unlike the input order —
        // the freed permits let later items start and finish first.
        val scrambledOrder = listOf(6, 2, 9, 0, 8, 4, 1, 7, 3, 5)
        for (item in scrambledOrder) {
            gates[item].complete(Unit)
            advanceUntilIdle()
        }
        job.join()

        assertEquals(items, result)
    }

    @Test
    fun `limit of one is fully sequential`() = runTest {
        val firstBlockGate = CompletableDeferred<Unit>()
        val started = mutableListOf<Int>()

        val job = launch {
            mapBounded(listOf(1, 2, 3), 1) { item ->
                started += item
                if (item == 1) firstBlockGate.await()
            }
        }
        advanceUntilIdle()

        // Block 1 is suspended on its gate; block 2 has NOT started —
        // limit 1 means no second block until the first completes.
        assertEquals(listOf(1), started)

        firstBlockGate.complete(Unit)
        job.join()
        assertEquals(listOf(1, 2, 3), started)
    }

    @Test
    fun `cancelling the caller cancels in-flight blocks`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var blockObservedCancellation = false
        var callerSawCancellation = false

        val job = launch {
            try {
                mapBounded(listOf(1, 2, 3), 3) { _ ->
                    try {
                        gate.await()
                    } catch (cancellation: CancellationException) {
                        blockObservedCancellation = true
                        throw cancellation
                    }
                }
                fail("mapBounded should propagate the caller's cancellation")
            } catch (cancellation: CancellationException) {
                callerSawCancellation = true
            }
        }
        advanceUntilIdle()

        job.cancel()
        advanceUntilIdle()

        // The still-suspended blocks were cancelled (they observed it),
        // and the cancellation propagated out of mapBounded to the caller.
        assertTrue(blockObservedCancellation)
        assertTrue(callerSawCancellation)
        // The gate never completed, yet nothing is stuck: the job ended.
        assertTrue(gate.isActive)
        assertTrue(job.isCancelled)
    }
}
