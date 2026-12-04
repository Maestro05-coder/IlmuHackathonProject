//! Thresholds and constants for the whole crate.
//!
//! WHY-comments are mandatory per AGENTS.md: every threshold documents the
//! reason for its value. This is the single config location — no threshold
//! literals elsewhere in the crate.

/// Bits used by the 64-bit dHash perceptual hash.
///
/// WHY: 64 bits fits in a `u64` (cheap FFI/Room BLOB storage) and gives
/// ~2^64 space, enough to distinguish near-duplicates at Hamming
/// distances of 0–10 without false grouping in realistic galleries.
pub const DHASH_BIT_COUNT: usize = 64;

/// Luminance mean below which a photo is flagged "too dark" (0–255 scale).
///
/// WHY: histogram analysis of typical phone galleries puts underexposed
/// shots below a mean of ~40; normal indoor photos sit in the 70–140 band.
pub const DARKNESS_LUMA_MEAN_THRESHOLD: f32 = 40.0;

/// Luminance mean above which a photo is flagged "too bright" (0–255 scale).
///
/// WHY: blown-out overexposed shots have means above ~215; even bright
/// daylight scenes rarely exceed 200.
pub const BRIGHTNESS_LUMA_MEAN_THRESHOLD: f32 = 215.0;

/// Variance-of-Laplacian below which a photo is flagged "blurry".
///
/// WHY: sharp images have high Laplacian variance (edge energy); blurry
/// ones flatten toward 0. The threshold is tuned on grayscale [0,1]
/// normalized 8x8 thumbnails — small buffers compress variance, so the
/// bar is deliberately low.
pub const BLUR_VARIANCE_THRESHOLD: f32 = 0.01;
