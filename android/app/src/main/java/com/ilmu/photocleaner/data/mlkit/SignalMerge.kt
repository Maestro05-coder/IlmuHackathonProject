package com.ilmu.photocleaner.data.mlkit

import com.ilmu.photocleaner.domain.PhotoSignals

/**
 * Pure merge of ML [labels] into analyzed [signals]: category and
 * confidence are overwritten, everything Rust produced (flags, hash,
 * blur/luma, embedding) passes through untouched. Photos absent from
 * [labels] stay unlabeled (confidence 0f). Label ids without a matching
 * signal are ignored — the labeler never invents analysis results.
 */
fun mergeLabels(
    signals: Map<Long, PhotoSignals>,
    labels: Map<Long, LabeledCategory>,
): Map<Long, PhotoSignals> {
    if (labels.isEmpty()) return signals
    return signals.mapValues { (id, signal) ->
        labels[id]?.let { labeled ->
            signal.copy(category = labeled.category, confidence = labeled.confidence)
        } ?: signal
    }
}
