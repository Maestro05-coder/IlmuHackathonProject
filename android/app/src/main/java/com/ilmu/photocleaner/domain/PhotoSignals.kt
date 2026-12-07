package com.ilmu.photocleaner.domain

/**
 * Mirrors the Rust core's `Category` enum (photocleaner-core).
 * Keep in sync with `rust/photocleaner-core` — covered by tests on both sides.
 */
enum class Category {
    PEOPLE,
    FOOD,
    MEME,
    DOCUMENT,
    PET,
    SCENERY,
    OTHER,
}

/**
 * Mirrors the Rust core's `Flags` struct. A photo has one [Category] and many flags.
 */
data class Flags(
    val blurry: Boolean = false,
    val tooDark: Boolean = false,
    val tooBright: Boolean = false,
    val duplicate: Boolean = false,
    val nearDuplicate: Boolean = false,
)

/**
 * Per-photo analysis results produced by the Rust core pipeline.
 * Raw scores never reach the UI — only [Category]/[Flags]/[badges] do.
 */
data class PhotoSignals(
    val photoId: Long,
    val hash: Long,
    val category: Category,
    val flags: Flags,
    val blurScore: Float,
    val lumaMean: Float,
    val embedding: FloatArray,
    val confidence: Float = 0f,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PhotoSignals) return false
        return photoId == other.photoId &&
            hash == other.hash &&
            category == other.category &&
            flags == other.flags &&
            blurScore == other.blurScore &&
            lumaMean == other.lumaMean &&
            embedding.contentEquals(other.embedding) &&
            confidence == other.confidence
    }

    override fun hashCode(): Int {
        var result = photoId.hashCode()
        result = 31 * result + hash.hashCode()
        result = 31 * result + category.hashCode()
        result = 31 * result + flags.hashCode()
        result = 31 * result + blurScore.hashCode()
        result = 31 * result + lumaMean.hashCode()
        result = 31 * result + embedding.contentHashCode()
        result = 31 * result + confidence.hashCode()
        return result
    }

    /**
     * User-facing badge labels for this photo: quality/duplicate flags first
     * (sorted by severity), then the category label.
     */
    fun badges(): List<String> {
        val result = buildList {
            if (category != Category.OTHER) add(category.badgeLabel())
            if (flags.duplicate) add("Duplicate")
            if (flags.nearDuplicate) add("Near-duplicate")
            if (flags.blurry) add("Blurry")
            if (flags.tooDark) add("Too dark")
            if (flags.tooBright) add("Too bright")
        }
        return result
    }
}

/**
 * User-facing badge label for a category ("Food", "People", …). Public:
 * [CategorySmartAlbum.label] and [ReviewScope.Category.displayName] share
 * this single mapping so the two never drift.
 */
fun Category.badgeLabel(): String = when (this) {
    Category.PEOPLE -> "People"
    Category.FOOD -> "Food"
    Category.MEME -> "Meme"
    Category.DOCUMENT -> "Document"
    Category.PET -> "Pet"
    Category.SCENERY -> "Scenery"
    Category.OTHER -> "Other"
}
