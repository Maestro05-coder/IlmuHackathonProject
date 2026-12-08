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
     *
     * WHY bumped to 4: the shared decode switched to MediaStore
     * loadThumbnail (Android 10+), whose pixel provenance differs from
     * the two-pass sampled decode — dHashes must re-derive so duplicate
     * detection stays consistent across all rows.
     */
    const val MODEL_VERSION = 4

    /**
     * WHY 0.5f: ML Kit's DEFAULT_OPTIONS already filters at 0.5, so every
     * label the labeler returns cleared ML Kit's own bar. The previous
     * 0.7 was calibrated on full-res input; since labels now come from
     * the shared 256px decode (a coarser power-of-two subsample), typical
     * confidences sit lower and 0.7 discarded them all — every photo came
     * back "unlabeled" and the category smart albums stayed empty.
     */
    const val MIN_CONFIDENCE = 0.5f

    /**
     * WHY 3: a mapped label only wins when it ranks in the top 3 labels
     * overall. On-device logs (Dec 2026) showed photos whose subject
     * labels were all unmapped (Hair/Selfie/Smile…) while a MAPPED label
     * sat deep in the list (Dog at rank 9 of 12) — the old "top mapped
     * label wins" rule let that low-rank label steal the whole photo
     * (selfies filed into Pets). Labels beyond the top few describe
     * background objects, not the subject.
     */
    private const val MAX_RANK = 3

    // WHY this table: it is the single translation layer from ML Kit's free-form
    // label strings to our [Category] enum. Adding/removing entries here changes
    // classification behavior — bump [MODEL_VERSION] in the same commit.
    private val LABEL_TO_CATEGORY: Map<String, Category> = mapOf(
        // People — ML Kit's 256px output favors part/pose labels
        // ("Hair", "Selfie", "Smile") over the generic "Person", so the
        // person-only vocabulary maps too (observed on-device, Dec 2026).
        "Person" to Category.PEOPLE,
        "People" to Category.PEOPLE,
        "Human" to Category.PEOPLE,
        "Selfie" to Category.PEOPLE,
        "Face" to Category.PEOPLE,
        "Hair" to Category.PEOPLE,
        "Smile" to Category.PEOPLE,
        "Mouth" to Category.PEOPLE,
        "Eyelash" to Category.PEOPLE,
        "Cheek" to Category.PEOPLE,
        "Chin" to Category.PEOPLE,
        "Bangs" to Category.PEOPLE,
        "Skin" to Category.PEOPLE,
        // Food — "Fast food" is what ML Kit actually returns for meals
        // (observed on-device); the plain "Food" label is rarer.
        "Food" to Category.FOOD,
        "Fast food" to Category.FOOD,
        "Meal" to Category.FOOD,
        "Dish" to Category.FOOD,
        "Cuisine" to Category.FOOD,
        "Snack" to Category.FOOD,
        "Dessert" to Category.FOOD,
        "Drink" to Category.FOOD,
        "Beverage" to Category.FOOD,
        "Fruit" to Category.FOOD,
        "Vegetable" to Category.FOOD,
        // Documents
        "Document" to Category.DOCUMENT,
        "TextDocument" to Category.DOCUMENT,
        "Receipt" to Category.DOCUMENT,
        // Pets
        "Dog" to Category.PET,
        "Cat" to Category.PET,
        "Pet" to Category.PET,
        "Animal" to Category.PET,
        // Scenery — extended with ML Kit's common nature labels.
        "Plant" to Category.SCENERY,
        "Tree" to Category.SCENERY,
        "Flower" to Category.SCENERY,
        "Sky" to Category.SCENERY,
        "Grass" to Category.SCENERY,
        "Landmark" to Category.SCENERY,
        "Water" to Category.SCENERY,
        "Beach" to Category.SCENERY,
        "Mountain" to Category.SCENERY,
        "Cloud" to Category.SCENERY,
        "Sunset" to Category.SCENERY,
        "Sunrise" to Category.SCENERY,
        "Ocean" to Category.SCENERY,
        "Lake" to Category.SCENERY,
        "River" to Category.SCENERY,
        "Forest" to Category.SCENERY,
        // Deliberately NOT mapped: "Screenshot", "Web page", "Mobile
        // phone", "Poster" — screenshots have no category by design (the
        // OS gallery exposes that album), and "Text" is dominated by
        // screenshots, which would flood the Documents album.
    )

    /**
     * Maps a photo's ML labels to a [LabeledCategory], or null when unlabeled.
     * The winner is the highest-confidence MAPPED label that also ranks in
     * the top [MAX_RANK] labels overall — labels below [MIN_CONFIDENCE],
     * absent from the table, or too low-ranked never count.
     */
    fun map(labels: List<Pair<String, Float>>): LabeledCategory? {
        val best = labels
            .sortedByDescending { it.second }
            .withIndex()
            .firstOrNull { indexed ->
                val (label, confidence) = indexed.value
                indexed.index < MAX_RANK &&
                    LABEL_TO_CATEGORY.containsKey(label) &&
                    confidence >= MIN_CONFIDENCE
            }
            ?.value
            ?: return null
        return LabeledCategory(LABEL_TO_CATEGORY.getValue(best.first), best.second)
    }
}
