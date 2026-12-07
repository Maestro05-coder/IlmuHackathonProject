package com.ilmu.photocleaner.domain

/**
 * A quality/duplicate signal from [Flags], promoted to a user-facing
 * smart album. Pure domain model — no Android types.
 */
enum class SmartAlbumFlag(val label: String) {
    DUPLICATE("Duplicates"),
    NEAR_DUPLICATE("Near-duplicates"),
    BLURRY("Blurry"),
    TOO_DARK("Too dark"),
    TOO_BRIGHT("Too bright"),
}

/**
 * A smart album derived from flag signals: one [SmartAlbumFlag] plus
 * the number of photos currently matching it.
 */
data class SmartAlbum(
    val flag: SmartAlbumFlag,
    val photoCount: Int,
)

/**
 * The ML categories that get their own smart-album row, in home-screen
 * display order. WHY not [Category.entries]: the home screen leads with
 * the junk-heavy categories (Food first) — see the smart-albums design;
 * MEME is deferred and OTHER is "no category", so neither is an album.
 */
val SmartAlbumCategories: List<Category> = listOf(
    Category.FOOD,
    Category.PEOPLE,
    Category.DOCUMENT,
    Category.PET,
    Category.SCENERY,
)

/**
 * A smart album derived from a labeled ML category: one [Category] plus
 * the number of photos currently labeled with it. A sibling of [SmartAlbum]
 * rather than a reshaped version — the flag albums' (flag, photoCount)
 * shape is pinned by the Phase 0 home screen.
 */
data class CategorySmartAlbum(
    val category: Category,
    val photoCount: Int,
) {
    /** User-facing row label ("Food ×120" on the home screen). */
    val label: String get() = category.badgeLabel()
}

/**
 * True when [Flags] carries the given smart album [flag].
 */
fun Flags.has(flag: SmartAlbumFlag): Boolean = when (flag) {
    SmartAlbumFlag.DUPLICATE -> duplicate
    SmartAlbumFlag.NEAR_DUPLICATE -> nearDuplicate
    SmartAlbumFlag.BLURRY -> blurry
    SmartAlbumFlag.TOO_DARK -> tooDark
    SmartAlbumFlag.TOO_BRIGHT -> tooBright
}
