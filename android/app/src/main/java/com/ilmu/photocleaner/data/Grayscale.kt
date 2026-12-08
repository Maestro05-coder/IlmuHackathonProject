package com.ilmu.photocleaner.data

import androidx.exifinterface.media.ExifInterface

/**
 * Pixel transform described by an EXIF orientation tag.
 */
data class ExifTransform(
    val rotationDegrees: Int,
    val flipHorizontal: Boolean,
    val flipVertical: Boolean,
)

/**
 * Maps an EXIF orientation to the transform that makes pixels upright.
 * Covers every orientation, including the flip variants front cameras use
 * (2/4) and the transpose/transverse combos (5/7).
 */
fun exifTransformFor(orientation: Int): ExifTransform = when (orientation) {
    ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> ExifTransform(0, flipHorizontal = true, flipVertical = false)
    ExifInterface.ORIENTATION_ROTATE_180 -> ExifTransform(180, flipHorizontal = false, flipVertical = false)
    ExifInterface.ORIENTATION_FLIP_VERTICAL -> ExifTransform(0, flipHorizontal = false, flipVertical = true)
    ExifInterface.ORIENTATION_TRANSPOSE -> ExifTransform(90, flipHorizontal = true, flipVertical = false)
    ExifInterface.ORIENTATION_TRANSVERSE -> ExifTransform(270, flipHorizontal = true, flipVertical = false)
    ExifInterface.ORIENTATION_ROTATE_90 -> ExifTransform(90, flipHorizontal = false, flipVertical = false)
    ExifInterface.ORIENTATION_ROTATE_270 -> ExifTransform(270, flipHorizontal = false, flipVertical = false)
    else -> ExifTransform(0, flipHorizontal = false, flipVertical = false)
}

/**
 * Row-major u8 grayscale conversion of ARGB pixel data.
 *
 * Pure logic extracted from [MediaStorePhotoRepository] so the JVM unit tests
 * can pin the luma math without Android. [pixels] holds packed 0xAARRGGBB
 * ints laid out with [argbRowStride] ints per row; rows taller/wider than
 * [bitmapWidth]×[bitmapHeight] are cropped (decode overshoot for sampling).
 */
fun grayscaleBytes(
    bitmapWidth: Int,
    bitmapHeight: Int,
    argbRowStride: Int,
    pixels: IntArray,
): ByteArray {
    val out = ByteArray(bitmapWidth * bitmapHeight)
    var index = 0
    for (y in 0 until bitmapHeight) {
        val rowStart = y * argbRowStride
        for (x0 in 0 until bitmapWidth) {
            val argb = pixels[rowStart + x0]
            val r = (argb shr 16) and 0xFF
            val g = (argb shr 8) and 0xFF
            val b = argb and 0xFF
            // WHY: standard Rec.601 luma — matches what the Rust dHash expects.
            val luma = (0.299f * r + 0.587f * g + 0.114f * b).toInt().coerceIn(0, 255)
            out[index++] = luma.toByte()
        }
    }
    return out
}

/**
 * A decoded, EXIF-upright ARGB thumbnail: packed `0xAARRGGBB` ints,
 * row-major with [width] ints per row.
 *
 * ONE shared bounded decode now feeds BOTH consumers — the Rust dHash
 * (grayscale derived via [grayscaleBytes]) and the ML labeler — so a
 * photo is never decoded twice per chunk.
 *
 * [pixels] is the SAME array handed to [grayscaleBytes] downstream —
 * never copied; consumers must treat it as read-only.
 */
data class RgbThumbnail(
    val width: Int,
    val height: Int,
    val pixels: IntArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RgbThumbnail) return false
        return width == other.width && height == other.height && pixels.contentEquals(other.pixels)
    }

    override fun hashCode(): Int = 31 * (31 * width + height) + pixels.contentHashCode()
}
