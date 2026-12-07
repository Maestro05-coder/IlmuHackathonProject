package com.ilmu.photocleaner.data

import com.ilmu.photocleaner.data.mlkit.CategoryMappingConfig

/**
 * Version of the classification pipeline that writes the Room cache.
 * Bump [CURRENT] when the model or pipeline output changes so cached rows
 * are not silently reused across incompatible versions. The value lives in
 * [CategoryMappingConfig] — ONE location owns it.
 */
object ClassificationModelVersion {
    const val CURRENT = CategoryMappingConfig.MODEL_VERSION
}
