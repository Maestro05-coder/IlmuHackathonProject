package com.ilmu.photocleaner.data.mlkit

import com.ilmu.photocleaner.data.RgbThumbnail
import com.ilmu.photocleaner.domain.Category
import com.ilmu.photocleaner.domain.Flags
import com.ilmu.photocleaner.domain.PhotoSignals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins [LabeledChunkFlow]'s delivery sequencing: the unlabeled Rust
 * partial and the progress tick fire BEFORE the labeler resolves (the
 * first-run Play Services model download must never freeze scan
 * progress), the labeled partial lands for the same ids after, and
 * without a classifier exactly one partial per chunk is emitted.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LabeledChunkFlowTest {

    private val images: Map<Long, RgbThumbnail> = mapOf(
        1L to thumbnail(1L),
        2L to thumbnail(2L),
    )

    /** Unlabeled Rust-side results (confidence 0f by convention). */
    private fun rustResults(): Map<Long, PhotoSignals> = mapOf(
        1L to signals(1L),
        2L to signals(2L),
    )

    @Test
    fun `rust partial and progress fire before the labeler resolves`() = runTest {
        // The gate stands in for the on-demand Play Services model
        // download: classify suspends until it completes.
        val gate = CompletableDeferred<Unit>()
        val classifier = object : CategoryClassifier {
            override suspend fun classify(images: Map<Long, RgbThumbnail>): Map<Long, LabeledCategory> {
                gate.await()
                return mapOf(1L to LabeledCategory(Category.FOOD, 0.9f))
            }
        }
        val flow = LabeledChunkFlow(
            classifier,
            classifyDispatcher = StandardTestDispatcher(testScheduler),
            // WHY 0 (disabled): this test suspends the labeler on the gate
            // on purpose; the default 120 s bound would fire under virtual
            // time and degrade the chunk before the gate completes.
            labelTimeoutMillis = 0,
        )
        val partials = mutableListOf<Map<Long, PhotoSignals>>()
        val progress = mutableListOf<Pair<Int, Int>>()
        var returned: Map<Long, PhotoSignals>? = null

        val job = launch {
            returned = flow.deliver(
                images = images,
                rustResults = rustResults(),
                analyzed = 2,
                total = 5,
                onProgress = { analyzed, total -> progress += analyzed to total },
                onPartialResults = { partials += it },
            )
        }
        advanceUntilIdle()

        // The labeler is still suspended on the gate, yet the chunk's Rust
        // partial (unlabeled) and its progress tick have already fired.
        assertTrue(gate.isActive)
        assertEquals(1, partials.size)
        assertEquals(rustResults(), partials.single())
        assertEquals(0f, partials.single().getValue(1L).confidence)
        assertEquals(listOf(2 to 5), progress)

        gate.complete(Unit)
        job.join()

        // The labeled partial lands for the SAME photo ids, with the label
        // merged in; the return map is the merged one.
        assertEquals(2, partials.size)
        val labeled = partials[1]
        assertEquals(rustResults().keys, labeled.keys)
        assertEquals(Category.FOOD, labeled.getValue(1L).category)
        assertTrue(labeled.getValue(1L).confidence > 0f)
        assertEquals(labeled, returned)
        // The unlabeled photo stays unlabeled in the labeled partial.
        assertEquals(0f, labeled.getValue(2L).confidence)
    }

    @Test
    fun `without a classifier exactly one unlabeled partial is delivered`() = runTest {
        val flow = LabeledChunkFlow(classifier = null)
        val partials = mutableListOf<Map<Long, PhotoSignals>>()
        val progress = mutableListOf<Pair<Int, Int>>()

        val returned = flow.deliver(
            images = images,
            rustResults = rustResults(),
            analyzed = 2,
            total = 5,
            onProgress = { analyzed, total -> progress += analyzed to total },
            onPartialResults = { partials += it },
        )

        // Byte-identical to the pre-ML delivery: one partial, one tick,
        // the Rust results returned as-is.
        assertEquals(1, partials.size)
        assertEquals(rustResults(), partials.single())
        assertEquals(listOf(2 to 5), progress)
        assertEquals(rustResults(), returned)
    }

    @Test
    fun `a labeler failure degrades the chunk to its unlabeled partial`() = runTest {
        val classifier = object : CategoryClassifier {
            override suspend fun classify(images: Map<Long, RgbThumbnail>): Map<Long, LabeledCategory> =
                throw IllegalStateException("Play Services unavailable")
        }
        val flow = LabeledChunkFlow(classifier, classifyDispatcher = StandardTestDispatcher(testScheduler))
        val partials = mutableListOf<Map<Long, PhotoSignals>>()
        val progress = mutableListOf<Pair<Int, Int>>()

        val returned = flow.deliver(
            images = images,
            rustResults = rustResults(),
            analyzed = 2,
            total = 5,
            onProgress = { analyzed, total -> progress += analyzed to total },
            onPartialResults = { partials += it },
        )

        // No labels → no second emission: the Rust partial already
        // delivered everything, and the scan is no deader than before.
        assertEquals(1, partials.size)
        assertEquals(rustResults(), partials.single())
        assertEquals(listOf(2 to 5), progress)
        assertEquals(rustResults(), returned)
    }

    @Test
    fun `a labeler that never resolves degrades the chunk to unlabeled instead of hanging`() = runTest {
        // The 99%-hang failure mode: a dropped labeler Task that neither
        // succeeds nor fails — classify suspends forever.
        val classifier = object : CategoryClassifier {
            override suspend fun classify(images: Map<Long, RgbThumbnail>): Map<Long, LabeledCategory> {
                awaitCancellation()
            }
        }
        val flow = LabeledChunkFlow(
            classifier,
            classifyDispatcher = StandardTestDispatcher(testScheduler),
            labelTimeoutMillis = 1_000,
        )
        val partials = mutableListOf<Map<Long, PhotoSignals>>()
        val progress = mutableListOf<Pair<Int, Int>>()

        val returned = flow.deliver(
            images = images,
            rustResults = rustResults(),
            analyzed = 2,
            total = 5,
            onProgress = { analyzed, total -> progress += analyzed to total },
            onPartialResults = { partials += it },
        )

        // The label timeout fired: one unlabeled partial, one tick, the
        // Rust results returned — the scan moved on instead of freezing.
        assertEquals(1, partials.size)
        assertEquals(rustResults(), partials.single())
        assertEquals(listOf(2 to 5), progress)
        assertEquals(rustResults(), returned)
    }

    @Test
    fun `a photo missing from the images map keeps its rust partial and stays unlabeled`() = runTest {
        // Decode failure: photo 2 produced no thumbnail, so it is absent
        // from the images map the classifier is handed.
        var classifiedIds: List<Long>? = null
        val classifier = object : CategoryClassifier {
            override suspend fun classify(images: Map<Long, RgbThumbnail>): Map<Long, LabeledCategory> {
                classifiedIds = images.keys.toList()
                return mapOf(1L to LabeledCategory(Category.FOOD, 0.9f))
            }
        }
        val flow = LabeledChunkFlow(classifier, classifyDispatcher = StandardTestDispatcher(testScheduler))
        val partials = mutableListOf<Map<Long, PhotoSignals>>()

        val returned = flow.deliver(
            images = mapOf(1L to thumbnail(1L)),
            rustResults = rustResults(),
            analyzed = 2,
            total = 5,
            onProgress = { _, _ -> },
            onPartialResults = { partials += it },
        )

        // The classifier never even saw the decode-failed photo…
        assertEquals(listOf(1L), classifiedIds)
        // …yet its rust partial was delivered and it stays unlabeled in the
        // labeled partial (the analyzer's fallback signal persists).
        assertEquals(2, partials.size)
        assertEquals(rustResults().keys, partials[1].keys)
        assertEquals(0f, partials[1].getValue(2L).confidence)
        assertEquals(Category.FOOD, partials[1].getValue(1L).category)
        assertEquals(partials[1], returned)
    }

    private fun thumbnail(id: Long) = RgbThumbnail(
        width = 2,
        height = 2,
        // Distinct pixels per photo so content equality stays honest.
        pixels = IntArray(4) { (id * 100L + it).toInt() },
    )

    private fun signals(id: Long) = PhotoSignals(
        photoId = id,
        hash = 42L + id,
        category = Category.OTHER,
        flags = Flags(blurry = true),
        blurScore = 0.25f,
        lumaMean = 100f,
        embedding = FloatArray(64) { it.toFloat() },
        confidence = 0f,
    )
}
