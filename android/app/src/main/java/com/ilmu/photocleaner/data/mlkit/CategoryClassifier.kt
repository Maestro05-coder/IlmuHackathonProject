package com.ilmu.photocleaner.data.mlkit

import com.ilmu.photocleaner.data.RgbThumbnail
import com.ilmu.photocleaner.domain.Category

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
 * - Input: the shared bounded decodes for the chunk — EXIF-upright
 *   [RgbThumbnail]s keyed by photo id (photos whose decode failed are
 *   simply absent; they stay unlabeled).
 * - Output: a map from photo id to its [LabeledCategory].
 * - Photos that cannot be labeled are simply absent from the map
 *   (an empty map = nothing labeled).
 *
 * Implementations run on their own dispatcher (no Android main-thread work)
 * and must never mutate the input.
 */
interface CategoryClassifier {
    suspend fun classify(images: Map<Long, RgbThumbnail>): Map<Long, LabeledCategory>
}
