//! UniFFI surface: the only code Kotlin touches. Thin wrappers over the
//! pure modules — no logic here beyond batching and flag application.
//!
//! NOTE: this is the Phase 6 FFI contract; generated bindings live in
//! `rust/bindings/` (never committed). ExifProvider is flattened to a
//! `has_camera_exif: bool` because UniFFI passes data, not traits.

use crate::config::{
    BLUR_VARIANCE_THRESHOLD, BRIGHTNESS_LUMA_MEAN_THRESHOLD, DARKNESS_LUMA_MEAN_THRESHOLD,
};
use crate::duplicates::find_duplicates as core_find_duplicates;
use crate::error::CoreError;
use crate::heuristics::{detect_category, Category, Flags as CoreFlags, NoCameraExif};
use crate::quality::{blur_score, mean_luminance};
use crate::rerank::{rerank as core_rerank, Candidate, Labels};
use crate::scoring::{score as core_score, ScoreInput};
use crate::{hashing, similarity};

/// Static EXIF providers for the flattened bool — no allocation needed.
static NO_EXIF: NoCameraExif = NoCameraExif;
struct CameraExif;
impl crate::heuristics::ExifProvider for CameraExif {
    fn has_camera_exif(&self) -> bool {
        true
    }
}
static CAMERA_EXIF: CameraExif = CameraExif;

/// A grayscale thumbnail: row-major u8 pixels, `width * height` long.
#[derive(uniffi::Record, Debug, Clone)]
pub struct FfiGrayImage {
    pub width: u32,
    pub height: u32,
    pub pixels: Vec<u8>,
}

/// The metadata signals per photo (flattened EXIF trait).
#[derive(uniffi::Record, Debug, Clone)]
pub struct FfiPhotoMeta {
    pub width: u32,
    pub height: u32,
    pub has_camera_exif: bool,
}

/// Flags, flat for the bridge (mirrors Kotlin `Flags`).
#[derive(uniffi::Record, Debug, Clone, Default)]
pub struct FfiFlags {
    pub blurry: bool,
    pub too_dark: bool,
    pub too_bright: bool,
    pub duplicate: bool,
    pub near_duplicate: bool,
}

/// Per-photo result of `analyze_batch`.
#[derive(uniffi::Record, Debug, Clone)]
pub struct FfiPhotoAnalysis {
    /// 64-bit dHash of the thumbnail.
    pub hash: u64,
    /// Resolution-independent variance-of-Laplacian blur score.
    pub blur_score: f32,
    /// Mean luminance 0–255.
    pub luma_mean: f32,
    /// Heuristic category (screenshot or other).
    pub category: Category,
    /// Quality flags derived from the signals above (duplicate flags are
    /// set later by `find_duplicates` + hash comparison).
    pub flags: FfiFlags,
}

/// A group of duplicate photo indices (positions in the input slice).
#[derive(uniffi::Record, Debug, Clone)]
pub struct FfiDuplicateGroup {
    pub indices: Vec<u32>,
    pub exact: bool,
}

/// A deck candidate for rerank.
#[derive(uniffi::Record, Debug, Clone)]
pub struct FfiCandidate {
    pub photo_id: u64,
    pub embedding: Vec<f32>,
}

/// The entry object Kotlin instantiates.
#[derive(uniffi::Object, Default)]
pub struct Core;

#[uniffi::export]
impl Core {
    #[uniffi::constructor]
    pub fn new() -> Self {
        Self
    }

    /// Batch hash + quality + heuristic category for a scan page.
    /// `images[i]` pairs with `metas[i]`.
    pub fn analyze_batch(
        &self,
        images: Vec<FfiGrayImage>,
        metas: Vec<FfiPhotoMeta>,
    ) -> Result<Vec<FfiPhotoAnalysis>, CoreError> {
        if images.len() != metas.len() {
            return Err(CoreError::InvalidDimensions {
                expected: metas.len(),
                actual: images.len(),
            });
        }
        images
            .iter()
            .zip(metas)
            .map(|(img, meta)| {
                let (w, h) = (img.width as usize, img.height as usize);
                let hash = hashing::dhash(w, h, &img.pixels)?;
                let blur = blur_score(w, h, &img.pixels)?;
                let luma = mean_luminance(w, h, &img.pixels)?;
                let category = detect_category(&crate::heuristics::HeuristicInput {
                    width: w,
                    height: h,
                    exif: if meta.has_camera_exif {
                        &CAMERA_EXIF
                    } else {
                        &NO_EXIF
                    },
                })?;
                let flags = FfiFlags {
                    blurry: blur < BLUR_VARIANCE_THRESHOLD,
                    too_dark: luma < DARKNESS_LUMA_MEAN_THRESHOLD,
                    too_bright: luma > BRIGHTNESS_LUMA_MEAN_THRESHOLD,
                    duplicate: false,
                    near_duplicate: false,
                };
                Ok(FfiPhotoAnalysis {
                    hash,
                    blur_score: blur,
                    luma_mean: luma,
                    category,
                    flags,
                })
            })
            .collect()
    }

    /// Duplicate/near-duplicate grouping over dHashes.
    pub fn find_duplicates(&self, hashes: Vec<u64>) -> Result<Vec<FfiDuplicateGroup>, CoreError> {
        Ok(core_find_duplicates(&hashes)?
            .into_iter()
            .map(|g| FfiDuplicateGroup {
                indices: g.indices,
                exact: g.exact,
            })
            .collect())
    }

