package com.ilmu.photocleaner.data.rust

import com.ilmu.photocleaner.data.mapBounded
import com.ilmu.photocleaner.data.grayscaleBytes
import com.ilmu.photocleaner.data.mlkit.CategoryClassifier
import com.ilmu.photocleaner.data.mlkit.LabeledChunkFlow
import com.ilmu.photocleaner.domain.Category
import com.ilmu.photocleaner.domain.Flags
import com.ilmu.photocleaner.domain.Photo
import com.ilmu.photocleaner.domain.PhotoSignals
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
     * so a cancelled run keeps everything analyzed so far. When the
     * analyzer categorizes, a chunk is delivered twice: unlabeled right
     * after the Rust pass, then again (same ids) once ML labels merge in
     * — consumers must treat partials as idempotent upserts.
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
 * [CategoryClassifier] is attached, each chunk's Rust partial is delivered
 * IMMEDIATELY (unlabeled) and the merged, labeled results follow once the
 * labeler resolves — see [LabeledChunkFlow] — so first-run progress never
 * blocks on the Play Services model download.
 */
class RustPhotoAnalyzer(
    private val repository: com.ilmu.photocleaner.data.PhotoRepository,
    private val coreProvider: CoreProvider = { RustCore.core },
    private val classifier: CategoryClassifier? = null,
) : PhotoAnalyzer {

    /** True when an ML [CategoryClassifier] rides along the Rust pass. */
    override val categorizes: Boolean get() = classifier != null

    /** Rust-partial → labels → labeled-partial delivery per chunk. */
    private val labeledChunkFlow = LabeledChunkFlow(classifier)

    override suspend fun analyze(
        photos: List<Photo>,
        onProgress: suspend (analyzed: Int, total: Int) -> Unit,
        onPartialResults: suspend (Map<Long, PhotoSignals>) -> Unit,
    ): Map<Long, PhotoSignals> {
        val results = HashMap<Long, PhotoSignals>(photos.size)
        var analyzed = 0
        for (chunk in photos.chunked(CHUNK_SIZE)) {
            // IO: ONE bounded MediaStore decode per photo — the same
            // thumbnail pixels feed the Rust dHash (via grayscaleBytes)
            // and the labeler. Failures degrade to the fallback below.
            // WHY mapBounded (order-preserving, limit DECODE_CONCURRENCY):
            // decodes are I/O-bound, so a bounded pool overlaps them —
            // sequential decodes were a major share of the 4-minutes-per-7%
            // scan. Order preservation is REQUIRED: analyses[index] below
            // aligns with thumbnails[index]; loadRgbThumbnail hops to IO
            // itself, so no dispatcher wrap is needed here.
            val thumbnails = mapBounded(chunk, DECODE_CONCURRENCY) { photo ->
                repository.loadRgbThumbnail(photo)?.let { photo to it }
            }.filterNotNull()
            // TEMPORARY DIAGNOSTIC — strip once the 256px-confidence
            // question is settled (tag shared with MlKitCategoryClassifier).
            // runCatching: JVM unit tests run this method with fakes and
            // android.util.Log is not mocked there.
            runCatching {
                android.util.Log.d("PhotoCleanerScan", "chunk: decoded=${thumbnails.size}/${chunk.size}")
            }
            // WHY stride = width and this exact grayscaleBytes call: it
            // produces byte-identical luma to the pre-merge pipeline, so
            // the dHash — and with it the Room cache key — never shifts.
            val images = thumbnails.map { (_, thumb) ->
                uniffi.photocleaner.FfiGrayImage(
                    width = thumb.width.toUInt(),
                    height = thumb.height.toUInt(),
                    pixels = grayscaleBytes(thumb.width, thumb.height, thumb.width, thumb.pixels),
                )
            }
            val metas = thumbnails.map { (_, thumb) ->
                uniffi.photocleaner.FfiPhotoMeta(
                    width = thumb.width.toUInt(),
                    height = thumb.height.toUInt(),
                )
            }
            // Surviving decodes keyed by photo id: the labeler classifies
            // these directly (decode-failed photos never reach it).
            val classifyImages = thumbnails.associate { (photo, thumb) -> photo.id to thumb }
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
            // Chunk delivery: the Rust partial (unlabeled) and this chunk's
            // progress tick fire immediately; the labeled partial follows
            // once the labeler resolves — the scan NEVER blocks on the
            // Play Services model download (see LabeledChunkFlow).
            analyzed += chunk.size
            val labeledChunk = labeledChunkFlow.deliver(
                images = classifyImages,
                rustResults = chunkResults,
                analyzed = analyzed,
                total = photos.size,
                onProgress = onProgress,
                onPartialResults = onPartialResults,
            )
            results.putAll(labeledChunk)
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
        // WHY 4: MediaStore thumbnail decode is I/O-bound; 4 in-flight
        // decodes saturate a mid-range phone's storage pipeline without
        // unbounded pixel memory (CHUNK_SIZE caps the rest).
        const val DECODE_CONCURRENCY = 4
        const val EMBEDDING_DIM = 64
    }
}
