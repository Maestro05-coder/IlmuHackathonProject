//! Quality scoring on raw grayscale pixel buffers: blur (variance of
//! Laplacian) and brightness (mean luminance).

use crate::config::BLUR_NORMALIZED_GRID;
use crate::error::CoreError;
use crate::hashing::box_downscale;

/// Compute the blur score of a grayscale image: the variance of the
/// Laplacian, computed on [0,1]-normalized pixels.
///
/// The input is first box-downscaled to a fixed
/// [`BLUR_NORMALIZED_GRID`]x[`BLUR_NORMALIZED_GRID`] grid, so the score —
/// and therefore [`crate::config::BLUR_VARIANCE_THRESHOLD`] — is
/// resolution-independent.
///
/// Low variance ⇒ little edge energy ⇒ blurry.
pub fn blur_score(width: usize, height: usize, gray: &[u8]) -> Result<f32, CoreError> {
    if gray.is_empty() {
        return Err(CoreError::EmptyInput);
    }
    if gray.len() != width * height {
        return Err(CoreError::InvalidDimensions {
            expected: width * height,
            actual: gray.len(),
        });
    }
    if width < 3 || height < 3 {
        return Err(CoreError::InvalidDimensions {
            expected: 9,
            actual: gray.len(),
        });
    }

    let grid = box_downscale(
        gray,
        width,
        height,
        BLUR_NORMALIZED_GRID,
        BLUR_NORMALIZED_GRID,
    );
    let w = BLUR_NORMALIZED_GRID;

    // 4-neighbor Laplacian on the interior; normalized to [0,1] pixels.
    let at = |row: usize, col: usize| f32::from(grid[row * w + col]) / 255.0;
    let mut sum = 0.0f32;
    let mut sum_sq = 0.0f32;
    let mut count = 0u64;
    for row in 1..w - 1 {
        for col in 1..w - 1 {
            let lap = 4.0 * at(row, col)
                - at(row - 1, col)
                - at(row + 1, col)
                - at(row, col - 1)
                - at(row, col + 1);
            sum += lap;
            sum_sq += lap * lap;
            count += 1;
        }
    }
    let mean = sum / count as f32;
    let variance = sum_sq / count as f32 - mean * mean;
    Ok(variance.max(0.0))
}

/// Compute the mean luminance of a grayscale buffer on the 0–255 scale,
/// used for the too-dark / too-bright flags.
pub fn mean_luminance(width: usize, height: usize, gray: &[u8]) -> Result<f32, CoreError> {
    if gray.is_empty() {
        return Err(CoreError::EmptyInput);
    }
    if gray.len() != width * height {
        return Err(CoreError::InvalidDimensions {
            expected: width * height,
            actual: gray.len(),
        });
    }
    let total: u64 = gray.iter().map(|p| u64::from(*p)).sum();
    Ok(total as f32 / gray.len() as f32)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::config::{BLUR_VARIANCE_THRESHOLD, DARKNESS_LUMA_MEAN_THRESHOLD};

    fn buffer(width: usize, height: usize, f: impl Fn(usize, usize) -> u8) -> Vec<u8> {
        let mut out = Vec::with_capacity(width * height);
        for row in 0..height {
            for col in 0..width {
                out.push(f(row, col));
            }
        }
        out
    }

    #[test]
    fn flat_image_has_zero_blur_score() {
        let img = vec![100u8; 32 * 32];
        assert_eq!(blur_score(32, 32, &img).unwrap(), 0.0);
    }

    #[test]
    fn sharp_checkerboard_scores_above_blur_threshold() {
        // 8x8 checkerboard has maximal edge energy.
        let img = buffer(32, 32, |r, c| if (r + c) % 2 == 0 { 255 } else { 0 });
        let score = blur_score(32, 32, &img).unwrap();
        assert!(
            score > BLUR_VARIANCE_THRESHOLD,
            "checkerboard score {score} should exceed blur threshold"
        );
    }

    #[test]
    fn blurred_checkerboard_scores_below_sharp_one() {
        // A smoothed checkerboard (4x4 block averages) has less edge
        // energy than the pure one.
        let sharp = buffer(32, 32, |r, c| if (r + c) % 2 == 0 { 255 } else { 0 });
        let soft = buffer(
            32,
            32,
            |r, c| {
                if ((r / 2) + (c / 2)) % 2 == 0 {
                    255
                } else {
                    0
                }
            },
        );
        assert!(blur_score(32, 32, &sharp).unwrap() > blur_score(32, 32, &soft).unwrap());
    }

    #[test]
    fn blur_score_is_resolution_independent() {
        // The same structure rendered at two thumbnail sizes must score
        // identically: blur_score normalizes to a fixed grid internally,
        // so one threshold works for any input resolution.
        let small = buffer(32, 32, |r, _| if r < 16 { 255 } else { 0 });
        let big = buffer(128, 128, |r, _| if r < 64 { 255 } else { 0 });
        let a = blur_score(32, 32, &small).unwrap();
        let b = blur_score(128, 128, &big).unwrap();
        assert_eq!(
            a, b,
            "same structure at different sizes must score identically"
        );
    }

    #[test]
    fn blur_score_is_deterministic() {
        let img = buffer(16, 16, |r, c| ((r * 7 + c * 13) % 256) as u8);
        let a = blur_score(16, 16, &img).unwrap();
        let b = blur_score(16, 16, &img).unwrap();
        assert_eq!(a, b);
    }

    #[test]
    fn mean_luminance_of_constant_image_is_that_value() {
        let img = vec![80u8; 50 * 40];
        assert_eq!(mean_luminance(50, 40, &img).unwrap(), 80.0);
    }

    #[test]
    fn mean_luminance_of_mid_gradient_is_midpoint() {
        // Gradient 0..255 across 256 pixels averages ~127.5.
        let img: Vec<u8> = (0..255u32).map(|v| v as u8).collect();
        let mean = mean_luminance(255, 1, &img).unwrap();
        assert!((mean - 127.0).abs() < 1.0);
    }

    #[test]
    fn dark_image_flagged_by_config_threshold() {
        // A nearly-black photo falls below the darkness threshold.
        let img = vec![10u8; 32 * 32];
        let mean = mean_luminance(32, 32, &img).unwrap();
        assert!(mean < DARKNESS_LUMA_MEAN_THRESHOLD);
    }

    #[test]
    fn blur_rejects_empty_and_mismatched_buffers() {
        assert_eq!(blur_score(0, 0, &[]), Err(CoreError::EmptyInput));
        assert_eq!(
            blur_score(4, 4, &[0u8; 5]),
            Err(CoreError::InvalidDimensions {
                expected: 16,
                actual: 5
            })
        );
        assert_eq!(
            mean_luminance(4, 4, &[0u8; 5]),
            Err(CoreError::InvalidDimensions {
                expected: 16,
                actual: 5
            })
        );
    }

    #[test]
    fn blur_rejects_tiny_images() {
        let img = vec![0u8; 4];
        assert!(blur_score(2, 2, &img).is_err());
    }
}
