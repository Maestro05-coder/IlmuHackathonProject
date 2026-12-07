# AGENTS.md — AI Photo Deletion & Categorization App

Guidance for AI agents (and humans) working in this repo. This extends
`.clinerules` — read both.

## What this app is

An Android app (Kotlin + Jetpack Compose, Rust core via UniFFI) that lets users
review their gallery like Tinder: pick an album (or the whole gallery), swipe
**left to delete / right to keep**, with ML auto-categorization
(people, food, memes, documents, pets, scenery…) plus quality
flags (blurry, too dark/bright, duplicate) so users can jump straight to the
junk — e.g., "all 400 screenshots" — and clear them in seconds.

Core loop: **Load photos → classify → present by category/flags → swipe review
→ confirm → trash via MediaStore → undo.** A personalization loop runs
alongside it: every keep/delete swipe is stored as a label and feeds
`rerank()`, which re-orders the remaining deck.

## Architecture overview

MVVM + unidirectional data flow (UDF). Three layers, dependencies point
downward only:

```
UI (Compose screens)          — render state, dispatch events. No logic.
      ↓ observes StateFlow, sends Events
ViewModel (presentation)      — holds UiState, orchestrates repositories via
      ↓                          viewModelScope + coroutines.
Domain (models)               — pure Kotlin: SwipeDecision, ReviewSession,
      ↓                          Category, Flags, confidence thresholds.
Data (repositories)           — MediaStore access, Room cache, ONNX inference,
      ↓                          personalization labels, Rust FFI bridge.
Rust core (UniFFI)            — hashing, blur scoring, flags, scoring, rerank,
                                 embedding similarity.
```

Key rules:
- **Kotlin is the platform glue and the ML runtime.** Kotlin owns MediaStore,
  permissions, navigation, Compose UI, and runs ONNX inference in Kotlin via
  the ONNX Runtime Android library (CLIP for categories/text embeddings,
  ML Kit for face detection and OCR).
- **Rust is the engine for cheap compute**: hashing, blur/darkness scoring,
  duplicate flags, scoring, `rerank()` and embedding similarity. Rust never
  touches Android APIs. (Moving ONNX inference into Rust is a later option —
  keep the inference call sites thin enough to swap.)

## Module layout

```
android/          # Kotlin + Jetpack Compose app (standard Gradle layout)
  ui/             # Compose screens + components (SwipeCard, PhotoGrid, CategoryChips)
  viewmodel/      # One ViewModel per screen, StateFlow<UiState> + SharedFlow events
  domain/         # Pure models (no Android imports): SwipeDecision, ReviewSession,
                  #   Category, Flags
  data/
    mediastore/   # MediaStore repository (paging, trash, partial-access handling)
    room/         # Classification cache DB (results + embedding BLOBs, never
                  #   photo binaries)
    ml/           # ONNX Runtime Android wrapper (CLIP inference, embeddings)
    mlkit/        # ML Kit face detection + OCR wrappers
    rust/         # Thin wrapper around UniFFI-generated bindings
    personalization/  # PersonalizationRepository: swipe labels → rerank input
rust/             # Rust core: hashing, blur scoring, flags, scoring, rerank
  bindings/       # UniFFI generated — NEVER hand-edit
docs/             # ADRs, model notes, threshold rationale, benchmarks
```


## Component responsibilities

### Compose UI
- **SwipeCard** — the Tinder-style card: draggable photo, left/right gestures,
  snap animations. Stateless; takes a photo + callbacks
  (`onSwipeLeft`, `onSwipeRight`).
- **ReviewScreen** — one album/category at a time; hosts SwipeCard stack,
  progress ("123 / 400"), undo snackbar, and confirm dialog for deletes.
  Protected photos (marked important) are never suggested here.
- **CategoryScreen** — entry point: shows gallery albums + ML category groups
  (Screenshots ×412, Food ×38…) with counts, filterable on both category and
  flags (e.g., Food + blurry + duplicate), driven by cached classification.
- Lazy lists always use `key = photoId` (stable MediaStore ID).
- Destructive actions require confirmation + undo (snackbar) — swipe-left only
  *marks* for deletion; MediaStore trash happens on "Apply".

### ViewModel
- Exposes `StateFlow<ReviewUiState>` (photos, current index, kept/deleted sets,
  progress) and one-shot `SharedFlow` events (undo, errors, session complete).
- ViewModels may call repositories directly; extract a use case only once it
  has real logic (no use-case-per-operation ceremony).
- ML work on `Dispatchers.Default`, MediaStore/file work on `Dispatchers.IO`.

### Data layer
- **MediaStore repository** — handles Android 14+ partial photo access
  (`READ_MEDIA_VISUAL_USER_SELECTED`), including a prompt to expand access
  when the user hits un-selected photos. Deletion uses
  `MediaStore.createTrashRequest()` (recoverable), with
  `createDeleteRequest()` as fallback for OS versions without trash, sent in
  batches of a few hundred URIs.
- **Room cache** — classification rows only (never photo binaries), keyed by
  `(photoId, photoHash, modelVersion)`, with an `embedding BLOB` column so
  unchanged photos are never re-classified and similarity search is cheap.
- **PersonalizationRepository** — every keep/delete swipe is stored as a label
  (photo embedding, decision) and fed into Rust `rerank()` to re-order the
  remaining deck.
- **Protected photos** — users can mark faces or photos as important; these
  are never suggested for deletion by any flow.

### Rust core (UniFFI only)
- Inputs: compressed thumbnail bytes (or raw dimensions/EXIF metadata), never
  full-res bitmaps. The classifier output the bridge exposes is
  category + raw score + embedding vector.
