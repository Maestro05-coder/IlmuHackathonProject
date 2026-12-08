package com.ilmu.photocleaner.data.room

import android.content.Context
import com.ilmu.photocleaner.data.ClassificationModelVersion
import com.ilmu.photocleaner.domain.Category
import com.ilmu.photocleaner.domain.Flags
import com.ilmu.photocleaner.domain.PhotoSignals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer

/**
 * One cached classification. [signals.category] is [Category.OTHER] when
 * [labeled] is `false`; [signals.confidence] is `0f` for unlabeled rows.
 */
data class CachedClassification(
    val photoId: Long,
    val dateModifiedMillis: Long,
    val sizeBytes: Long,
    val labeled: Boolean,
    val signals: PhotoSignals,
)

/**
 * Persistence for classification results. Stores upsert on
 * `(photoId, modelVersion)` under [ClassificationModelVersion.CURRENT];
 * loads are filtered by model version.
 */
interface ClassificationCache {
    /** All cached rows for [modelVersion], keyed by photoId. */
    suspend fun load(modelVersion: Int): Map<Long, CachedClassification>

    /** Upserts [rows] on `(photoId, modelVersion)`. */
    suspend fun store(rows: List<CachedClassification>)
}

/**
 * Room-backed [ClassificationCache]. All I/O runs on [Dispatchers.IO];
 * the mapping between rows and entities is pure (see [toEntity]/[toCached]).
 */
class RoomClassificationCache internal constructor(
    private val dao: ClassificationDao,
) : ClassificationCache {
    constructor(context: Context) : this(
        ClassificationDatabase.build(context).classificationDao(),
    )

    override suspend fun load(modelVersion: Int): Map<Long, CachedClassification> =
        withContext(Dispatchers.IO) {
            dao.loadAll(modelVersion).associate { it.photoId to it.toCached() }
        }

    override suspend fun store(rows: List<CachedClassification>) {
        withContext(Dispatchers.IO) {
            dao.upsertAll(rows.map { it.toEntity(ClassificationModelVersion.CURRENT) })
        }
    }
}

/**
 * Maps a cached classification to its Room row under [modelVersion].
 * Unlabeled rows store a `null` category and `0f` confidence.
 */
internal fun CachedClassification.toEntity(modelVersion: Int): ClassificationEntity =
    ClassificationEntity(
        photoId = photoId,
        modelVersion = modelVersion,
        photoHash = signals.hash,
        dateModifiedMillis = dateModifiedMillis,
        sizeBytes = sizeBytes,
        category = if (labeled) signals.category.name else null,
        confidence = if (labeled) signals.confidence else 0f,
        blurry = signals.flags.blurry,
        tooDark = signals.flags.tooDark,
        tooBright = signals.flags.tooBright,
        duplicate = signals.flags.duplicate,
        nearDuplicate = signals.flags.nearDuplicate,
        blurScore = signals.blurScore,
        lumaMean = signals.lumaMean,
        embedding = signals.embedding.toByteArray(),
    )

/**
 * Maps a Room row back to a cached classification. A `null` category means
 * unlabeled, surfaced as [Category.OTHER].
 */
internal fun ClassificationEntity.toCached(): CachedClassification {
    val labeled = category != null
    return CachedClassification(
        photoId = photoId,
        dateModifiedMillis = dateModifiedMillis,
        sizeBytes = sizeBytes,
        labeled = labeled,
        signals = PhotoSignals(
            photoId = photoId,
            hash = photoHash,
            category = category?.let(Category::valueOf) ?: Category.OTHER,
            flags = Flags(
                blurry = blurry,
                tooDark = tooDark,
                tooBright = tooBright,
                duplicate = duplicate,
                nearDuplicate = nearDuplicate,
            ),
            blurScore = blurScore,
            lumaMean = lumaMean,
            embedding = embedding.toFloatArray(),
            // Unlabeled rows surface 0f regardless of the stored column.
            confidence = if (labeled) confidence else 0f,
        ),
    )
}

/** Encodes floats as raw bits — the round-trip through bytes is bit-exact. */
internal fun FloatArray.toByteArray(): ByteArray {
    val buffer = ByteBuffer.allocate(size * 4)
    for (value in this) buffer.putInt(value.toBits())
    return buffer.array()
}

/** Decodes bit-encoded floats; bit-exact inverse of [toByteArray]. */
internal fun ByteArray.toFloatArray(): FloatArray {
    val buffer = ByteBuffer.wrap(this)
    return FloatArray(size / 4) { Float.fromBits(buffer.int) }
}