    /// Junk-first priority score for one photo.
    pub fn score_photo(&self, category: Category, confidence: f32, flags: FfiFlags) -> f32 {
        core_score(&ScoreInput {
            category,
            confidence,
            flags: CoreFlags {
                blurry: flags.blurry,
                too_dark: flags.too_dark,
                too_bright: flags.too_bright,
                duplicate: flags.duplicate,
                near_duplicate: flags.near_duplicate,
            },
        })
    }

    /// Personalized deck order.
    pub fn rerank_deck(
        &self,
        photo_ids: Vec<u64>,
        embeddings: Vec<Vec<f32>>,
        kept: Vec<Vec<f32>>,
        deleted: Vec<Vec<f32>>,
    ) -> Result<Vec<u64>, CoreError> {
        if photo_ids.len() != embeddings.len() {
            return Err(CoreError::InvalidDimensions {
                expected: photo_ids.len(),
                actual: embeddings.len(),
            });
        }
        let candidates: Vec<Candidate> = photo_ids
            .into_iter()
            .zip(embeddings)
            .map(|(photo_id, embedding)| Candidate {
                photo_id,
                embedding,
            })
            .collect();
        core_rerank(&candidates, &Labels { kept, deleted })
    }

    /// Natural-language/image search primitive.
    pub fn similarity(&self, a: Vec<f32>, b: Vec<f32>) -> Result<f32, CoreError> {
        similarity::cosine_similarity(&a, &b)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn gray(w: u32, h: u32, f: impl Fn(u32, u32) -> u8) -> FfiGrayImage {
        let mut pixels = Vec::with_capacity((w * h) as usize);
        for row in 0..h {
            for col in 0..w {
                pixels.push(f(row, col));
            }
        }
        FfiGrayImage {
            width: w,
            height: h,
            pixels,
        }
    }

    fn meta(w: u32, h: u32, exif: bool) -> FfiPhotoMeta {
        FfiPhotoMeta {
            width: w,
            height: h,
            has_camera_exif: exif,
        }
    }

    #[test]
    fn analyze_batch_hashes_scores_and_classifies() {
        let core = Core::new();
        // A sharp 16:9 screenshot-like image and a flat camera photo.
        // Vertical bands: structure that survives the 64x64 blur
        // normalization (a 2px checkerboard would alias to flat gray).
        let screenshot = gray(1080, 1920, |_r, c| if (c / 16) % 2 == 0 { 255 } else { 0 });
        let camera = gray(64, 64, |_, _| 100);
        let out = core
            .analyze_batch(
                vec![screenshot, camera],
                vec![meta(1080, 1920, false), meta(64, 64, true)],
            )
            .unwrap();
        assert_eq!(out.len(), 2);
        assert_eq!(out[0].category, Category::Screenshot);
        assert_eq!(out[1].category, Category::Other);
        assert!(out[0].blur_score > BLUR_VARIANCE_THRESHOLD);
        assert!(!out[0].flags.blurry);
        // The flat synthetic camera image has zero edge energy, so it
        // legitimately scores 0 and is flagged blurry — variance-of-
        // Laplacian only measures edge energy. We assert its luma and
        // category instead.
        assert_eq!(out[1].luma_mean, 100.0);
    }

    #[test]
    fn analyze_batch_flags_dark_and_bright() {
        let core = Core::new();
        let dark = gray(64, 64, |_, _| 10);
        let bright = gray(64, 64, |_, _| 250);
        let out = core
            .analyze_batch(
                vec![dark, bright],
                vec![meta(64, 64, true), meta(64, 64, true)],
            )
            .unwrap();
        assert!(out[0].flags.too_dark && !out[0].flags.too_bright);
        assert!(out[1].flags.too_bright && !out[1].flags.too_dark);
    }

    #[test]
    fn analyze_batch_rejects_size_mismatch() {
        let core = Core::new();
        let img = gray(64, 64, |_, _| 0);
        assert!(core.analyze_batch(vec![img], vec![]).is_err());
    }

    #[test]
    fn find_duplicates_wraps_core_grouping() {
        let core = Core::new();
        let groups = core.find_duplicates(vec![7, 7, 7 ^ 1]).unwrap();
        assert_eq!(groups.len(), 1);
        assert_eq!(groups[0].indices, vec![0, 1, 2]);
        assert!(groups[0].exact);
    }

    #[test]
    fn score_photo_matches_core_scoring() {
        let core = Core::new();
        let s = core.score_photo(
            Category::Screenshot,
            0.5,
            FfiFlags {
                blurry: true,
                ..Default::default()
            },
        );
        let expected = core_score(&ScoreInput {
            category: Category::Screenshot,
            confidence: 0.5,
            flags: CoreFlags {
                blurry: true,
                ..Default::default()
            },
        });
        assert_eq!(s, expected);
    }

    #[test]
    fn rerank_deck_orders_like_deleted_first() {
        let core = Core::new();
        let out = core
            .rerank_deck(
                vec![1, 2],
                vec![vec![0.0, 1.0], vec![1.0, 0.0]],
                vec![],
                vec![vec![1.0, 0.0]],
            )
            .unwrap();
        assert_eq!(out, vec![2, 1]);
    }

    #[test]
    fn similarity_passes_through() {
        let core = Core::new();
        let s = core.similarity(vec![1.0, 1.0], vec![2.0, 2.0]).unwrap();
        assert!((s - 1.0).abs() < 1e-6);
    }
}
