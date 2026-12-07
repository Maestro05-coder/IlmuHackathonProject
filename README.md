# Photo Cleaner

Clear years of photo junk in minutes — without a single photo leaving your phone.

A privacy-first Android app that turns cleaning your camera roll into a
Tinder-style swipe session: **left to delete, right to keep**, with an
on-device analysis engine that puts the junk in front of you first.

## The problem

Camera rolls accrete. Blurry shots that looked fine in the viewfinder. Three
near-identical versions of the same group photo. Too-dark restaurant pics.
400 screenshots saved from two years of "I'll read this later". A typical
gallery is thousands of photos, and a large slice of them is dead weight.

Deleting that weight today is painful:

- **Built-in galleries have no review loop.** You select, tap, select, tap —
  one at a time, with no sense of progress and no way to jump straight to
  the junk.
- **The junk isn't labeled.** Nothing tells you *which* photos are blurry,
  duplicated, or dark — you have to open each one to find out.
- **"Cleanup" apps that do this exist in the cloud.** They scan your photos
  on someone else's servers. For a folder containing your entire life, that
  is the wrong trade.

The result: nobody cleans their gallery, and it keeps growing.

## The solution

Photo Cleaner flips the interaction. Instead of browsing and selecting, you
**review like a deck of cards**:

1. **Load** — pick an album or the whole gallery; a background scan hashes
   and scores every photo (duplicates, blur, darkness) while a global
   progress bar fills.
2. **Surface the junk** — smart albums and quality flags let you jump
   straight into "all my duplicates" or "everything blurry" instead of
   wading through good photos to find bad ones.
3. **Swipe** — left marks for deletion, right keeps. Swiping is fast,
   physical, and undoable — and every swipe teaches the deck: photos
   similar to ones you deleted surface earlier, ones like photos you kept
   sink.
4. **Apply** — a swipe never deletes. Marked photos are batched into a
   single confirmation, then moved to the system trash
   (`MediaStore.createTrashRequest()`) — recoverable from your gallery app,
   with undo before you leave the screen.

Everything — hashing, scoring, flags, personalization — runs on the device.
No account, no upload, no network calls with your photos.

## How it's built

Kotlin is the platform glue; Rust is the engine for cheap compute; the two
meet only through UniFFI-generated bindings.

```
UI (Jetpack Compose)      swipe cards, album picker, progress
      ↓
ViewModels (MVVM, UDF)    StateFlow<UiState> in, events out
      ↓
Domain (pure Kotlin)      SwipeDecision, ReviewSession, Category, Flags
      ↓
Data                      MediaStore (paging, trash), Room cache,
                           ML Kit (face detection, OCR), Rust FFI bridge
      ↓
Rust core (UniFFI)        hashing, blur/darkness scoring, duplicate flags,
                           junk-first ordering, rerank(), similarity
```

- **Kotlin + Jetpack Compose** — UI, navigation, MediaStore access, and ML
  inference (ONNX Runtime Android for CLIP embeddings, ML Kit for faces and
  OCR) on `Dispatchers.Default`.
- **Rust core** — perceptual hashing, blur/darkness scoring, duplicate
  detection, junk-first deck ordering, and `rerank()` personalization.
  Pure logic, tested with `cargo test`, no Android APIs.
- **Room cache** — classification results keyed by
  `(photoId, photoHash, modelVersion)` with embeddings as BLOBs, so an
  unchanged photo is never re-analyzed.
- **Heuristics before ML** — cheap signals (hash duplicates, blur, darkness)
  run before any model inference; the pipeline is designed so inference can
  move into Rust later without touching call sites.

**Performance target:** a full scan of 5,000 photos in under 60 seconds on
a mid-range phone (~4-core, Android 12), benchmarked on a fixed fixture set
per model change and recorded in `docs/`.

## What works today

- Album picker (whole gallery or any album: Camera, WhatsApp, Screenshots, …)
- Whole-gallery background scan with global progress bar and a
  foreground-service notification
- Junk-first deck ordering — duplicates, blurry, and dark photos come to
  the top of the review queue
- Per-photo quality badges: duplicate / near-duplicate / blurry / too dark /
  too bright
- Swipe review loop with progress, undo, and swipe-based personalization
  (`rerank()`)
- Safe deletion: swipes only mark; "Apply" batches one confirmed,
  trash-first request
- Fully on-device — photos never leave the phone

## What's next

- Smart albums on the home screen from the flag signals (Duplicates ×N,
  Blurry ×N, …), then ML categories (Food, People, Documents) — see
  `docs/superpowers/specs/2026-12-07-smart-albums-design.md`
- Natural-language search ("food", "receipts") via CLIP text embeddings
  over cached image embeddings
- Full architecture plan: [`AGENTS.md`](AGENTS.md)
- App-level details (features, layout, limitations):
  [`android/README.md`](android/README.md)

## Build & run

```bash
git clone https://github.com/Maestro05-coder/IlmuHackathonProject.git
cd IlmuHackathonProject/android
./gradlew :app:assembleDebug        # debug APK → app/build/outputs/apk/debug/
./gradlew :app:testDebugUnitTest    # Kotlin unit tests
```

Open the `android/` folder in Android Studio to run on a device or emulator
(API 26+); the first launch asks for photo access.

Rust core (optional — bindings are committed, so the app builds without it):

```bash
cd rust/photocleaner-core
cargo fmt --check && cargo clippy && cargo test
```

## Repo layout

```
android/   Kotlin + Jetpack Compose app (MVVM, unidirectional data flow)
rust/      Rust core: hashing, scoring, flags, rerank (UniFFI, never JNI)
docs/      Design specs, ADRs, benchmarks, licenses
```
