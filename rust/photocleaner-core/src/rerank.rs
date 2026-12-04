//! Personalization: re-order the review deck from keep/delete swipe
//! labels. First implementation: label-centroid similarity blend.

use crate::config::{RERANK_DELETED_WEIGHT, RERANK_KEPT_WEIGHT};
use crate::error::CoreError;
use crate::similarity::cosine_similarity;

/// A photo still in the deck, with its CLIP embedding.
#[derive(Debug, Clone)]
pub struct Candidate {
    pub photo_id: u64,
    pub embedding: Vec<f32>,
}

/// The swipe labels: embeddings of photos the user kept vs deleted.
#[derive(Debug, Clone, Default)]
pub struct Labels {
    pub kept: Vec<Vec<f32>>,
    pub deleted: Vec<Vec<f32>>,
}

/// Re-order candidate photo ids, junk-most-like-deleted first.
///
/// Score = RERANK_DELETED_WEIGHT · sim(candidate, deleted-centroid)
///       − RERANK_KEPT_WEIGHT · sim(candidate, kept-centroid).
/// Stable sort: candidates with equal score keep their original relative
/// order, so with no labels the deck is unchanged.
pub fn rerank(candidates: &[Candidate], labels: &Labels) -> Result<Vec<u64>, CoreError> {
    let dim = candidates.first().map_or(0, |c| c.embedding.len());
    let centroid = |set: &[Vec<f32>]| -> Result<Option<Vec<f32>>, CoreError> {
        if set.is_empty() {
            return Ok(None);
        }
        let mut sum = vec![0.0f32; dim];
        for e in set {
            if e.len() != dim {
                return Err(CoreError::DimensionMismatch {
                    expected: dim,
                    actual: e.len(),
                });
            }
            for (s, x) in sum.iter_mut().zip(e) {
                *s += x;
            }
        }
        let n = set.len() as f32;
        Ok(Some(sum.iter().map(|s| s / n).collect()))
    };

    let deleted = centroid(&labels.deleted)?;
    let kept = centroid(&labels.kept)?;

    // (index, score) pairs; stable sort keeps original order on ties.
    let mut scored: Vec<(usize, f32)> = candidates
        .iter()
        .enumerate()
        .map(|(i, c)| {
            let mut s = 0.0;
            if let Some(d) = &deleted {
                s += RERANK_DELETED_WEIGHT * cosine_similarity(&c.embedding, d)?;
            }
            if let Some(k) = &kept {
                s -= RERANK_KEPT_WEIGHT * cosine_similarity(&c.embedding, k)?;
            }
            Ok((i, s))
        })
        .collect::<Result<Vec<_>, CoreError>>()?;
    scored.sort_by(|a, b| b.1.partial_cmp(&a.1).unwrap_or(std::cmp::Ordering::Equal));

    Ok(scored
        .into_iter()
        .map(|(i, _)| candidates[i].photo_id)
        .collect())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn cand(id: u64, e: &[f32]) -> Candidate {
        Candidate {
            photo_id: id,
            embedding: e.to_vec(),
        }
    }

    #[test]
    fn empty_labels_leave_order_unchanged() {
        let cands = vec![
            cand(3, &[1.0, 0.0]),
            cand(1, &[0.0, 1.0]),
            cand(2, &[1.0, 1.0]),
        ];
        let out = rerank(&cands, &Labels::default()).unwrap();
        assert_eq!(out, vec![3, 1, 2]);
    }

    #[test]
    fn deleted_similar_candidates_rise_to_the_front() {
        // Candidates 10 and 11 look like the deleted "junk" (screenshots,
        // same direction); candidate 12 looks like the kept one.
        let deleted_ish = vec![10, 11];
        let kept_ish = 12;
        let cands = vec![
            cand(kept_ish, &[1.0, 0.9]),
            cand(10, &[0.9, 1.0]),
            cand(11, &[1.0, 0.95]),
        ];
        let labels = Labels {
            kept: vec![vec![1.0, 0.9]],
            deleted: vec![vec![0.9, 1.0], vec![1.0, 0.95]],
        };
        let out = rerank(&cands, &labels).unwrap();
        assert_eq!(out.first(), Some(&10));
        assert!(
            out.iter().position(|id| deleted_ish.contains(id))
                < out.iter().position(|id| *id == kept_ish)
        );
    }

    #[test]
    fn kept_labels_push_similar_candidates_down() {
        // Candidate that matches kept centroid must rank below the one
        // that matches nothing.
        let cands = vec![
            cand(1, &[1.0, 0.0]), // like the kept photo
            cand(2, &[0.0, 1.0]), // unrelated
        ];
        let labels = Labels {
            kept: vec![vec![1.0, 0.0]],
            deleted: vec![],
        };
        let out = rerank(&cands, &labels).unwrap();
        assert_eq!(out, vec![2, 1]);
    }

    #[test]
    fn only_deleted_labels_rank_lookalikes_first() {
        let cands = vec![cand(5, &[0.0, 1.0]), cand(6, &[1.0, 0.0])];
        let labels = Labels {
            kept: vec![],
            deleted: vec![vec![1.0, 0.0]],
        };
        assert_eq!(rerank(&cands, &labels).unwrap(), vec![6, 5]);
    }

    #[test]
    fn missing_embedding_dimensions_are_rejected() {
        let cands = vec![cand(1, &[1.0, 2.0, 3.0])];
        let labels = Labels {
            kept: vec![vec![1.0, 2.0]],
            deleted: vec![],
        };
        assert!(rerank(&cands, &labels).is_err());
    }

    #[test]
    fn empty_candidates_yield_empty_output() {
        assert_eq!(rerank(&[], &Labels::default()).unwrap(), Vec::<u64>::new());
    }

    #[test]
    fn rerank_is_deterministic() {
        let cands = vec![cand(1, &[0.3, 0.4]), cand(2, &[0.9, 0.1])];
        let labels = Labels {
            kept: vec![vec![0.5, 0.5]],
            deleted: vec![vec![0.9, 0.1]],
        };
        let a = rerank(&cands, &labels).unwrap();
        let b = rerank(&cands, &labels).unwrap();
        assert_eq!(a, b);
    }

    #[test]
    fn equal_scores_keep_original_order() {
        // Two candidates symmetric around the label centroids: stable
        // sort must not swap them.
        let cands = vec![cand(1, &[1.0, 0.0]), cand(2, &[0.0, 1.0])];
        let labels = Labels {
            kept: vec![],
            deleted: vec![vec![1.0, 1.0]],
        };
        assert_eq!(rerank(&cands, &labels).unwrap(), vec![1, 2]);
    }
}
