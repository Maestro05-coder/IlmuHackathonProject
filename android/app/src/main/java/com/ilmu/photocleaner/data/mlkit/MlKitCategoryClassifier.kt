package com.ilmu.photocleaner.data.mlkit

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabel
import com.google.mlkit.vision.label.ImageLabeler
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.ilmu.photocleaner.data.RgbThumbnail
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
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
    // WHY 1 (sequential): concurrent process() calls on one shared
    // ImageLabeler are NOT a supported ML Kit pattern — on-device testing
    // (Dec 2026) showed them failing silently (photos never label, smart
    // albums stay empty) and eventually dropping a Task outright, which
    // hung the gallery scan at 99% until the label timeout was added.
    // The pool itself stays (mapBounded is correct, tested code) so a
    // verified-safe limit can raise this later.
    private val maxConcurrentLabels: Int = 1,
) : CategoryClassifier {

    // WHY one client for the app's lifetime: labelers are reusable and
    // costly to create. The single client now sees strictly sequential
    // process calls (see [maxConcurrentLabels]).
    private val labeler: ImageLabeler by lazy {
        ImageLabeling.getClient(ImageLabelerOptions.DEFAULT_OPTIONS)
    }

    override suspend fun classify(images: Map<Long, RgbThumbnail>): Map<Long, LabeledCategory> {
        if (images.isEmpty()) return emptyMap()
        // Labeled in a bounded-parallel pool; each block returns the
        // entry's label or null, and the map is assembled AFTER the
        // parallel pass — no shared mutable state across threads.
        val labels = mapBounded(images.entries.toList(), maxConcurrentLabels) { (photoId, thumbnail) ->
            try {
                label(thumbnail)?.let { photoId to it }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                // WHY swallowed: one bad photo (or no Play Services) must
                // never kill the chunk — the photo simply stays unlabeled.
                null
            }
        }
        return labels.filterNotNull().toMap()
    }

    /** Labels one photo, or null when it cannot be labeled. */
    private suspend fun label(thumbnail: RgbThumbnail): LabeledCategory? {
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
        val labels = processAwait(InputImage.fromBitmap(bitmap, 0))
        // Raw ML scores stop here — CategoryMappingConfig is THE one
        // translation layer to our Category + threshold.
        return CategoryMappingConfig.map(labels.map { it.text to it.confidence })
    }

    /** Suspends until the labeler's task completes; its failure propagates into the per-item catch in [classify]. */
    private suspend fun processAwait(image: InputImage): List<ImageLabel> =
        suspendCancellableCoroutine { continuation ->
            labeler.process(image)
                .addOnSuccessListener { labels -> continuation.resume(labels) }
                .addOnFailureListener { throwable -> continuation.resumeWithException(throwable) }
        }
}
