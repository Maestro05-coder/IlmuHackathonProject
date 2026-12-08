package com.ilmu.photocleaner.data.mlkit

import android.graphics.Bitmap
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabel
import com.google.mlkit.vision.label.ImageLabeler
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.ilmu.photocleaner.data.RgbThumbnail
import com.ilmu.photocleaner.data.mapBounded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * [CategoryClassifier] backed by ML Kit on-device image labeling.
 * Device-only: needs Play Services at runtime (the AAR itself resolves
 * at compile time for everyone, so there is no unit test — only the
 * pure [mergeLabels]/[CategoryMappingConfig] logic is JVM-tested).
 *
 * Every failure mode — Play Services unavailable, unreadable photo,
 * labeler error — degrades to "photo not labeled": this class never
 * throws into the scan.
 */
class MlKitCategoryClassifier(
    // WHY 4 (a POOL of separate labelers): concurrent process() calls on
    // ONE shared ImageLabeler are NOT a supported ML Kit pattern —
    // on-device testing (Dec 2026) showed them failing silently (photos
    // never label, smart albums stay empty) and eventually dropping a
    // Task outright, which hung the gallery scan at 99%. Scan throughput
    // still needs parallelism (sequential labeling costs ~0.25 s/photo),
    // so each in-flight label task borrows its OWN labeler instance from
    // the pool below — the channel hand-out means an instance is never
    // shared or contended. Raise only after on-device verification.
    private val maxConcurrentLabels: Int = 4,
) : CategoryClassifier {

    /**
     * Exclusive-lease labeler pool: [maxConcurrentLabels] instances,
     * handed out and returned via a channel. A block's receive()→finally
     * send() bracket guarantees no instance ever sees concurrent
     * process() calls, at any interleaving or cancellation point.
     */
    private val labelerPool: Channel<ImageLabeler> = Channel(maxConcurrentLabels)

    init {
        // WHY eager init: labelers are costly to create; one pool for the
        // app's lifetime (they are never closed — same posture as the old
        // single shared client).
        repeat(maxConcurrentLabels) {
            labelerPool.trySend(ImageLabeling.getClient(ImageLabelerOptions.DEFAULT_OPTIONS))
        }
    }

    override suspend fun classify(images: Map<Long, RgbThumbnail>): Map<Long, LabeledCategory> {
        if (images.isEmpty()) return emptyMap()
        // TEMPORARY DIAGNOSTIC — strip once the 256px-confidence question
        // is settled. Counters are atomic: mapBounded blocks may hop
        // threads even with a sequential limit.
        val rawLabelSamples = AtomicInteger(0)
        val failures = AtomicInteger(0)
        val firstError = AtomicReference<Throwable?>(null)
        // Labeled in a bounded-parallel pool; each block returns the
        // entry's label or null, and the map is assembled AFTER the
        // parallel pass — no shared mutable state across threads.
        val labels = mapBounded(images.entries.toList(), maxConcurrentLabels) { (photoId, thumbnail) ->
            val labeler = labelerPool.receive()
            try {
                label(thumbnail, labeler, photoId, logRawLabels = rawLabelSamples.incrementAndGet() <= RAW_LABEL_SAMPLES)
                    ?.let { photoId to it }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (t: Throwable) {
                // WHY swallowed: one bad photo (or no Play Services) must
                // never kill the chunk — the photo simply stays unlabeled.
                failures.incrementAndGet()
                firstError.compareAndSet(null, t)
                null
            } finally {
                // Return the lease even on cancellation — the pool never
                // leaks an instance.
                labelerPool.trySend(labeler)
            }
        }
        val result = labels.filterNotNull().toMap()
        // TEMPORARY DIAGNOSTIC (see above).
        Log.d(
            DIAG_TAG,
            "classify: images=${images.size} labeled=${result.size} failures=${failures.get()}" +
                firstError.get()?.let { " firstError=$it" }.orEmpty(),
        )
        return result
    }

    /** Labels one photo, or null when it cannot be labeled. */
    private suspend fun label(
        thumbnail: RgbThumbnail,
        labeler: ImageLabeler,
        photoId: Long = 0L,
        logRawLabels: Boolean = false,
    ): LabeledCategory? {
        // The thumbnail's pixels are already EXIF-upright from the shared
        // bounded decode — no orientation handling and no file IO hop
        // here (this class used to re-decode full-res via
        // InputImage.fromFilePath).
        val bitmap = Bitmap.createBitmap(
            thumbnail.pixels,
            thumbnail.width,
            thumbnail.height,
            Bitmap.Config.ARGB_8888,
        )
        val labels = processAwait(InputImage.fromBitmap(bitmap, 0), labeler)
        // TEMPORARY DIAGNOSTIC (see classify): the raw labeler output for
        // a few photos per chunk — photoId included so a misclassified
        // album entry can be traced back to its exact labels.
        if (logRawLabels && labels.isNotEmpty()) {
            Log.d(DIAG_TAG, "raw labels [id=$photoId]: ${labels.joinToString { "${it.text}=${it.confidence}" }}")
        }
        // Raw ML scores stop here — CategoryMappingConfig is THE one
        // translation layer to our Category + threshold.
        return CategoryMappingConfig.map(labels.map { it.text to it.confidence })
    }

    /** Suspends until the labeler's task completes; its failure propagates into the per-item catch in [classify]. */
    private suspend fun processAwait(image: InputImage, labeler: ImageLabeler): List<ImageLabel> =
        suspendCancellableCoroutine { continuation ->
            labeler.process(image)
                .addOnSuccessListener { labels -> continuation.resume(labels) }
                .addOnFailureListener { throwable -> continuation.resumeWithException(throwable) }
        }

    private companion object {
        // TEMPORARY DIAGNOSTIC tag shared with RustPhotoAnalyzer (strip together).
        const val DIAG_TAG = "PhotoCleanerScan"
        const val RAW_LABEL_SAMPLES = 3
    }
}
