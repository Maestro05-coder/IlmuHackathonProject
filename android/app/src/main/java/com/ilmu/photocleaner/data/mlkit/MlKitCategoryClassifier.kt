package com.ilmu.photocleaner.data.mlkit

import android.content.Context
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabel
import com.google.mlkit.vision.label.ImageLabeler
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.ilmu.photocleaner.domain.Photo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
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
    private val context: Context,
) : CategoryClassifier {

    // WHY one client for the app's lifetime: labelers are reusable and
    // costly to create; photos are labeled sequentially per chunk, so a
    // single instance never sees concurrent work.
    private val labeler: ImageLabeler by lazy {
        ImageLabeling.getClient(ImageLabelerOptions.DEFAULT_OPTIONS)
    }

    override suspend fun classify(photos: List<Photo>): Map<Long, LabeledCategory> {
        if (photos.isEmpty()) return emptyMap()
        val labeled = HashMap<Long, LabeledCategory>(photos.size)
        for (photo in photos) {
            try {
                label(photo)?.let { labeled[photo.id] = it }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                // WHY swallowed: one bad photo (or no Play Services) must
                // never kill the chunk — the photo simply stays unlabeled.
            }
        }
        return labeled
    }

    /** Labels one photo, or null when it cannot be labeled. */
    private suspend fun label(photo: Photo): LabeledCategory? {
        // IO: fromFilePath decodes (EXIF-rotated) the photo — off the
        // chunk's Default dispatcher.
        val image = withContext(Dispatchers.IO) {
            InputImage.fromFilePath(context, Uri.parse(photo.uri))
        }
        val labels = processAwait(image)
        // Raw ML scores stop here — CategoryMappingConfig is THE one
        // translation layer to our Category + threshold.
        return CategoryMappingConfig.map(labels.map { it.text to it.confidence })
    }

    /** Suspends until the labeler's task completes; its failure propagates into [classify]'s catch. */
    private suspend fun processAwait(image: InputImage): List<ImageLabel> =
        suspendCancellableCoroutine { continuation ->
            labeler.process(image)
                .addOnSuccessListener { labels -> continuation.resume(labels) }
                .addOnFailureListener { throwable -> continuation.resumeWithException(throwable) }
        }
}
