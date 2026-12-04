//! Cosine similarity on f32 vectors. No external crates.

use crate::error::CoreError;

/// Cosine similarity in [-1, 1]. Errors on empty or mismatched vectors.
pub fn cosine_similarity(a: &[f32], b: &[f32]) -> Result<f32, CoreError> {
    if a.is_empty() || b.is_empty() {
        return Err(CoreError::EmptyInput);
    }
    if a.len() != b.len() {
        return Err(CoreError::DimensionMismatch {
            expected: a.len(),
            actual: b.len(),
        });
    }
    let dot: f32 = a.iter().zip(b).map(|(x, y)| x * y).sum();
    let norm_a: f32 = a.iter().map(|x| x * x).sum::<f32>().sqrt();
    let norm_b: f32 = b.iter().map(|x| x * x).sum::<f32>().sqrt();
    if norm_a == 0.0 || norm_b == 0.0 {
        return Ok(0.0);
    }
    Ok(dot / (norm_a * norm_b))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn identical_vectors_score_one() {
        let a = [0.5, -1.0, 2.0];
        assert!((cosine_similarity(&a, &a).unwrap() - 1.0).abs() < 1e-6);
    }

    #[test]
    fn opposite_vectors_score_minus_one() {
        let a = [1.0, 2.0];
        let b = [-1.0, -2.0];
        assert!((cosine_similarity(&a, &b).unwrap() + 1.0).abs() < 1e-6);
    }

    #[test]
    fn orthogonal_vectors_score_zero() {
        assert!((cosine_similarity(&[1.0, 0.0], &[0.0, 1.0]).unwrap()).abs() < 1e-6);
    }

    #[test]
    fn similarity_ignores_magnitude() {
        // Same direction, different lengths: still ~1.
        let s = cosine_similarity(&[1.0, 1.0], &[10.0, 10.0]).unwrap();
        assert!((s - 1.0).abs() < 1e-6);
    }

    #[test]
    fn mismatched_lengths_are_an_error() {
        assert_eq!(
            cosine_similarity(&[1.0, 2.0], &[1.0]),
            Err(CoreError::DimensionMismatch {
                expected: 2,
                actual: 1
            })
        );
    }

    #[test]
    fn empty_vectors_are_an_error() {
        assert_eq!(cosine_similarity(&[], &[]), Err(CoreError::EmptyInput));
    }

    #[test]
    fn zero_vector_scores_zero_without_panicking() {
        let s = cosine_similarity(&[0.0, 0.0], &[1.0, 2.0]).unwrap();
        assert_eq!(s, 0.0);
    }
}
