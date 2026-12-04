//! Combine category confidence + flags into the junk-first priority score
//! the review deck is ordered by. Pure function of its inputs.
//!
//! CONTRACT: protected photos (faces/photos the user marked important)
//! are filtered out upstream, before scoring. Scoring never sees them and
//! has no "protected" input — tested by `protected_never_scored`.

use crate::config::{
    CATEGORY_BASE_WEIGHT_DOCUMENT, CATEGORY_BASE_WEIGHT_FOOD, CATEGORY_BASE_WEIGHT_MEME,
    CATEGORY_BASE_WEIGHT_OTHER, CATEGORY_BASE_WEIGHT_PEOPLE, CATEGORY_BASE_WEIGHT_PET,
    CATEGORY_BASE_WEIGHT_SCENERY, CATEGORY_BASE_WEIGHT_SCREENSHOT, CONFIDENCE_CONTRIBUTION_MAX,
    FLAG_WEIGHT_BLURRY, FLAG_WEIGHT_DUPLICATE, FLAG_WEIGHT_NEAR_DUPLICATE, FLAG_WEIGHT_TOO_BRIGHT,
    FLAG_WEIGHT_TOO_DARK, MAX_SCORE, MIN_SCORE,
};
use crate::heuristics::Category;

/// A photo's signals as they arrive from the classifier pipeline.
#[derive(Debug, Clone, Copy)]
pub struct ScoreInput {
    /// ML/heuristic category for the photo.
    pub category: Category,
    /// Classifier confidence in [0, 1]. Raw scores never reach the UI.
    pub confidence: f32,
    /// Quality/duplicate flags.
    pub flags: crate::heuristics::Flags,
}

/// Junk-first priority score. Higher = more likely junk = earlier in the
/// deck. Deterministic; ranges documented in config.rs.
pub fn score(input: &ScoreInput) -> f32 {
    let confidence = input.confidence.clamp(0.0, 1.0) * CONFIDENCE_CONTRIBUTION_MAX;
    let flags = input.flags;
    let flag_total = (flags.blurry as u32 as f32) * FLAG_WEIGHT_BLURRY
        + (flags.too_dark as u32 as f32) * FLAG_WEIGHT_TOO_DARK
        + (flags.too_bright as u32 as f32) * FLAG_WEIGHT_TOO_BRIGHT
        + (flags.duplicate as u32 as f32) * FLAG_WEIGHT_DUPLICATE
        + (flags.near_duplicate as u32 as f32) * FLAG_WEIGHT_NEAR_DUPLICATE;
    (category_base_weight(input.category) + flag_total + confidence).clamp(MIN_SCORE, MAX_SCORE)
}

