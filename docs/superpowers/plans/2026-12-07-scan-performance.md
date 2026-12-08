# Scan Performance Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Cut the first-scan cost on device by decoding ONE bounded, EXIF-upright thumbnail per photo (shared by Rust hashing and ML Kit labeling, ~256px instead of full-res for ML) and labeling photos in parallel with a bounded pool.

**Architecture:** The analyzer's per-photo pipeline becomes: one `loadRgbThumbnail` decode (bounds pass → sampleSize → decode → EXIF-rotate → pixels) whose `IntArray` feeds BOTH the Rust grayscale conversion (existing `grayscaleBytes`) and the ML Kit classifier (rebuilt as a small Bitmap inside the device-only classifier). A JVM-pure `RgbThumbnail` type keeps every seam unit-testable; a semaphore-bounded parallel map runs ML labeling with 4 in flight.

**Tech Stack:** Kotlin, coroutines (Semaphore), ML Kit Image Labeling 17.0.9, existing BitmapFactory machinery in `MediaStorePhotoRepository`.

**Spec:** `docs/superpowers/specs/2026-12-07-smart-albums-phase-1-2-design.md` ("First-run double decode... share one RGB decode and derive grayscale from it (builder's call)"; benchmark posture: target, not gate). User request Dec 2026: "proceed with these 3 fixes" (bounded ML decode, shared decode, parallel labeling).

## Global Constraints

