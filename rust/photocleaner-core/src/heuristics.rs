//! `Category`/`Flags` enums mirroring the Kotlin domain models. Pure
//! metadata types — no ML, no image decode. (The screenshot heuristic and
//! its category were removed: OS galleries already expose a Screenshots
//! album, and classification returns Other until ML lands.)

/// One category per photo, mirroring the Kotlin `Category` enum.
/// Keep the two in sync — names and order are part of the FFI contract.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, uniffi::Enum)]
pub enum Category {
    People,
    Food,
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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn categories_are_usable_as_cache_values() {
        // The Room cache stores category + flags per photo — they must be
        // hashable/comparable to serve as cache row values across the FFI.
        let mut set = std::collections::HashSet::new();
        set.insert(Category::Other);
        set.insert(Category::Other);
        set.insert(Category::Food);
        assert_eq!(set.len(), 2);
    }

    #[test]
    fn flags_default_to_all_clear() {
        let f = Flags::default();
        assert!(!f.blurry && !f.too_dark && !f.too_bright);
        assert!(!f.duplicate && !f.near_duplicate);
    }

    #[test]
    fn flags_are_usable_as_cache_values() {
        let mut fset = std::collections::HashSet::new();
        fset.insert(Flags {
            blurry: true,
            ..Default::default()
        });
        fset.insert(Flags::default());
        assert_eq!(fset.len(), 2);
    }
}
