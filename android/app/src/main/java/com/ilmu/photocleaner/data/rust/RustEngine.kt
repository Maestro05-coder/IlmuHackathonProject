package com.ilmu.photocleaner.data.rust

import uniffi.photocleaner.FfiDuplicateGroup
import uniffi.photocleaner.FfiFlags
import uniffi.photocleaner.FfiGrayImage
import uniffi.photocleaner.FfiPhotoAnalysis
import uniffi.photocleaner.FfiPhotoMeta

/**
 * Seam over the Rust core so the ViewModel (and its tests) never touch the
 * generated UniFFI `Core` directly — JVM tests inject a fake. Compose code
 * never touches this (AGENTS.md UI rules).
 */
interface RustEngine {
    fun analyzeBatch(images: List<FfiGrayImage>, metas: List<FfiPhotoMeta>): List<FfiPhotoAnalysis>
    fun findDuplicates(hashes: List<ULong>): List<FfiDuplicateGroup>
    fun scorePhoto(category: uniffi.photocleaner.Category, confidence: Float, flags: FfiFlags): Float
    suspend fun rerankDeck(
        photoIds: List<ULong>,
        embeddings: List<List<Float>>,
        kept: List<List<Float>>,
        deleted: List<List<Float>>,
    ): List<ULong>
    fun similarity(a: List<Float>, b: List<Float>): Float
}

/** Production [RustEngine]: delegates everything to the bundled Rust core. */
class UniFfiRustEngine(
    private val coreProvider: CoreProvider = { RustCore.core },
) : RustEngine {
    override fun analyzeBatch(images: List<FfiGrayImage>, metas: List<FfiPhotoMeta>): List<FfiPhotoAnalysis> =
        coreProvider().analyzeBatch(images, metas)

    override fun findDuplicates(hashes: List<ULong>): List<FfiDuplicateGroup> =
        coreProvider().findDuplicates(hashes)

    override fun scorePhoto(
        category: uniffi.photocleaner.Category,
        confidence: Float,
        flags: FfiFlags,
    ): Float = coreProvider().scorePhoto(category, confidence, flags)

    override suspend fun rerankDeck(
        photoIds: List<ULong>,
        embeddings: List<List<Float>>,
        kept: List<List<Float>>,
        deleted: List<List<Float>>,
    ): List<ULong> = coreProvider().rerankDeck(photoIds, embeddings, kept, deleted)

    override fun similarity(a: List<Float>, b: List<Float>): Float =
        coreProvider().similarity(a, b)
}
