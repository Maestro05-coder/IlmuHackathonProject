//! Exact and near-duplicate detection over perceptual hashes.
//! Exact: Hamming distance 0. Near: configurable threshold from config.

use crate::config::NEAR_DUPLICATE_HAMMING_THRESHOLD;
use crate::error::CoreError;

/// Number of differing bits between two hashes.
pub fn hamming_distance(a: u64, b: u64) -> u32 {
    (a ^ b).count_ones()
}

/// A group of photos (by index into the input slice) that are duplicates
/// of each other. Single-element groups mean "unique photo".
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct DuplicateGroup {
    pub indices: Vec<u32>,
    pub exact: bool,
}

/// Group hashes: exact duplicates (Hamming 0) and near duplicates
/// (Hamming <= threshold) land in the same group; unrelated hashes stay
/// apart. Union-find over pairwise distances.
pub fn find_duplicates(hashes: &[u64]) -> Result<Vec<DuplicateGroup>, CoreError> {
    if hashes.is_empty() {
        return Err(CoreError::EmptyInput);
    }

    // Union-find over photo indices.
    let n = hashes.len();
    let mut parent: Vec<usize> = (0..n).collect();
    let mut exact_with_parent = vec![false; n];

    fn find(parent: &mut [usize], mut x: usize) -> usize {
        while parent[x] != x {
            parent[x] = parent[parent[x]]; // path halving
            x = parent[x];
        }
        x
    }

    for i in 0..n {
        for j in (i + 1)..n {
            let d = hamming_distance(hashes[i], hashes[j]);
            if d <= NEAR_DUPLICATE_HAMMING_THRESHOLD {
                let (ri, rj) = (find(&mut parent, i), find(&mut parent, j));
                if ri != rj {
                    parent[rj] = ri;
                }
                if d == 0 {
                    exact_with_parent[i] = true;
                    exact_with_parent[j] = true;
                }
            }
        }
    }

    // Collect members per root, in stable index order.
    let mut by_root: std::collections::BTreeMap<usize, Vec<usize>> = Default::default();
    for (i, _) in hashes.iter().enumerate() {
        by_root.entry(find(&mut parent, i)).or_default().push(i);
    }

    Ok(by_root
        .into_values()
        .map(|indices| {
            let exact = indices.len() > 1 && indices.iter().any(|&i| exact_with_parent[i]);
            DuplicateGroup {
                indices: indices.iter().map(|&i| i as u32).collect(),
                exact,
            }
        })
        .collect())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn hashes(vals: &[u64]) -> Vec<u64> {
        vals.to_vec()
    }

    #[test]
    fn hamming_of_identical_is_zero() {
        assert_eq!(hamming_distance(0b1010_1010, 0b1010_1010), 0);
    }

    #[test]
    fn hamming_counts_flipped_bits() {
        assert_eq!(hamming_distance(0b0000, 0b1111), 4);
        assert_eq!(hamming_distance(0b1010, 0b1001), 2);
        assert_eq!(hamming_distance(u64::MAX, 0), 64);
    }

    #[test]
    fn identical_hashes_group_as_exact_duplicates() {
        // Unrelated members must be >10 bits apart from each other AND
        // from 42 (a bare small integer is within threshold of its small
        // neighbors — real dHashes are high-entropy, these stand in).
        let x = 42u64;
        let y = 0x0F0F_0F0F_0000_0000u64;
        let z = 0xF000_0000_0000_F0F0u64;
        let groups = find_duplicates(&hashes(&[x, y, x, x, z])).unwrap();
        let exact: Vec<_> = groups
            .iter()
            .filter(|g| g.exact && g.indices.len() > 1)
            .collect();
        assert_eq!(exact.len(), 1);
        assert_eq!(exact[0].indices, &[0, 2, 3]);
    }

    #[test]
    fn one_bit_flip_is_near_duplicate() {
        let a: u64 = 0b1111_0000;
        let b = a ^ 1; // 1 bit apart
        let groups = find_duplicates(&hashes(&[a, b])).unwrap();
        assert_eq!(groups.len(), 1);
        assert!(!groups[0].exact);
        assert_eq!(groups[0].indices, &[0, 1]);
    }

    #[test]
    fn unrelated_hashes_stay_separate() {
        // Two hashes 30+ bits apart must not group even at a generous threshold.
        let groups =
            find_duplicates(&hashes(&[0x0000_0000_0000_0000, 0xFFFF_FFFF_FFFF_FFFF])).unwrap();
        assert_eq!(groups.len(), 2);
    }

    #[test]
    fn near_duplicate_does_not_chain_unrelated_hashes() {
        // 0..3 bits from A, A..30 bits from B: B must not join via A.
        let a: u64 = 0xFF00_FF00_FF00_FF00;
        let a2 = a ^ 0b111; // 3 bits from a
        let b: u64 = 0x00FF_00FF_00FF_00FF; // far from both
        let groups = find_duplicates(&hashes(&[b, a, a2])).unwrap();
        assert_eq!(groups.len(), 2);
    }

    #[test]
    fn transitive_near_duplicates_merge_into_one_group() {
        // a—a2 1 bit apart, a2—a3 1 bit apart (2 from a): all one group.
        let a: u64 = 1 << 40;
        let a2 = a | (1 << 41);
        let a3 = a2 | (1 << 42);
        let groups = find_duplicates(&hashes(&[a, a2, a3])).unwrap();
        assert_eq!(groups.len(), 1);
        assert_eq!(groups[0].indices, &[0, 1, 2]);
    }

    #[test]
    fn empty_input_is_an_error() {
        assert_eq!(find_duplicates(&[]), Err(CoreError::EmptyInput));
    }

    #[test]
    fn all_unique_hashes_yield_singleton_groups() {
        let groups = find_duplicates(&hashes(&[0, u64::MAX, 0x0000_FFFF_FFFF_0000])).unwrap();
        assert_eq!(groups.len(), 3);
        assert!(groups.iter().all(|g| g.indices.len() == 1 && !g.exact));
    }

    #[test]
    fn grouping_is_deterministic_and_sorted() {
        let input = hashes(&[5, 5, 1, 1, 9]);
        let g1 = find_duplicates(&input).unwrap();
        let g2 = find_duplicates(&input).unwrap();
        assert_eq!(g1, g2);
        assert!(g1.windows(2).all(|w| w[0].indices < w[1].indices));
    }

    #[test]
    fn five_thousand_hashes_group_fast() {
        // Synthetic 5k set: 2500 unique + 2500 near-copies, must complete
        // well under a second (the 60s/5k-photo budget is dominated by
        // hashing+ML, grouping is a rounding error).
        let start = std::time::Instant::now();
        let mut input = Vec::with_capacity(5000);
        for i in 0..2500u64 {
            input.push(i.wrapping_mul(0x9E37_79B9_7F4A_7C15));
            input.push(i.wrapping_mul(0x9E37_79B9_7F4A_7C15) ^ 1);
        }
        let groups = find_duplicates(&input).unwrap();
        let grouped: usize = groups.iter().map(|g| g.indices.len()).sum();
        assert_eq!(grouped, 5000);
        assert!(
            start.elapsed().as_millis() < 1000,
            "grouping 5k hashes took {:?}",
            start.elapsed()
        );
    }
}
