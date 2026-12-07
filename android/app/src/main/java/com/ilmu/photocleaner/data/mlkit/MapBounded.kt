package com.ilmu.photocleaner.data.mlkit

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Maps [items] through [block] with at most [limit] blocks running at
 * once, returning the results in INPUT order — not completion order.
 *
 * Concurrency contract:
 * - At most [limit] blocks are in flight; extra items queue on the
 *   semaphore in order.
 * - Caller cancellation cancels every in-flight (and queued) block, and
 *   propagates out of this function as [kotlinx.coroutines.CancellationException].
 * - A block throwing (other than cancellation) cancels the remaining
 *   work and propagates to the caller — callers that want per-item
 *   failure isolation catch inside their block.
 */
suspend fun <T, R> mapBounded(
    items: List<T>,
    limit: Int,
    block: suspend (T) -> R,
): List<R> {
    require(limit >= 1) { "limit must be at least 1, was $limit" }
    return coroutineScope {
        // WHY one semaphore shared by every async: withPermit is what
        // bounds the in-flight count — the async coroutines themselves
        // are all created eagerly and simply suspend on the semaphore.
        val permits = Semaphore(limit)
        val inFlight = items.map { item ->
            async { permits.withPermit { block(item) } }
        }
        // WHY await in input order: the list position IS the result
        // position, so completion order can never shuffle the output.
        inFlight.map { it.await() }
    }
}
