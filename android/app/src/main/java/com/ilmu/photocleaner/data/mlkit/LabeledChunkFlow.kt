package com.ilmu.photocleaner.data.mlkit

import com.ilmu.photocleaner.data.RgbThumbnail
import com.ilmu.photocleaner.domain.PhotoSignals
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Sequences one analysis chunk's incremental delivery so first-run scan
 * progress never blocks on the Play Services model download:
 *
 * 1. The unlabeled Rust partial is emitted (followed by the chunk's
 *    progress tick) IMMEDIATELY after the Rust pass — hashing, flags,
 *    counts and persistence are live before any labeler work. On a fresh
 *    install `labeler.process` triggers the on-demand model download and
 *    can suspend for minutes; the Rust results are already durable then.
 * 2. The classifier runs on [classifyDispatcher], bounded by
 *    [labelTimeoutMillis] — a dropped labeler Task (the observed
 *    scan-stuck-at-99% failure mode) degrades the chunk to unlabeled
 *    instead of suspending the scan forever. A labeler failure degrades
 *    the same way — never a cancelled scan.
 * 3. A second partial delivers the merged (labeled) results for the SAME
 *    photo ids. Consumers treat partials as idempotent upserts: cache
 *    rows and counts simply refresh.
 *
 * Without a classifier — or when the labeler produced no labels — exactly
 * one partial per chunk is emitted, byte-identical to the pre-ML delivery.
 */
class LabeledChunkFlow(
    private val classifier: CategoryClassifier? = null,
    private val classifyDispatcher: CoroutineDispatcher = Dispatchers.Default,
    // WHY a constructor param: tests pin the bound; 0 disables it (the
    // gating test suspends the labeler indefinitely on purpose).
    private val labelTimeoutMillis: Long = LABEL_TIMEOUT_MILLIS,
) {

    /**
     * Delivers [rustResults] for the chunk: rust-partial → progress →
     * classify → labeled-partial.
     *
     * @param images the chunk's surviving shared decodes — EXIF-upright
     *   [RgbThumbnail]s keyed by photo id. Photos whose decode failed are
     *   absent and stay unlabeled (their rust fallback signal, already in
     *   [rustResults], passes through untouched).
     * @param analyzed photo count including this chunk; [onProgress]
     *   receives `(analyzed, total)` exactly once, right after the Rust
     *   partial.
     * @return the merged (labeled) chunk results — the analyzer's final
     *   map for the chunk.
     */
    suspend fun deliver(
        images: Map<Long, RgbThumbnail>,
        rustResults: Map<Long, PhotoSignals>,
        analyzed: Int,
        total: Int,
        onProgress: suspend (analyzed: Int, total: Int) -> Unit,
        onPartialResults: suspend (Map<Long, PhotoSignals>) -> Unit,
    ): Map<Long, PhotoSignals> {
        // Rust partial first, unlabeled: the scan visibly advances (and
        // persists) before any labeler work — fresh-install model
        // downloads included.
        onPartialResults(rustResults)
        onProgress(analyzed, total)
        if (classifier == null) return rustResults
        val labels = withContext(classifyDispatcher) {
            try {
                if (labelTimeoutMillis > 0) {
                    withTimeout(labelTimeoutMillis) { classifier.classify(images) }
                } else {
                    classifier.classify(images)
                }
            } catch (timeout: TimeoutCancellationException) {
                // WHY treated as "no labels": a labeler Task that never
                // resolves must degrade this chunk to unlabeled — the
                // backfill re-labels it on a later scan — instead of
                // suspending the scan forever. (Caught BEFORE the
                // CancellationException clause: TimeoutCancellationException
                // extends it. Cancellation of the scan itself still
                // propagates through that clause.)
                emptyMap()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                // WHY swallowed: Play Services unavailable or a labeler
                // error — unlabeled photos beat a dead scan.
                emptyMap()
            }
        }
        // No labels → nothing to merge or re-deliver: the Rust partial
        // already delivered this chunk verbatim.
        if (labels.isEmpty()) return rustResults
        val merged = mergeLabels(rustResults, labels)
        // Second partial, same ids: labeled results replace the unlabeled
        // ones downstream (idempotent upserts, counts recompute).
        onPartialResults(merged)
        return merged
    }

    private companion object {
        // WHY 120_000: generous for a slow-but-alive labeler over a
        // 100-photo chunk (sequential ≈ 0.2 s/photo ≈ 20 s mid-range), yet
        // bounded so a dropped ML Kit Task can never freeze the scan at a
        // partial progress figure.
        const val LABEL_TIMEOUT_MILLIS = 120_000L
    }
}
