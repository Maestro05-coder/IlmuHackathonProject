package com.ilmu.photocleaner.data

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
 * A decoded grayscale thumbnail with its dimensions, ready for the Rust
 * core (`FfiGrayImage` needs width/height alongside the row-major pixels).
 */
data class GrayThumbnail(
    val width: Int,
    val height: Int,
    val pixels: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is GrayThumbnail) return false
        return width == other.width && height == other.height && pixels.contentEquals(other.pixels)
    }

    override fun hashCode(): Int = 31 * (31 * width + height) + pixels.contentHashCode()
}
