package com.ilmu.photocleaner.domain

import com.ilmu.photocleaner.domain.Album as MediaAlbum
import com.ilmu.photocleaner.domain.Category as PhotoCategory

/**
 * What the user is reviewing: the whole gallery, a single album, or a
 * smart album picked by flag or ML category. Pure domain model — no Android types.
 */
sealed interface ReviewScope {
    /** User-facing name shown on the review screen. */
    val displayName: String

    /** The whole gallery. */
    data object Gallery : ReviewScope {
        override val displayName: String = "All photos"
    }

    /** A single MediaStore album. */
    data class Album(val album: MediaAlbum) : ReviewScope {
        override val displayName: String get() = album.displayName
    }

    /** A smart album derived from a flag signal. */
    data class Flag(val flag: SmartAlbumFlag) : ReviewScope {
        override val displayName: String get() = flag.label
    }

    /** A smart album derived from a labeled ML category. */
    data class Category(val category: PhotoCategory) : ReviewScope {
        override val displayName: String get() = category.badgeLabel()
    }
}
