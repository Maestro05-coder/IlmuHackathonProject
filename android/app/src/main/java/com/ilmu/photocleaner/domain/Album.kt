package com.ilmu.photocleaner.domain

/**
 * A gallery album (MediaStore bucket): Camera, WhatsApp Images,
 * Screenshots, Downloads, … Pure domain model — no Android types.
 */
data class Album(
    /** MediaStore BUCKET_ID — stable across queries, used for filtering. */
    val id: Long,
    /** User-visible name, e.g. "Camera" or "WhatsApp Images". */
    val displayName: String,
    val photoCount: Int,
    /** URI of the newest photo in the album, used as the list thumbnail. */
    val coverPhotoUri: String?,
)
