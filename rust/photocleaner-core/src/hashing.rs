//! Perceptual hashing (dHash, 64-bit) on raw grayscale pixel buffers.
//! The caller decodes thumbnails; Rust only sees pixels.

use crate::config::DHASH_BIT_COUNT;
use crate::error::CoreError;

/// Grid width for dHash (adjacent-pair comparison needs +1 column).
const GRID_W: usize = 9;
/// Grid height for dHash.
const GRID_H: usize = 8;

/// Compute the 64-bit difference hash (dHash) of a grayscale image.
///
/// Input is a row-major `u8` grayscale buffer of `width * height` pixels.
/// The image is box-downscaled to 9x8; bit (row, col) is set when
/// `gray[r][c] > gray[r][c + 1]` — 8 comparisons per row x 8 rows = 64 bits.
pub fn dhash(width: usize, height: usize, gray: &[u8]) -> Result<u64, CoreError> {
    if gray.is_empty() {
        return Err(CoreError::EmptyInput);
    }
    if gray.len() != width * height {
        return Err(CoreError::InvalidDimensions {
            expected: width * height,
            actual: gray.len(),
        });
    }

    let grid = box_downscale(gray, width, height, GRID_W, GRID_H);

    let mut hash: u64 = 0;
    let mut bit = 0;
    for row in 0..GRID_H {
        for col in 0..(GRID_W - 1) {
            if grid[row * GRID_W + col] > grid[row * GRID_W + col + 1] {
                hash |= 1 << bit;
            }
            bit += 1;
        }
    }
    debug_assert_eq!(bit, DHASH_BIT_COUNT);
    Ok(hash)
}

/// Box-filter downscale of a row-major u8 grayscale buffer to
/// `out_w x out_h`. Averaging in u32 to avoid overflow.
/// Shared with `quality`, which normalizes buffers the same way.
pub(crate) fn box_downscale(
    gray: &[u8],
    width: usize,
    height: usize,
    out_w: usize,
    out_h: usize,
) -> Vec<u8> {
    let mut out = vec![0u8; out_w * out_h];
    for out_row in 0..out_h {
        let src_row_start = out_row * height / out_h;
        let src_row_end = ((out_row + 1) * height / out_h).max(src_row_start + 1);
        for out_col in 0..out_w {
            let src_col_start = out_col * width / out_w;
            let src_col_end = ((out_col + 1) * width / out_w).max(src_col_start + 1);
            let mut sum: u32 = 0;
            let mut count: u32 = 0;
            for row in src_row_start..src_row_end.min(height) {
                for col in src_col_start..src_col_end.min(width) {
                    sum += u32::from(gray[row * width + col]);
                    count += 1;
                }
            }
            out[out_row * out_w + out_col] = (sum / count.max(1)) as u8;
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Helper: build a row-major grayscale buffer from a closure.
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
    fn left_to_right_gradient_hashes_to_zero() {
        // Brightness increases left→right: left pixel never brighter than
        // right neighbor, so every comparison bit is 0.
        let width = 90;
        let height = 80;
        let img = buffer(width, height, |_, col| ((col * 255) / width) as u8);
        assert_eq!(dhash(width, height, &img).unwrap(), 0);
    }

    #[test]
    fn right_to_left_gradient_hashes_to_all_ones() {
        // Brightness decreases left→right: left pixel always brighter,
        // so every comparison bit is 1.
        let width = 90;
        let height = 80;
        let img = buffer(width, height, |_, col| (255 - (col * 255) / width) as u8);
        assert_eq!(dhash(width, height, &img).unwrap(), u64::MAX);
    }

    #[test]
    fn constant_image_hashes_to_zero() {
        let img = vec![128u8; 64 * 64];
        assert_eq!(dhash(64, 64, &img).unwrap(), 0);
    }

    #[test]
    fn same_image_at_two_scales_hashes_identically() {
        // A vertical half-split pattern rendered at 200x100 and 100x50
        // must produce the same hash (scale invariance of the coarse grid).
        let pattern = |width: usize, _height: usize, col: usize| {
            if col < width / 2 {
                200u8
            } else {
                20u8
            }
        };
        let big = buffer(200, 100, |_r, c| pattern(200, 100, c));
        let small = buffer(100, 50, |_r, c| pattern(100, 50, c));
        assert_eq!(
            dhash(200, 100, &big).unwrap(),
            dhash(100, 50, &small).unwrap()
        );
    }

    #[test]
    fn flat_buffer_rejects_wrong_dimensions() {
        let img = vec![0u8; 10];
        assert_eq!(
            dhash(4, 4, &img),
            Err(CoreError::InvalidDimensions {
                expected: 16,
                actual: 10
            })
        );
    }

    #[test]
    fn empty_buffer_is_rejected() {
        assert_eq!(dhash(0, 0, &[]), Err(CoreError::EmptyInput));
    }

    #[test]
    fn distinct_patterns_produce_distinct_hashes() {
        let a = buffer(64, 64, |_, c| if c < 32 { 255 } else { 0 });
        let b = buffer(64, 64, |r, _| if r < 32 { 255 } else { 0 });
        assert_ne!(dhash(64, 64, &a).unwrap(), dhash(64, 64, &b).unwrap());
    }
}
