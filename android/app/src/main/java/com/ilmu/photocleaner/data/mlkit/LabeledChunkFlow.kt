package com.ilmu.photocleaner.data.mlkit

import com.ilmu.photocleaner.data.RgbThumbnail
import com.ilmu.photocleaner.domain.PhotoSignals
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Sequences one analysis chunk's incremental delivery so first-run scan
 * progress never blocks on the Play Services model download:
 *
 * 1. The unlabeled Rust partial is emitted (followed by the chunk's
 *    progress tick) IMMEDIATELY after the Rust pass — hashing, flags,
 *    counts and persistence are live before any labeler work. On a fresh
 *    install `labeler.process` triggers the on-demand model download and
 *    can suspend for minutes; the Rust results are already durable then.
 * 2. The classifier runs on [classifyDispatcher]. A labeler failure
 *    degrades the chunk to unlabeled — never a cancelled scan.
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
                classifier.classify(images)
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
}
