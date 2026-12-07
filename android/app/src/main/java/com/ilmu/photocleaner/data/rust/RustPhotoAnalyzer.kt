package com.ilmu.photocleaner.data.rust

import com.ilmu.photocleaner.data.mlkit.CategoryClassifier
import com.ilmu.photocleaner.data.mlkit.mergeLabels
import com.ilmu.photocleaner.domain.Category
import com.ilmu.photocleaner.domain.Flags
import com.ilmu.photocleaner.domain.Photo
import com.ilmu.photocleaner.domain.PhotoSignals
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.photocleaner.Core
import uniffi.photocleaner.FfiFlags

/** Access point to the Rust `Core`; JVM tests inject a fake. */
typealias CoreProvider = () -> Core

/**
 * The analysis pipeline the ViewModel consumes. Implementations run all
 * heavy work off the main thread and never throw on individual photo
 * failures — a bad photo degrades to empty signals.
 */
interface PhotoAnalyzer {

    /**
     * Analyzes [photos], emitting progress after every chunk.
     * [onPartialResults] delivers each chunk's results as they complete,
     * so a cancelled run keeps everything analyzed so far.
     */
    suspend fun analyze(
        photos: List<Photo>,
        onProgress: suspend (analyzed: Int, total: Int) -> Unit,
        onPartialResults: suspend (Map<Long, PhotoSignals>) -> Unit = { _ -> },
    ): Map<Long, PhotoSignals>

    /** Duplicate/near-duplicate flags from dHashes; mutates flags in the returned map. */
    suspend fun flagDuplicates(signals: Map<Long, PhotoSignals>): Map<Long, PhotoSignals>

    /** 64-dim ±1 pseudo-embedding from the dHash bits (CLIP replacement until ML lands). */
    fun hashEmbedding(hash: Long): FloatArray

    /**
     * True when this analyzer also assigns ML categories (a
     * [CategoryClassifier] rides along the Rust pass). The ViewModel's
     * backfill rule keys off this: cached unlabeled rows only re-enter
     * the scan when a labeler is active. Default false — the
     * heuristic-only posture — so fakes and pre-ML behavior are unchanged.
     */
    val categorizes: Boolean get() = false
}

/**
 * Rust-backed analyzer: decode thumbnail on IO → grayscale → `analyzeBatch`
 * on Default, in chunks of [CHUNK_SIZE] so large galleries never load in one
 * go. Duplicate flagging goes through `findDuplicates`. When a
 * [CategoryClassifier] is attached, each chunk's Rust results are enriched
 * with ML labels (category + confidence) before delivery.
 */
