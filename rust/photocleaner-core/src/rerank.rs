//! Personalization: re-order the review deck from keep/delete swipe
//! labels. Deleted labels are clustered into distinct runs; a candidate
//! scores against the best-matching cluster centroid, so separate junk
//! runs do not blend into one average. Kept labels stay one centroid.

use crate::config::{
    RERANK_DELETED_WEIGHT, RERANK_KEPT_WEIGHT, RERANK_LABEL_CLUSTER_SIMILARITY_THRESHOLD,
};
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
/// Score = RERANK_DELETED_WEIGHT · max_c sim(candidate, centroid_c)
///       − RERANK_KEPT_WEIGHT · sim(candidate, kept-centroid),
///
/// where `centroid_c` ranges over clusters of the deleted labels (see
/// [`deleted_centroids`]). Stable sort: candidates with equal score keep
/// their original relative order, so with no labels the deck is
/// unchanged; when all deletes form one cluster the score equals the
/// single-centroid blend.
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

    let deleted = deleted_centroids(labels, dim)?;
    let kept = centroid(&labels.kept)?;

    // (index, score) pairs; stable sort keeps original order on ties.
    let mut scored: Vec<(usize, f32)> = candidates
        .iter()
        .enumerate()
        .map(|(i, c)| {
            let mut s = 0.0;
            if !deleted.is_empty() {
                let best = deleted
                    .iter()
                    .map(|d| cosine_similarity(&c.embedding, d))
                    .collect::<Result<Vec<f32>, CoreError>>()?
                    .into_iter()
                    .fold(f32::NEG_INFINITY, f32::max);
                s += RERANK_DELETED_WEIGHT * best;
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

/// One mean centroid per cluster of deleted labels.
///
/// Two labels join the same cluster when their cosine similarity is at
/// least [`RERANK_LABEL_CLUSTER_SIMILARITY_THRESHOLD`] (union-find over
/// label indices, as in `duplicates.rs`), so distinct junk runs stay
/// distinct instead of blending into one average. Centroids are returned
/// in first-occurrence order; an empty label set yields no centroids.
fn deleted_centroids(labels: &Labels, dim: usize) -> Result<Vec<Vec<f32>>, CoreError> {
    if labels.deleted.is_empty() {
        return Ok(Vec::new());
    }
    for e in &labels.deleted {
        if e.len() != dim {
            return Err(CoreError::DimensionMismatch {
                expected: dim,
                actual: e.len(),
            });
        }
    }

    fn find(parent: &mut [usize], mut x: usize) -> usize {
        while parent[x] != x {
            parent[x] = parent[parent[x]]; // path halving
            x = parent[x];
        }
        x
    }

    let n = labels.deleted.len();
    let mut parent: Vec<usize> = (0..n).collect();
    for i in 0..n {
        for j in (i + 1)..n {
            let similar = cosine_similarity(&labels.deleted[i], &labels.deleted[j])?
                >= RERANK_LABEL_CLUSTER_SIMILARITY_THRESHOLD;
            if similar {
                let (ri, rj) = (find(&mut parent, i), find(&mut parent, j));
                if ri != rj {
                    parent[rj] = ri;
                }
            }
        }
    }

    // Sum (and count) per cluster, keyed by root, in first-seen order.
    let mut cluster_roots: Vec<usize> = Vec::new();
    let mut sums: Vec<(usize, Vec<f32>)> = Vec::new();
    for (idx, e) in labels.deleted.iter().enumerate() {
        let root = find(&mut parent, idx);
        let ci = match cluster_roots.iter().position(|r| *r == root) {
            Some(ci) => ci,
            None => {
                cluster_roots.push(root);
                sums.push((0, vec![0.0f32; dim]));
                cluster_roots.len() - 1
            }
        };
        sums[ci].0 += 1;
        for (s, x) in sums[ci].1.iter_mut().zip(e) {
            *s += x;
        }
    }

    Ok(sums
        .into_iter()
        .map(|(count, sum)| sum.iter().map(|s| s / count as f32).collect())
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
        let deleted_ish = [10, 11];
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

    #[test]
    fn minority_cluster_lookalike_outranks_blended_match() {
        // Two deletes point [1,0], one points [0,1]: two clusters. X is a
        // minority-cluster lookalike, Y leans majority but is not pure.
        // Old blended centroid ([2/3,1/3]) ranked Y first; max-over-clusters
        // must rank X first.
        let cands = vec![cand(1, &[0.0, 1.0]), cand(2, &[3.0, 1.0])];
        let labels = Labels {
            kept: vec![],
            deleted: vec![vec![1.0, 0.0], vec![1.0, 0.0], vec![0.0, 1.0]],
        };
        let out = rerank(&cands, &labels).unwrap();
        assert_eq!(out, vec![1, 2]);
    }

    #[test]
    fn single_cluster_equals_old_behavior() {
        // All deletes within the cluster threshold: one cluster, one centroid,
        // same ranking as the old global centroid.
        let cands = vec![cand(1, &[1.0, 0.0]), cand(2, &[0.0, 1.0])];
        let labels = Labels {
            kept: vec![],
            deleted: vec![vec![2.0, 0.0], vec![3.0, 0.0]],
        };
        assert_eq!(rerank(&cands, &labels).unwrap(), vec![1, 2]);
    }

    #[test]
    fn singleton_clusters_are_deterministic() {
        // Three mutually dissimilar deletes (three singleton clusters in
        // 3-d space): no panic, deterministic, stable on ties.
        let cands = vec![cand(1, &[1.0, 0.0, 0.0]), cand(2, &[0.0, 1.0, 0.0])];
        let labels = Labels {
            kept: vec![],
            deleted: vec![
                vec![1.0, 0.0, 0.0],
                vec![0.0, 1.0, 0.0],
                vec![0.0, 0.0, 1.0],
            ],
        };
        let a = rerank(&cands, &labels).unwrap();
        let b = rerank(&cands, &labels).unwrap();
        assert_eq!(a, b);
    }

    #[test]
    fn one_thousand_labels_cluster_fast() {
        // Perf pin (final-review finding): the pairwise label-clustering
        // pass is O(labels^2 * dim) per rerank call. Measured: 1000 labels
        // x 64-dim costs ~1s in a DEBUG test build; the shipped release
        // .so is ~20x faster (~50ms), so this pins the debug number —
        // an extra pairwise pass, per-pair allocations, or an accidental
        // O(labels^3) blow past 2.5s immediately. Re-measure when CLIP
        // raises dim or labels go cross-session.
        let start = std::time::Instant::now();
        let embedding = |seed: u64| -> Vec<f32> {
            (0..64u64)
                .map(|j| {
                    let bit = seed.wrapping_mul(0x9E37_79B9_7F4A_7C15)
                        ^ j.wrapping_mul(0xBF58_476D_1CE4_E5B9);
                    if bit & 1 == 1 {
                        1.0
                    } else {
                        -1.0
                    }
                })
                .collect()
        };
        let labels = Labels {
            kept: vec![],
            deleted: (0..1000).map(embedding).collect(),
        };
        let cands: Vec<Candidate> = (1000..1500).map(|i| cand(i, &embedding(i))).collect();
        let out = rerank(&cands, &labels).unwrap();
        assert_eq!(out.len(), 500);
        assert!(
            start.elapsed().as_millis() < 2500,
            "clustering 1000 labels took {:?}",
            start.elapsed()
        );
    }
}
