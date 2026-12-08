package com.ilmu.photocleaner.data.room

import androidx.room.Entity

/**
 * Room row for one cached classification. Keyed on
 * `(photoId, modelVersion)` so a model bump supersedes — not corrupts —
 * earlier rows. Stores classification results and embeddings only,
 * never photo binaries.
 */
@Entity(tableName = "classifications", primaryKeys = ["photoId", "modelVersion"])
data class ClassificationEntity(
    val photoId: Long,
    val modelVersion: Int,
    val photoHash: Long,
    val dateModifiedMillis: Long,
    val sizeBytes: Long,
    /** Category name, or `null` when the row is unlabeled. */
    val category: String?,
    /** Stored as `0f` for unlabeled rows. */
    val confidence: Float,
    val blurry: Boolean,
    val tooDark: Boolean,
    val tooBright: Boolean,
    val duplicate: Boolean,
    val nearDuplicate: Boolean,
    val blurScore: Float,
    val lumaMean: Float,
    val embedding: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ClassificationEntity) return false
        return photoId == other.photoId &&
            modelVersion == other.modelVersion &&
            photoHash == other.photoHash &&
            dateModifiedMillis == other.dateModifiedMillis &&
            sizeBytes == other.sizeBytes &&
            category == other.category &&
            confidence == other.confidence &&
            blurry == other.blurry &&
            tooDark == other.tooDark &&
            tooBright == other.tooBright &&
            duplicate == other.duplicate &&
            nearDuplicate == other.nearDuplicate &&
            blurScore == other.blurScore &&
            lumaMean == other.lumaMean &&
            embedding.contentEquals(other.embedding)
    }

    override fun hashCode(): Int {
        var result = photoId.hashCode()
        result = 31 * result + modelVersion
        result = 31 * result + photoHash.hashCode()
        result = 31 * result + dateModifiedMillis.hashCode()
        result = 31 * result + sizeBytes.hashCode()
        result = 31 * result + category.hashCode()
        result = 31 * result + confidence.hashCode()
        result = 31 * result + blurry.hashCode()
        result = 31 * result + tooDark.hashCode()
        result = 31 * result + tooBright.hashCode()
        result = 31 * result + duplicate.hashCode()
        result = 31 * result + nearDuplicate.hashCode()
        result = 31 * result + blurScore.hashCode()
        result = 31 * result + lumaMean.hashCode()
        result = 31 * result + embedding.contentHashCode()
        return result
    }
}
