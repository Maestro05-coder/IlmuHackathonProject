package com.ilmu.photocleaner.data

/**
 * Version of the classification pipeline that writes the Room cache.
 * Bump [CURRENT] when the model or pipeline output changes so cached rows
 * are not silently reused across incompatible versions.
 */
object ClassificationModelVersion {
    const val CURRENT = 1
}
