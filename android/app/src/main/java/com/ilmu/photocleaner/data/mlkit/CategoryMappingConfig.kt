package com.ilmu.photocleaner.data.mlkit

import com.ilmu.photocleaner.domain.Category

/**
 * THE one location for label→[Category] mapping and confidence thresholds.
 * Raw ML label scores never reach the UI or other layers — everything goes
 * through [map]. Bump [MODEL_VERSION] whenever the mapping or threshold
 * changes so the Room cache is invalidated correctly.
 */
object CategoryMappingConfig {

    /**
     * Version of the label mapping/threshold config;
     * [com.ilmu.photocleaner.data.ClassificationModelVersion.CURRENT]
     * delegates here so there is exactly one constant to bump.
     */
    const val MODEL_VERSION = 2

    /**
     * WHY 0.5f: ML Kit's DEFAULT_OPTIONS already filters at 0.5, so every
     * label the labeler returns cleared ML Kit's own bar. The previous
     * 0.7 was calibrated on full-res input; since labels now come from
     * the shared 256px decode (a coarser power-of-two subsample), typical
     * confidences sit lower and 0.7 discarded them all — every photo came
     * back "unlabeled" and the category smart albums stayed empty.
     */
    const val MIN_CONFIDENCE = 0.5f

    // WHY this table: it is the single translation layer from ML Kit's free-form
    // label strings to our [Category] enum. Adding/removing entries here changes
    // classification behavior — bump [MODEL_VERSION] in the same commit.
    private val LABEL_TO_CATEGORY: Map<String, Category> = mapOf(
        "Food" to Category.FOOD,
        "Person" to Category.PEOPLE,
        "People" to Category.PEOPLE,
        "Document" to Category.DOCUMENT,
        "TextDocument" to Category.DOCUMENT,
        "Receipt" to Category.DOCUMENT,
        "Dog" to Category.PET,
        "Cat" to Category.PET,
        "Pet" to Category.PET,
        "Animal" to Category.PET,
        "Plant" to Category.SCENERY,
        "Tree" to Category.SCENERY,
        "Flower" to Category.SCENERY,
        "Sky" to Category.SCENERY,
        "Grass" to Category.SCENERY,
        "Landmark" to Category.SCENERY,
        "Water" to Category.SCENERY,
        "Beach" to Category.SCENERY,
        "Mountain" to Category.SCENERY,
    )

    /**
     * Maps a photo's ML labels to a [LabeledCategory], or null when unlabeled.
     * The top label (highest confidence) among mapped entries wins; labels
     * below [MIN_CONFIDENCE] or absent from the table never count.
     */
    fun map(labels: List<Pair<String, Float>>): LabeledCategory? {
        val best = labels
            .filter { (label, confidence) -> LABEL_TO_CATEGORY.containsKey(label) && confidence >= MIN_CONFIDENCE }
            .maxByOrNull { it.second } ?: return null
        return LabeledCategory(LABEL_TO_CATEGORY.getValue(best.first), best.second)
    }
}
