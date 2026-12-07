package com.ilmu.photocleaner.data.mlkit

import com.ilmu.photocleaner.domain.Category
import com.ilmu.photocleaner.domain.Photo

/**
 * A photo's ML-assigned category with the raw model confidence attached.
 * [confidence] is persisted so later threshold changes can re-filter without
 * re-running inference.
 */
data class LabeledCategory(
    val category: Category,
    val confidence: Float,
)

/**
 * Seam between the app and the label source. The current implementation is
 * ML Kit label detection; a future CLIP-based classifier replaces it by
 * implementing this interface — call sites are the contract:
 *
 * - Input: the photos to classify (thumbnails/embeddings extracted internally).
 * - Output: a map from [Photo.id] to its [LabeledCategory].
 * - Photos that cannot be labeled are simply absent from the map
 *   (an empty map = nothing labeled).
 *
 * Implementations run on their own dispatcher (no Android main-thread work)
 * and must never mutate the input.
 */
interface CategoryClassifier {
    suspend fun classify(photos: List<Photo>): Map<Long, LabeledCategory>
}
