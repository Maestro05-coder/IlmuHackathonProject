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
 * True when [Flags] carries the given smart album [flag].
 */
fun Flags.has(flag: SmartAlbumFlag): Boolean = when (flag) {
    SmartAlbumFlag.DUPLICATE -> duplicate
    SmartAlbumFlag.NEAR_DUPLICATE -> nearDuplicate
    SmartAlbumFlag.BLURRY -> blurry
    SmartAlbumFlag.TOO_DARK -> tooDark
    SmartAlbumFlag.TOO_BRIGHT -> tooBright
}