class RustPhotoAnalyzer(
    private val repository: com.ilmu.photocleaner.data.PhotoRepository,
    private val coreProvider: CoreProvider = { RustCore.core },
    private val classifier: CategoryClassifier? = null,
) : PhotoAnalyzer {

    /** True when an ML [CategoryClassifier] rides along the Rust pass. */
    override val categorizes: Boolean get() = classifier != null

    override suspend fun analyze(
        photos: List<Photo>,
        onProgress: suspend (analyzed: Int, total: Int) -> Unit,
        onPartialResults: suspend (Map<Long, PhotoSignals>) -> Unit,
    ): Map<Long, PhotoSignals> {
        val results = HashMap<Long, PhotoSignals>(photos.size)
        var analyzed = 0
        for (chunk in photos.chunked(CHUNK_SIZE)) {
            // IO: MediaStore decode. Failures degrade to the fallback below.
            val thumbnails = withContext(Dispatchers.IO) {
                chunk.mapNotNull { photo ->
                    repository.loadGrayscaleThumbnail(photo)?.let { photo to it }
                }
            }
            val images = thumbnails.map { (_, thumb) ->
                uniffi.photocleaner.FfiGrayImage(
                    width = thumb.width.toUInt(),
                    height = thumb.height.toUInt(),
                    pixels = thumb.pixels,
                )
            }
            val metas = thumbnails.map { (_, thumb) ->
                uniffi.photocleaner.FfiPhotoMeta(
                    width = thumb.width.toUInt(),
                    height = thumb.height.toUInt(),
                )
            }
            val chunkResults = HashMap<Long, PhotoSignals>(chunk.size)
            if (images.isNotEmpty()) {
                val analyses = withContext(Dispatchers.Default) {
                    coreProvider().analyzeBatch(images, metas)
                }
                thumbnails.forEachIndexed { index, (photo, _) ->
                    chunkResults[photo.id] = signalsFrom(analysis = analyses[index], photoId = photo.id)
                }
            }
            // Decode failures in this chunk degrade to fallback signals —
            // hash 0, no flags, never sent to Rust.
            for (photo in chunk) {
                if (photo.id !in chunkResults) {
                    chunkResults[photo.id] = PhotoSignals(
                        photoId = photo.id,
                        hash = 0L,
                        category = Category.OTHER,
                        flags = Flags(),
                        blurScore = 0f,
                        lumaMean = 0f,
                        embedding = hashEmbedding(0L),
                    )
                }
            }
            // ML labels ride along after the Rust pass: category +
            // confidence merge into the chunk's signals (flags, hash,
            // embedding untouched — see mergeLabels). The classify call
            // runs the whole chunk on Default; a labeler failure degrades
            // the chunk to unlabeled, never cancels the scan.
            val labeledChunk = classifier?.let { cls ->
                val labels = withContext(Dispatchers.Default) {
                    try {
                        cls.classify(chunk)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Throwable) {
                        // WHY swallowed: Play Services unavailable or a
                        // labeler error — unlabeled photos beat a dead scan.
                        emptyMap()
                    }
                }
                mergeLabels(chunkResults, labels)
            } ?: chunkResults
            results.putAll(labeledChunk)
            // Incremental delivery: a cancelled run keeps every finished chunk.
            onPartialResults(labeledChunk)
            // Progress counts every photo, decoded or not, so it reaches
            // (photos.size, photos.size) exactly.
            analyzed += chunk.size
            onProgress(analyzed, photos.size)
        }
        return results
    }

    override suspend fun flagDuplicates(
        signals: Map<Long, PhotoSignals>,
    ): Map<Long, PhotoSignals> {
        if (signals.isEmpty()) return signals
        val entries = signals.entries.toList()
        val hashes = entries.map { it.value.hash.toULong() }
        val groups = withContext(Dispatchers.Default) {
            coreProvider().findDuplicates(hashes)
        }
        if (groups.isEmpty()) return signals
        val updated = HashMap(signals)
        for (group in groups) {
            if (group.indices.size <= 1) continue
            for (index in group.indices) {
                val entry = entries[index.toInt()]
                // WHY: decode failures all hash 0 — Rust merges identical
                // hashes, so zero-hash photos must never be badged duplicates.
                if (entry.value.hash == 0L) continue
                val flags = entry.value.flags
                updated[entry.key] = entry.value.copy(
                    flags = if (group.exact) {
                        flags.copy(duplicate = true)
                    } else {
                        flags.copy(nearDuplicate = true)
                    },
                )
            }
        }
        return updated
    }

    override fun hashEmbedding(hash: Long): FloatArray = FloatArray(EMBEDDING_DIM) { bit ->
        if ((hash shr bit) and 1L == 1L) 1f else -1f
    }

    private fun signalsFrom(analysis: uniffi.photocleaner.FfiPhotoAnalysis, photoId: Long): PhotoSignals {
        val hash = analysis.hash.toLong()
        return PhotoSignals(
            photoId = photoId,
            hash = hash,
            category = mapCategory(analysis.category),
            flags = mapFlags(analysis.flags),
            blurScore = analysis.blurScore,
            lumaMean = analysis.lumaMean,
            embedding = hashEmbedding(hash),
        )
    }

    private fun mapCategory(category: uniffi.photocleaner.Category): Category =
        Category.valueOf(category.name)

    private fun mapFlags(flags: FfiFlags): Flags = Flags(
        blurry = flags.blurry,
        tooDark = flags.tooDark,
        tooBright = flags.tooBright,
        duplicate = flags.duplicate,
        nearDuplicate = flags.nearDuplicate,
    )

    private companion object {
        // WHY 100: handoff refinement — decode in 100-photo batches to bound
        // memory and keep progress updates flowing; do not tune.
        const val CHUNK_SIZE = 100
        const val EMBEDDING_DIM = 64
    }
}