- No Rust changes, no FFI changes, no new Gradle dependencies.
- Every classifier failure still degrades to "photo not labeled" — never throws into the scan; CancellationException always rethrown.
- Behavior invariants: hash values for unchanged photos stay identical (same 256px EXIF-upright input → same grayscale → same dHash — cache rows must not invalidate); partial-delivery sequencing from the fix wave unchanged (rust partial before labels, second partial after, empty labels = single partial).
- The 60 s / 5,000-photo budget stays a target; no device attached during the build — the user benchmarks after.
- Tests: JUnit4 + coroutines-test, hand-written fakes, backtick sentence names.
- Branch: continue on `feature/smart-albums-ml` (merge decision pending the user's device test).
- Build env: `JAVA_HOME=/home/maestro05/tools/jdk17`, `ANDROID_HOME=/home/maestro05/Android/Sdk`, Gradle from `android/`; focused: `./gradlew :app:testDebugUnitTest --tests "..."`.

## Review Focus

1. **Cache invalidation via hash change** — if the shared decode changes pixel input to the dHash even slightly (different sample size, lost EXIF flip), every existing Room row looks "changed" and the whole gallery re-analyzes. The shared decode must produce byte-identical grayscale to today's `loadGrayscaleThumbnail`. Test in Task 1 (the MediaStore path itself is compile-gated; pin the derivation functions and keep the decode parameters identical).
2. **Decode failure now also means unlabeled** — a photo whose RGB decode fails gets the hash-0 fallback AND no label (today ML could still label it via fromFilePath). Accepted consequence of sharing; must degrade, not crash. Test in Task 1.
3. **Parallel labeling must not change degrade semantics** — one photo's labeler failure must not cancel siblings; cancellation of the scan must stop the pool promptly. Test in Task 2.
4. **Partial sequencing preserved** — the fix-wave contract (rust partial + progress before labels, labeled partial after, empty = single partial) survives the interface change. Test in Task 1 (LabeledChunkFlowTest extended to the new signature).
5. **Memory ceiling** — the pool must bound concurrent bitmaps (4 × 256px ≈ 1 MB) and never accumulate the whole chunk's decoded pixels beyond the chunk (already chunked at 100).

---

### Task 1: One shared bounded decode — `RgbThumbnail` seam

**Files:**
- Modify: `android/app/src/main/java/com/ilmu/photocleaner/data/Grayscale.kt` (add `RgbThumbnail`)
- Modify: `android/app/src/main/java/com/ilmu/photocleaner/data/PhotoRepository.kt` (`loadRgbThumbnail` replaces `loadGrayscaleThumbnail`)
- Modify: `android/app/src/main/java/com/ilmu/photocleaner/data/MediaStorePhotoRepository.kt` (decode to upright pixels, drop the grayscale step)
- Modify: `android/app/src/main/java/com/ilmu/photocleaner/data/mlkit/CategoryClassifier.kt` (`classify(images: Map<Long, RgbThumbnail>)`)
- Modify: `android/app/src/main/java/com/ilmu/photocleaner/data/mlkit/MlKitCategoryClassifier.kt` (`RgbThumbnail` → `Bitmap` → `InputImage`; no more `fromFilePath`)
- Modify: `android/app/src/main/java/com/ilmu/photocleaner/data/rust/RustPhotoAnalyzer.kt` + `data/mlkit/LabeledChunkFlow.kt` (decode once, derive grayscale, pass the map to the classifier)
- Test: `android/app/src/test/java/com/ilmu/photocleaner/data/GrayscaleTest.kt` (extend), `data/mlkit/LabeledChunkFlowTest.kt` (signature + one new case)

**Interfaces:**
- Produces:
  - `data class RgbThumbnail(val width: Int, val height: Int, val pixels: IntArray)` — same hand-written equals/hashCode pattern as `GrayThumbnail`; in `Grayscale.kt`
  - `suspend fun PhotoRepository.loadRgbThumbnail(photo: Photo, maxEdgePx: Int = 256): RgbThumbnail?` — replaces `loadGrayscaleThumbnail` (deleted; `GrayThumbnail` deleted too — grayscale derivation moves to the analyzer via existing `grayscaleBytes`)
  - `CategoryClassifier.classify(images: Map<Long, RgbThumbnail>): Map<Long, LabeledCategory>`

- [ ] **Step 1: Failing tests.** Extend `GrayscaleTest`: `RgbThumbnail` equals/hashCode contract (content equality on pixels). Update `LabeledChunkFlowTest` to the new `Map<Long, RgbThumbnail>` classifier signature and ADD: a photo whose id is missing from the images map (decode failure) still gets its rust partial and simply stays unlabeled.
- [ ] **Step 2: RED run** — `:app:testDebugUnitTest --tests "com.ilmu.photocleaner.data.GrayscaleTest" --tests "com.ilmu.photocleaner.data.mlkit.*"` fails to compile (unresolved `RgbThumbnail`).
- [ ] **Step 3: Implement** — the decode parameters stay EXACTLY today's: bounds pass → `sampleSizeFor(..., maxEdgePx)` → decodeStream → `applyExifRotation` → `getPixels` → `RgbThumbnail(w, h, pixels)` (stride = w). Analyzer: per chunk, `loadRgbThumbnail` (IO, existing section shape) → derive `GrayThumbnail` via `grayscaleBytes(w, h, w, thumb.pixels)` for Rust → surviving thumbs' map into `LabeledChunkFlow` → `classifier.classify(images)`. Decode failures fall back exactly as today (hash-0 signal, no thumbnail → not in the map → unlabeled). `MlKitCategoryClassifier`: `Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)` → `InputImage.fromBitmap(..., 0)` — pixel data already upright, no EXIF handling, no IO hop. Delete `loadGrayscaleThumbnail`/`GrayThumbnail` and every fake override (mechanical).
- [ ] **Step 4: Full gate** — `./gradlew test` green (fakes updated mechanically).
- [ ] **Step 5: Commit** — `git add -A android/app/src && git commit -m "Decode one bounded thumbnail per photo for hashing and labels"`

---

### Task 2: Bounded-parallel labeling

**Files:**
- Create: `android/app/src/main/java/com/ilmu/photocleaner/data/mlkit/MapBounded.kt`
- Modify: `android/app/src/main/java/com/ilmu/photocleaner/data/mlkit/MlKitCategoryClassifier.kt`
- Test: Create `android/app/src/test/java/com/ilmu/photocleaner/data/mlkit/MapBoundedTest.kt`

**Interfaces:**
- Consumes: `RgbThumbnail` map from Task 1.
- Produces: `suspend fun <T, R> mapBounded(items: List<T>, limit: Int, block: suspend (T) -> R): List<R>` — results in input order, at most `limit` blocks in flight, cancellation-propagating.

- [ ] **Step 1: Failing tests.** With gates: (a) max observed concurrency ≤ limit; (b) results arrive in input order regardless of completion order; (c) limit = 1 is fully sequential; (d) cancelling the calling scope cancels in-flight blocks (inner gates observe cancellation).
- [ ] **Step 2: RED run.**
- [ ] **Step 3: Implement** — `coroutineScope` + `kotlinx.coroutines.sync.Semaphore(limit)` + `withPermit` per `async`; WHY comment on limit choice. `MlKitCategoryClassifier.classify`: label the images map via `mapBounded(images.entries.toList(), maxConcurrentLabels = 4)` (constructor param, default 4 — WHY: mid-range target is ~4 cores; 4 × 256px bitmaps ≈ 1 MB, bounded); per-item failure → that photo stays unlabeled (swallow at item level, rethrow CancellationException); update the labeler lazy-init comment (the single client now sees concurrent `process` calls — ML Kit clients are thread-safe).
- [ ] **Step 4: Full gate** — `./gradlew test`.
- [ ] **Step 5: Commit** — `git add -A android/app/src && git commit -m "Label photos in parallel with a bounded pool"`

---

### Task 3: Whole-stack gate + review

- [ ] **Step 1:** `./gradlew lint test` from `android/` — BUILD SUCCESSFUL.
- [ ] **Step 2:** `git diff --stat ae35684..HEAD -- rust/` empty.
- [ ] **Step 3:** Task review of the two commits (scoped to this plan), then hand the device back to the user for the real benchmark; record numbers in `docs/benchmarks.md` when they arrive.

---

## Self-review notes

- Spec coverage: levers 1+2 (Task 1 — one bounded shared decode), lever 3 (Task 2 — bounded parallel pool), benchmark posture (Task 3, device-gated). The design doc's "share one RGB decode and derive grayscale from it" is implemented literally: one decode, one getPixels, grayscale derived, RGB reused.
- Hash-invariance (Review Focus #1) is preserved by construction: identical decode parameters and identical `grayscaleBytes` input — the derivation is byte-identical to the old `loadGrayscaleThumbnail` path; the only behavioral change is that ML Kit stops paying a second full-res decode.
- Types cross-checked: `RgbThumbnail`, `loadRgbThumbnail`, `classify(images: Map<Long, RgbThumbnail>)`, `mapBounded` — identical across tasks.