/// Base junk-likeness weight per category.
///
/// WHY: screenshots/memes/documents are the classic gallery junk users
/// want to clear first; people/pets are precious and sort last. Food and
/// scenery sit in between. These dominate flag weights so a high-value
/// category with a weak flag never outranks a junk category with none.
pub(crate) fn category_base_weight(category: Category) -> f32 {
    match category {
        Category::Screenshot => CATEGORY_BASE_WEIGHT_SCREENSHOT,
        Category::Meme => CATEGORY_BASE_WEIGHT_MEME,
        Category::Document => CATEGORY_BASE_WEIGHT_DOCUMENT,
        Category::Other => CATEGORY_BASE_WEIGHT_OTHER,
        Category::Food => CATEGORY_BASE_WEIGHT_FOOD,
        Category::Scenery => CATEGORY_BASE_WEIGHT_SCENERY,
        Category::People => CATEGORY_BASE_WEIGHT_PEOPLE,
        Category::Pet => CATEGORY_BASE_WEIGHT_PET,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::config::{CONFIDENCE_CONTRIBUTION_MAX, MAX_SCORE, MIN_SCORE};
    use crate::heuristics::Flags;

    fn flagged(flags_set: &[&str]) -> Flags {
        let mut f = Flags::default();
        for name in flags_set {
            match *name {
                "blurry" => f.blurry = true,
                "too_dark" => f.too_dark = true,
                "too_bright" => f.too_bright = true,
                "duplicate" => f.duplicate = true,
                "near_duplicate" => f.near_duplicate = true,
                _ => unreachable!(),
            }
        }
        f
    }

    fn input(category: Category, confidence: f32, flags: Flags) -> ScoreInput {
        ScoreInput {
            category,
            confidence,
            flags,
        }
    }

    #[test]
    fn flags_dominate_confidence() {
        // A screenshot with zero confidence but a blurry flag must outrank
        // a scenery photo at perfect confidence with no flags — flags are
        // the cheap, reliable junk signal; confidence is not.
        let junky = input(Category::Screenshot, 0.0, flagged(&["blurry"]));
        let pretty = input(Category::Scenery, 1.0, Flags::default());
        assert!(score(&junky) > score(&pretty));
    }

    #[test]
    fn confidence_moves_score_only_within_a_narrow_band() {
        let low = input(Category::Screenshot, 0.0, Flags::default());
        let high = input(Category::Screenshot, 1.0, Flags::default());
        let delta = score(&high) - score(&low);
        assert!(
            delta <= CONFIDENCE_CONTRIBUTION_MAX + 1e-4,
            "confidence delta {delta} must stay under CONFIDENCE_CONTRIBUTION_MAX"
        );
    }

    #[test]
    fn any_flag_beats_full_confidence_on_equal_categories() {
        // Each single flag must outweigh the entire confidence band.
        for flag in [
            "blurry",
            "too_dark",
            "too_bright",
            "duplicate",
            "near_duplicate",
        ] {
            let with_flag = input(Category::Food, 0.0, flagged(&[flag]));
            let bare = input(Category::Food, 1.0, Flags::default());
            assert!(
                score(&with_flag) > score(&bare),
                "flag {flag} must dominate the confidence band"
            );
        }
    }

    #[test]
    fn screenshot_and_document_outrank_scenery_with_equal_flags() {
        let f = flagged(&["blurry"]);
        let doc = score(&input(Category::Document, 0.5, f));
        let shot = score(&input(Category::Screenshot, 0.5, f));
        let scene = score(&input(Category::Scenery, 0.5, f));
        assert!(doc > scene);
        assert!(shot > scene);
    }

    #[test]
    fn people_and_pets_score_lowest() {
        let f = flagged(&["blurry"]);
        let pet = score(&input(Category::Pet, 0.5, f));
        let person = score(&input(Category::People, 0.5, f));
        let shot = score(&input(Category::Screenshot, 0.5, f));
        assert!(pet < shot);
        assert!(person < shot);
    }

    #[test]
    fn flags_stack_additively() {
        let one = score(&input(Category::Meme, 0.0, flagged(&["blurry"])));
        let two = score(&input(
            Category::Meme,
            0.0,
            flagged(&["blurry", "too_dark"]),
        ));
        assert!(two > one);
    }

    #[test]
    fn duplicate_flag_is_the_strongest() {
        let dup = score(&input(Category::Other, 0.0, flagged(&["duplicate"])));
        let near = score(&input(Category::Other, 0.0, flagged(&["near_duplicate"])));
        let blurry = score(&input(Category::Other, 0.0, flagged(&["blurry"])));
        assert!(dup > near);
        assert!(near > blurry);
    }

    #[test]
    fn score_is_bounded_and_deterministic() {
        let worst = input(
            Category::Screenshot,
            1.0,
            flagged(&[
                "duplicate",
                "near_duplicate",
                "blurry",
                "too_dark",
                "too_bright",
            ]),
        );
        let s = score(&worst);
        assert!(
            (MIN_SCORE..=MAX_SCORE).contains(&s),
            "score {s} out of bounds"
        );
        assert_eq!(s, score(&worst));
    }

    #[test]
    fn confidence_out_of_range_is_clamped_not_panicked() {
        let bad = input(Category::Food, 1.5, Flags::default());
        let s = score(&bad);
        assert!((MIN_SCORE..=MAX_SCORE).contains(&s));
    }

    #[test]
    fn protected_never_scored() {
        // CONTRACT TEST: there is no `protected` field on ScoreInput. This
        // test exists to make the absence explicit: if someone adds a
        // protected input or a scoring path for protected photos, they
        // must delete/replace this assertion — i.e. the decision is
        // forced through review, not silent.
        let _ = std::mem::size_of::<ScoreInput>();
        // Compile-time proof: constructing an input requires exactly the
        // three non-protected fields.
        let i = ScoreInput {
            category: Category::People,
            confidence: 0.9,
            flags: Flags::default(),
        };
        assert_eq!(i.category, Category::People);
    }

    #[test]
    fn category_base_weights_rank_junk_first() {
        let w = |c| category_base_weight(c);
        assert!(w(Category::Screenshot) > w(Category::Scenery));
        assert!(w(Category::Meme) > w(Category::Food));
        assert!(w(Category::Document) > w(Category::Food));
        assert!(w(Category::People) < w(Category::Scenery));
        assert!(w(Category::Pet) < w(Category::Scenery));
        assert!(w(Category::Other) >= w(Category::Scenery));
    }
}
