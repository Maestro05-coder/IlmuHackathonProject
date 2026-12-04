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

/// Grid the blur scorer normalizes every buffer to before computing the
/// Laplacian.
///
/// WHY: variance-of-Laplacian is resolution-dependent (downsampling strips
/// high-frequency energy), so scoring at arbitrary sizes would make
/// [`BLUR_VARIANCE_THRESHOLD`] meaningless. Normalizing to one fixed grid
/// makes one threshold valid for every thumbnail size Kotlin sends.
pub const BLUR_NORMALIZED_GRID: usize = 64;

/// Variance-of-Laplacian below which a photo is flagged "blurry".
///
/// WHY: sharp images have high Laplacian variance (edge energy); blurry
/// ones flatten toward 0. The threshold is tuned on grayscale [0,1]
/// normalized [`BLUR_NORMALIZED_GRID`]x[`BLUR_NORMALIZED_GRID`] buffers —
/// `blur_score` rescales every input to that grid, so the value holds for
/// any thumbnail resolution.
pub const BLUR_VARIANCE_THRESHOLD: f32 = 0.01;

/// Minimum short/long edge ratio of a phone screen (9:22 ≈ 0.41, so a
/// little slack below 9:16 = 0.5625 keeps tall foldables covered).
///
/// WHY: screenshots are full-screen captures, so short/long matches the
/// device screen. Anything slimmer than this band is not a phone screen.
pub const SCREENSHOT_ASPECT_RATIO_MIN: f32 = 0.45;

/// Maximum short/long edge ratio of a phone screen.
///
/// WHY: 16:10 tablets = 0.625 must pass; 3:4 camera crops = 0.75 and
/// squares = 1.0 must fail. 0.65 splits that gap.
pub const SCREENSHOT_ASPECT_RATIO_MAX: f32 = 0.65;

/// Shortest edge (pixels) a screenshot candidate must have.
///
/// WHY: real phone screens are ≥ ~720px on the short edge. Thumbnails or
/// icons with screen-like aspects are excluded, so tiny UI images don't
/// get misfiled as screenshots.
pub const SCREENSHOT_MIN_EDGE_PIXELS: usize = 480;

/// Maximum Hamming distance (of 64 dHash bits) at which two photos count
/// as near-duplicates.
///
/// WHY: dHash is robust to small edits; screenshots and burst shots
/// typically differ by 0–10 bits after recompression. Above 10 of 64
/// bits (~16%) the structural difference is usually real content change.
pub const NEAR_DUPLICATE_HAMMING_THRESHOLD: u32 = 10;

/// Base junk-likeness weight per category. See
/// `scoring::category_base_weight` for the ranking rationale.
///
/// WHY (table ordering): screenshots/memes/documents are the junk users
/// clear first; people/pets are inviolable-ish and sort last; food,
/// scenery, other are mid. Gaps between adjacent weights exceed every
/// flag weight so category dominates a single flag.
pub const CATEGORY_BASE_WEIGHT_SCREENSHOT: f32 = 100.0;
pub const CATEGORY_BASE_WEIGHT_MEME: f32 = 90.0;
pub const CATEGORY_BASE_WEIGHT_DOCUMENT: f32 = 85.0;
pub const CATEGORY_BASE_WEIGHT_OTHER: f32 = 50.0;
pub const CATEGORY_BASE_WEIGHT_FOOD: f32 = 45.0;
pub const CATEGORY_BASE_WEIGHT_SCENERY: f32 = 20.0;
pub const CATEGORY_BASE_WEIGHT_PEOPLE: f32 = 5.0;
pub const CATEGORY_BASE_WEIGHT_PET: f32 = 5.0;

/// Additive weight for each flag. Ordered by junk-signal strength.
///
/// WHY (values): duplicate means "same content twice" — the clearest
/// delete signal — so it tops the table; near-duplicate is its softer
/// sibling; blurry/too-dark/too-bright are quality-only signals. Each
/// flag weight exceeds CONFIDENCE_CONTRIBUTION_MAX so one flag always
/// beats the entire confidence band (flags dominate confidence).
pub const FLAG_WEIGHT_DUPLICATE: f32 = 30.0;
pub const FLAG_WEIGHT_NEAR_DUPLICATE: f32 = 20.0;
pub const FLAG_WEIGHT_BLURRY: f32 = 10.0;
pub const FLAG_WEIGHT_TOO_DARK: f32 = 8.0;
pub const FLAG_WEIGHT_TOO_BRIGHT: f32 = 8.0;

/// Maximum total contribution of classifier confidence to the score.
///
/// WHY: confidence is the least reliable signal (CLIP guesses), so it may
/// only re-order within a band narrower than the smallest flag weight —
/// a confident guess can never outrank a measured flag.
pub const CONFIDENCE_CONTRIBUTION_MAX: f32 = 5.0;

/// Inclusive score range, for validation and UI scaling.
///
/// WHY: max base (100) + all flags (76) + full confidence (5) = 181;
/// the floor is the people base. One place to rescale if the table moves.
pub const MIN_SCORE: f32 = 0.0;
pub const MAX_SCORE: f32 = 181.0;

/// Weight of the deleted-labels centroid similarity in the rerank blend.
///
/// WHY: users swipe delete far more often than keep, and deleting junk is
/// the app's job — a deck that surfaces lookalikes of already-deleted
/// junk first clears galleries fastest.
pub const RERANK_DELETED_WEIGHT: f32 = 1.0;

/// Weight of the kept-labels centroid similarity (subtracted).
///
/// WHY: below the deleted weight so one bad keep can't bury the whole
/// deck, but large enough to push treasured-photo lookalikes down.
pub const RERANK_KEPT_WEIGHT: f32 = 0.5;
