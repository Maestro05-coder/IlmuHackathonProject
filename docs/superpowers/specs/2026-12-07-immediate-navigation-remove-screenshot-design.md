# Design: immediate album entry + remove screenshot category

Date: 2026-12-07
Status: approved (verbal, in session)

## Intent and why

Device testing (WhatsApp album, several hundred photos) showed two real
problems with the current design:

1. **Big albums are locked out.** `ReviewViewModel` only emits
   `NavigateToReview` in the `finally` of the analysis job, so the user
   stares at the album list for the whole classification. Small albums
   enter fine, proving the flow itself works — the gate is the wait.
2. **The screenshot category is redundant.** Android galleries already
   surface a "Screenshots" album; the OS-level grouping is where users
   go to clear screenshots. A separate classifier category adds UI noise
   (badges) and classifier surface for no user-visible benefit.

Also reported: swipe animation is jittery on small albums — separate
investigation, explicitly out of scope here.

## Goals

- User can enter any album immediately after tapping it, regardless of
  size; classification runs in the background with visible progress
  ("Classifying photos… %").
- Junk-first deck ordering still applies once analysis lands.
- `Category::Screenshot` / `Category.SCREENSHOT` removed from Rust core,
  Kotlin domain, tests, and scoring. Bindings regenerated, never
  hand-edited.

## Non-goals / anti-goals

- No new classifier work (CLIP remains a TODO; its placeholder stays).
- No changes to swipe/deletion semantics.
- No "silent" removal: consequences accepted by the product owner —
  junk-first ordering now rests only on quality flags
  (blurry, too dark/bright, duplicate, near-duplicate) until ML lands.

## Approaches considered

- **A: Hide the screenshot label, keep the signal internally** (rejected):
  cheapest, preserves junk-first boost from screenshot detection — but the
  owner chose full removal (B) for simplicity; OS album covers the use case.
- **B (chosen): fully remove the category.** Classifier returns Other for
  every photo; `detect_category()` and its config constants go away;
  `hasCameraExif` plumbing (only consumer: detect_category) is removed too.
- **C: Keep block-until-classified, add progress on the home screen**
  (rejected): keeps users waiting before they can act; the review screen
  already has the overlay and the analysis generation guards make
  background updates safe.

## Decided

- Navigation moves to photo-load success; analysis becomes purely
  background. Tests pinning "classify then navigate" are updated to pin
  "navigate immediately, analyze in background".
- Rust: remove `Category::Screenshot`, screenshot heuristics and config
  constants, `FfiPhotoMeta.has_camera_exif` (regenerated bindings), and
  rework `scoring.rs` weights/tests around the remaining categories.
- Kotlin: remove `Category.SCREENSHOT`, its badge mapping, and test
  fixtures referencing it.
- Jitter fix: follow-up task after this design lands.

## Left to the builder

- Exact commit split (suggested: navigation change; Rust removal; Kotlin
  removal/regen — may merge Rust+Kotlin to keep bindings in sync).
- Whether `FfiPhotoMeta` keeps a `hasCameraExif` field for future CLIP use
  (default: remove; re-add when a real classifier needs it).
