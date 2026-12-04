//! Screenshot heuristics and the `Category`/`Flags` enums that mirror the
//! Kotlin domain models. Pure metadata signals — no ML, no image decode.

use crate::config::{
    SCREENSHOT_ASPECT_RATIO_MAX, SCREENSHOT_ASPECT_RATIO_MIN, SCREENSHOT_MIN_EDGE_PIXELS,
};
use crate::error::CoreError;

/// One category per photo, mirroring the Kotlin `Category` enum.
/// Keep the two in sync — names and order are part of the FFI contract.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, uniffi::Enum)]
pub enum Category {
    People,
    Food,
    Screenshot,
    Meme,
    Document,
    Pet,
    Scenery,
    Other,
}

/// Zero or more quality/duplicate flags per photo, mirroring the Kotlin
/// `Flags` set. A photo has one [`Category`] and many flags.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Default)]
pub struct Flags {
    pub blurry: bool,
    pub too_dark: bool,
    pub too_bright: bool,
    pub duplicate: bool,
    pub near_duplicate: bool,
}

/// Source of the "was this taken by a camera?" signal, behind a trait so
/// tests don't need real EXIF files. Kotlin supplies the parsed value.
pub trait ExifProvider {
    /// True when the photo carries camera EXIF (maker/model/exposure).
    fn has_camera_exif(&self) -> bool;
}

/// Always reports "no camera EXIF" — what MediaStore gives for most
/// screenshots. Useful as a default and in tests.
pub struct NoCameraExif;

impl ExifProvider for NoCameraExif {
    fn has_camera_exif(&self) -> bool {
        false
    }
}

/// The metadata signals a screenshot decision needs.
#[derive(Clone, Copy)]
pub struct HeuristicInput<'a> {
    pub width: usize,
    pub height: usize,
    pub exif: &'a dyn ExifProvider,
}

/// Classify a photo as a [`Category::Screenshot`] from metadata alone:
/// phone-screen aspect ratio + no camera EXIF. All other categories need
/// ML (Kotlin/CLIP), so this returns [`Category::Other`] for anything the
/// heuristics cannot decide.
pub fn detect_category(input: &HeuristicInput<'_>) -> Result<Category, CoreError> {
    if input.width == 0 || input.height == 0 {
        return Err(CoreError::InvalidDimensions {
            expected: 1,
            actual: 0,
        });
    }
    let (long, short) = (input.width.max(input.height), input.width.min(input.height));
    let ratio = short as f32 / long as f32;
    let screen_shaped =
        (SCREENSHOT_ASPECT_RATIO_MIN..=SCREENSHOT_ASPECT_RATIO_MAX).contains(&ratio);
    let big_enough = input.width.min(input.height) >= SCREENSHOT_MIN_EDGE_PIXELS;
    if screen_shaped && big_enough && !input.exif.has_camera_exif() {
        Ok(Category::Screenshot)
    } else {
        Ok(Category::Other)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    struct WithCameraExif;

    impl ExifProvider for WithCameraExif {
        fn has_camera_exif(&self) -> bool {
            true
        }
    }

    fn input(w: usize, h: usize, exif: &dyn ExifProvider) -> HeuristicInput<'_> {
        HeuristicInput {
            width: w,
            height: h,
            exif,
        }
    }

    #[test]
    fn portrait_phone_screenshot_without_exif_is_screenshot() {
        // 1080x2400 = 9:20 phone screen, no EXIF.
        let inp = input(1080, 2400, &NoCameraExif);
        assert_eq!(detect_category(&inp).unwrap(), Category::Screenshot);
    }

    #[test]
    fn landscape_phone_screenshot_without_exif_is_screenshot() {
        // 2400x1080 rotated: 20:9 landscape, still screen-shaped.
        let inp = input(2400, 1080, &NoCameraExif);
        assert_eq!(detect_category(&inp).unwrap(), Category::Screenshot);
    }

    #[test]
    fn classic_16_9_screenshot_without_exif_is_screenshot() {
        let inp = input(1080, 1920, &NoCameraExif);
        assert_eq!(detect_category(&inp).unwrap(), Category::Screenshot);
    }

    #[test]
    fn camera_exif_defeats_screenshot_detection() {
        // Screen-shaped dimensions but real camera EXIF: not a screenshot.
        let inp = input(1080, 2400, &WithCameraExif);
        assert_eq!(detect_category(&inp).unwrap(), Category::Other);
    }

    #[test]
    fn square_image_is_never_screenshot() {
        let inp = input(1000, 1000, &NoCameraExif);
        assert_eq!(detect_category(&inp).unwrap(), Category::Other);
    }

    #[test]
    fn tiny_screen_shaped_image_is_not_screenshot() {
        // Aspect fits but below the minimum edge: an icon, not a screenshot.
        let inp = input(108, 240, &NoCameraExif);
        assert_eq!(detect_category(&inp).unwrap(), Category::Other);
    }

    #[test]
    fn wide_cinema_aspect_is_not_screenshot() {
        let inp = input(3840, 1600, &NoCameraExif);
        assert_eq!(detect_category(&inp).unwrap(), Category::Other);
    }

    #[test]
    fn zero_dimensions_are_rejected() {
        let inp = input(0, 100, &NoCameraExif);
        assert!(detect_category(&inp).is_err());
    }

    #[test]
    fn flags_default_to_all_clear() {
        let f = Flags::default();
        assert!(!f.blurry && !f.too_dark && !f.too_bright);
        assert!(!f.duplicate && !f.near_duplicate);
    }

    #[test]
    fn category_and_flags_are_usable_as_cache_values() {
        // The Room cache stores category + flags per photo — they must be
        // hashable/comparable to serve as cache row values across the FFI.
        let mut set = std::collections::HashSet::new();
        set.insert(Category::Screenshot);
        set.insert(Category::Screenshot);
        set.insert(Category::Other);
        assert_eq!(set.len(), 2);
        let mut fset = std::collections::HashSet::new();
        fset.insert(Flags {
            blurry: true,
            ..Default::default()
        });
        fset.insert(Flags::default());
        assert_eq!(fset.len(), 2);
    }
}