- **Heuristics before inference**: perceptual-hash duplicates and
  blur/darkness scoring run first.
- **`rerank()` / similarity function** — compares candidate photos' embeddings
  against embeddings of photos the user kept or deleted, re-ordering the
  remaining deck per session. Natural-language search (text embedding vs.
  stored image embeddings) is in scope and reuses the same similarity path.
- Pure logic (hashing, blur scoring, flags, scoring, rerank) testable with
  `cargo test`; file I/O kept separate.
- All FFI is UniFFI-generated — no hand-written JNI, no manual `unsafe`
  bridging. Never hand-edit generated bindings.


### ML / models
- **ONNX Runtime Android library** runs inference in Kotlin (on
  `Dispatchers.Default`): the CLIP model for categories and text/image
  embeddings; **ML Kit** for face detection and OCR. Moving ONNX inference
  into Rust is a later option — keep call sites thin enough to swap.
- Quantized int8 models bundled as assets or checksum-verified download;
  inference batched over thumbnails, progress state surfaced in UI.
- `Category` (people, food, memes, documents, pets, scenery,
  other) plus a `Flags` set (blurry, too dark/bright, duplicate,
  near-duplicate) — a photo has one category and many flags. Keep the Kotlin
  domain models and any Rust-side enums in sync, covered by tests on both
  sides.
- Thresholds (raw score → category) live in **one** config location with a
  `// WHY` comment per threshold. Raw scores never reach the UI.
- **Performance target:** full scan of 5,000 photos must complete within
  **60 seconds on a mid-range phone** (e.g., ~4-core, Android 12). Benchmark
  method: a release-build instrumented test over a fixed 5,000-photo fixture
  set, wall-clock time from first MediaStore query to last classification
  cached, run per model change and recorded in `docs/`.
- Privacy: no photo data ever leaves the device; no image content/identifiers
  in analytics.

## Workflows for agents

- **Before editing:** read surrounding code and `.clinerules`. Match existing
  conventions.
- **UI changes:** stateless composables, `collectAsStateWithLifecycle()`,
  no suspend/heavy calls in composition, no business logic in UI layer.
- **Rust changes:** `cargo fmt --check && cargo clippy && cargo test` must
  pass before commit. Generated UniFFI bindings are never committed/edited
  by hand.
- **Tests required for:** the classifier (category + flags), the rerank
  logic, and the swipe/apply logic. Other code gets tests when the logic is
  non-trivial.
- **Commits:** small, one logical change, imperative messages
  (e.g., `Add screenshot classifier bridge`).
- **Before pushing:** `./gradlew lint test` and the Rust checks above.
- Branches: `feature/<topic>`, `fix/<topic>`, `rust/<topic>`.
- Never commit `build/`, `target/`, `.gradle/`, or generated bindings.

## Design decisions worth preserving

1. **Swipe = decision, Apply = deletion.** A swipe never deletes immediately;
   deletions are batched, confirmed once, trash-first (`createTrashRequest()`),
   and undoable. Safer UX and fewer MediaStore round-trips.
2. **Classification is eager per album, lazy per gallery.** Classify a small
   album on entry; the whole-gallery scan runs progressively in the background
   and populates the category screen as results arrive.
3. **Heuristics-first pipeline.** Cheap signals (hash duplicates,
   blur/darkness) filter before ML inference. (The screenshot
   dimension/EXIF heuristic and its category were removed Dec 2026 —
   OS galleries already expose a Screenshots album.)
4. **Cache everything, keyed by content hash + model version, embeddings
   included** so the model upgrading doesn't invalidate cache silently, and
   users don't pay re-classification costs.
5. **Every swipe is a label.** Keep/delete decisions persist and feed
   `rerank()`, so the deck improves as the user reviews.
6. **Protected photos are inviolable.** Faces/photos the user marked important
   are excluded from all deletion suggestions.



## Current build state (Dec 2026)

- Work happens on local branch `rust/core-phases`, pushed to GitHub as
  `rust-additions`. **Never push `main`.**
  `git push origin rust/core-phases:rust-additions`
- The Rust core and its review-flow integration are COMPLETE and shipping
  in the debug APK: whole-gallery background scan with a global progress
  bar (all screens) + foreground-service notification, junk-first deck
  ordering, duplicate/blur/dark badges, swipe-based `rerank()`. 65/65 Rust
  tests, all Kotlin tests green.
- The screenshot category was REMOVED (design record:
  `docs/superpowers/specs/2026-12-07-immediate-navigation-remove-screenshot-design.md`)
  — `Category` is 7 variants on both sides of the FFI.
- **Next up: Phase 0 of the smart-albums design**
  (`docs/superpowers/specs/2026-12-07-smart-albums-design.md`) — smart
  albums on the home screen from the flag signals; ML (Food/People) in
  later phases. Write a plan into `docs/superpowers/plans/` before
  implementing it.
- Kotlin-side rule: the ViewModel is the only caller of `RustEngine`/`Core`.
  Compose code never touches the bridge.
- UniFFI bindings in `android/app/src/main/java/uniffi/` are committed but
  NEVER hand-edited — regenerate after Rust FFI changes:
  `cd rust/photocleaner-core && cargo run --bin uniffi-bindgen -- generate --library /abs/path/rust/target/debug/libphotocleaner_core.so --language kotlin --out-dir /abs/path/rust/bindings`,
  then copy over `uniffi/photocleaner/photocleaner.kt`. Use absolute paths
  (the relative form from older docs misses `../target`).
- Env: `JAVA_HOME=/home/maestro05/tools/jdk17`,
  `ANDROID_HOME=/home/maestro05/Android/Sdk`, cargo at `~/.cargo/bin`.
