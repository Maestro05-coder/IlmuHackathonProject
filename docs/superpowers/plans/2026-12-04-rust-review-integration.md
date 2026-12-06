# Rust Review-Deck Integration Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Wire the bundled Rust core (`RustCore.core`) into the review flow so photos are hash/classified/flagged on session start, the deck is ordered junk-first, duplicates are flagged, swipe badges show why, and each swipe reranks the remaining deck.

**Architecture:** A new `data/rust/RustPhotoAnalyzer` owns the analyze pipeline (decode thumbnail on IO → grayscale bytes → `analyze_batch` on Default → duplicate grouping → results cached per session). The ViewModel consumes it via a `PhotoAnalyzer` interface, enriches `ReviewUiState` with per-photo signals, and calls `rerankDeck` after every swipe. UI renders badges only.

**Tech Stack:** Kotlin coroutines (existing), UniFFI/JNA bridge (existing), `androidx.exifinterface` (new, for the camera-EXIF bool), Jetpack Compose (existing). No Room in this phase — an in-memory session cache; Room persistence is a follow-up.

**Spec:** AGENTS.md (architecture rules, protected-photo contract, 60s/5k budget), docs/rust-core-roadmap.md Phase 6 "Kotlin side: thin `data/rust/` wrapper".

## Global Constraints

- UI layer stateless, no business logic; heavy work never in composition (AGENTS.md).
- ML/analysis on `Dispatchers.Default`; MediaStore/file decode on `Dispatchers.IO`.
- Protected photos never enter scoring/rerank (Rust contract) — upstream filter here.
- Raw scores never reach the UI; only `Category`/`Flags`/badges do.
- A swipe never deletes; deletion still goes through the existing Apply flow.
- `./gradlew lint test` must pass before every push; push branch is `rust-additions`, never main.
- Every task TDD: JVM unit tests where possible; the thumbnail loader is the only Android-dependent unit and stays thin.

## Review Focus

- **Large galleries:** analyzing 5,000 photos must not freeze the UI or OOM — chunked decode + progress state; test: analyzer processes in ≤100-photo batches and reports progress (Task 3).
- **Decode failures:** deleted/corrupt photo mid-session must yield a `Category.Other`, zero flags, hash 0 — never a crash; test: loader returns null → fallback analysis (Task 3).
- **EXIF orientation:** rotated JPEGs must hash on upright pixels; loader applies `exifOrientation` before grayscale (Task 2, pinned by loader unit test).
- **Rerank stability:** rerank with no labels must not reshuffle the deck mid-session (Rust guarantees stable sort; test pins ViewModel behavior, Task 5).
- **Undo + rerank interaction:** undoing a swipe must restore the deck order from before that swipe's rerank; test: order snapshot stack (Task 5).

---

### Task 1: Domain models mirroring Rust `Category`/`Flags`

**Files:**
- Create: `android/app/src/main/java/com/ilmu/photocleaner/domain/PhotoSignals.kt`
- Test: `android/app/src/test/java/com/ilmu/photocleaner/domain/PhotoSignalsTest.kt`

**Interfaces:**
- Consumes: nothing.
- Produces: `enum class Category { PEOPLE, FOOD, SCREENSHOT, MEME, DOCUMENT, PET, SCENERY, OTHER }`; `data class Flags(val blurry: Boolean, val tooDark: Boolean, val tooBright: Boolean, val duplicate: Boolean, val nearDuplicate: Boolean)`; `data class PhotoSignals(val photoId: Long, val hash: Long, val category: Category, val flags: Flags, val blurScore: Float, val lumaMean: Float, val embedding: FloatArray)`.

- [ ] **Step 1: Write the failing test** — `PhotoSignalsTest`: (a) a `PhotoSignals` with `category = SCREENSHOT` and `flags.duplicate = true` formats its badge list to `["Screenshot", "Duplicate"]` via a `badges(): List<String>` helper (sorted by severity: Duplicate, Near-duplicate, Blurry, Too dark, Too bright); (b) `badges()` on clean signals returns empty list.
- [ ] **Step 2: Run** `./gradlew :app:testDebugUnitTest --tests "*PhotoSignalsTest*"` — Expected: FAIL (unresolved reference).
- [ ] **Step 3: Implement** the three types + `badges()` in `PhotoSignals.kt`. Pure Kotlin, no Android imports.
- [ ] **Step 4: Run** again — Expected: PASS.
- [ ] **Step 5: Commit** `Add PhotoSignals domain models mirroring Rust Category/Flags`.

### Task 2: Sampled upright-grayscale thumbnail loader

**Files:**
- Modify: `android/app/src/main/java/com/ilmu/photocleaner/data/MediaStorePhotoRepository.kt` (add method) and `data/PhotoRepository.kt` (interface method)
- Test: `android/app/src/test/java/com/ilmu/photocleaner/data/ThumbnailDecodeTest.kt` (pure-logic part only)

**Interfaces:**
- Consumes: `Photo.uri: String`.
- Produces: `suspend fun loadGrayscaleThumbnail(photo: Photo, maxEdgePx: Int = 256): ByteArray?` on `PhotoRepository` — row-major u8, upright (EXIF orientation applied), `null` on decode failure. Also `suspend fun hasCameraExif(photo: Photo): Boolean` using `androidx.exifinterface`.

- [ ] **Step 1: Write the failing test** for the pure helper `grayscaleBytes(bitmapWidth, bitmapHeight, argbRowStride, pixels: IntArray): ByteArray` (extract to a top-level function in `data/Grayscale.kt`): a 2×2 bitmap with pixels `[0xFFFFFFFF, 0xFF000000, 0xFF808080, 0xFF000000]` → `[255, 0, 128, 0]` (luma = (r+g+b)/3 of the red channel trick — use standard `0.299r+0.587g+0.114b`, assert all four exact for gray inputs).
- [ ] **Step 2: Run** — Expected: FAIL.
- [ ] **Step 3: Implement** `Grayscale.kt` + repository methods (`BitmapFactory` bounds → sample so longest edge ≤ maxEdge → decode → apply `ExifInterface` rotation via `Matrix` → convert). Both suspend, wrap in `withContext(Dispatchers.IO)`. Add `androidx.exifinterface:exifinterface:1.3.7` to `android/app/build.gradle.kts`.
- [ ] **Step 4: Run** — Expected: PASS (Android-dependent paths compile; logic path tested).
- [ ] **Step 5: Commit** `Add upright grayscale thumbnail loading with camera EXIF detection`.

### Task 3: RustPhotoAnalyzer — the analyze pipeline

**Files:**
- Create: `android/app/src/main/java/com/ilmu/photocleaner/data/rust/PhotoAnalyzer.kt` (interface) and `data/rust/RustPhotoAnalyzer.kt`
- Test: `android/app/src/test/java/com/ilmu/photocleaner/data/rust/FakePhotoAnalyzerTest.kt` and pipeline test with a fake `RustCore` seam

**Interfaces:**
- Consumes: `PhotoRepository.loadGrayscaleThumbnail`, `hasCameraExif`; `uniffi.photocleaner.Core.analyzeBatch(images, metas)`.
- Produces:
  ```kotlin
  interface PhotoAnalyzer {
      /** Analyzes [photos], emitting progress after every chunk. */
      suspend fun analyze(
          photos: List<Photo>,
          onProgress: suspend (analyzed: Int, total: Int) -> Unit,
      ): Map<Long, PhotoSignals>
      /** Duplicate/near-duplicate flags from dHashes; mutates flags in the returned map. */
      suspend fun flagDuplicates(signals: Map<Long, PhotoSignals>): Map<Long, PhotoSignals>
      /** 64-dim ±1 pseudo-embedding from the dHash bits (CLIP replacement until ML lands). */
      fun hashEmbedding(hash: Long): FloatArray
  }
  ```

- [ ] **Step 1: Write the failing test** with a fake `Core` (interface seam `CoreProvider: () -> Core` so JVM tests inject a stub): (a) `analyze` on 250 photos calls `onProgress` with strictly increasing counts ending at `(250, 250)`; (b) a photo whose loader returns `null` (decode failure) maps to `PhotoSignals(hash = 0, category = OTHER, flags = all-false, embedding = hashEmbedding(0))`; (c) `flagDuplicates` on two identical hashes and one distinct sets `duplicate = true` on exactly the pair; (d) `hashEmbedding(0b11)` = `[1f, 1f, -1f, …]` (bit set → 1f, clear → -1f, length 64).
- [ ] **Step 2: Run** — Expected: FAIL.
- [ ] **Step 3: Implement.** Chunk size 100. Per chunk: `withContext(Dispatchers.IO)` to build `FfiGrayImage`/`FfiPhotoMeta`, then `withContext(Dispatchers.Default)` to call `analyzeBatch`. `flagDuplicates` calls `Core.findDuplicates` and maps groups (size > 1, `exact`) onto flags. Keep `RustCore.core` access behind the `CoreProvider` seam.
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `Add RustPhotoAnalyzer pipeline with progress and duplicate flagging`.

### Task 4: Analyze on album selection + signals in UiState

**Files:**
- Modify: `review/ReviewViewModel.kt` (constructor takes `PhotoAnalyzer`; `onSelectAlbum` runs the pipeline), `review/ReviewUiState.kt`
- Test: `android/app/src/test/java/com/ilmu/photocleaner/review/ReviewViewModelAnalysisTest.kt` (extends the existing `ReviewViewModelTest` fixtures with a fake analyzer)

**Interfaces:**
- Consumes: Task 3 `PhotoAnalyzer.analyze` / `flagDuplicates`; Task 1 `PhotoSignals`.
- Produces: `ReviewUiState.signals: Map<Long, PhotoSignals>`, `ReviewUiState.isAnalyzing: Boolean`, `ReviewUiState.analysisProgress: Int` (0–100). Analysis runs after photos load, before `NavigateToReview` is emitted — the user waits once, sees progress, then reviews the fully classified deck.

- [ ] **Step 1: Write the failing test** (fake analyzer returns instantly): (a) after `SelectAlbum` completes, `signals` is non-empty and `isAnalyzing == false`; (b) during analysis `isAnalyzing == true` then flips false (capture intermediate `uiState` values via a collector); (c) analyzer error (throws) → `error` set, deck still navigable with empty `signals`.
- [ ] **Step 2: Run** — Expected: FAIL.
- [ ] **Step 3: Implement** in `onSelectAlbum`/`reload`: `isAnalyzing = true` → `analyze(...)` → `flagDuplicates(...)` → `_uiState.update { copy(signals = …, isAnalyzing = false) }` → emit `NavigateToReview`. Errors are caught, never crash the session.
- [ ] **Step 4: Run** `./gradlew :app:testDebugUnitTest --tests "*ReviewViewModel*"` — Expected: PASS (old tests updated to pass the fake analyzer).
- [ ] **Step 5: Commit** `Classify photos via Rust analyzer when a review session starts`.

### Task 5: Junk-first deck order + rerank on every swipe

**Files:**
- Modify: `review/ReviewViewModel.kt` (order deck after analysis; rerank after swipe/undo), `review/ReviewUiState.kt` (nothing new)
- Test: `android/app/src/test/java/com/ilmu/photocleaner/review/ReviewViewModelDeckOrderTest.kt`

**Interfaces:**
- Consumes: `Core.scorePhoto(category, confidence, flags)` (confidence: use 0.5 constant — no CLIP yet), `Core.rerankDeck(photoIds, embeddings, kept, deleted)` with `hashEmbedding` vectors from Task 3.
- Produces: deck order (the `photos` list order in UiState) is junk-first after analysis, and re-ordered after each swipe. Undo restores the exact pre-swipe order.

- [ ] **Step 1: Write the failing tests** (fake `Core` via a new `RustEngine` seam interface in `data/rust/RustEngine.kt` wrapping `RustCore`): (a) 3 photos — screenshot w/ blurry flag, scenery, food — deck order after analysis is `[screenshot, food, scenery]` (scores come from the fake, deterministic); (b) after swiping LEFT on photo X, the fake engine received `deleted` containing X's embedding and the deck re-ordered per the fake's returned list; (c) undo after that swipe restores the pre-swipe order exactly (snapshot stack `List<List<Photo>>` bounded to `swipeHistory` length); (d) empty label lists are still passed — rerank result must equal identity, deck unchanged.
- [ ] **Step 2: Run** — Expected: FAIL.
- [ ] **Step 3: Implement.** After analysis: score all photos via `scorePhoto`, sort descending (stable). In `onSwipe`: append current order snapshot + call `rerankDeck(remaining ids, embeddings, keptEmbeddings, deletedEmbeddings)` and re-order remaining deck. In `undoLastSwipe`: pop snapshot. All on `Dispatchers.Default` inside `viewModelScope.launch`.
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `Order the review deck junk-first and rerank it from swipe labels`.

### Task 6: Swipe-card badges + analyzing progress UI

**Files:**
- Modify: `ui/review/SwipeCard.kt` (badges row), `ui/review/ReviewScreen.kt` (analyzing overlay), `ui/home/HomeScreen.kt` (progress text on the analyzing card, optional)
- Test: `android/app/src/test/java/com/ilmu/photocleaner/review/BadgesFormatTest.kt` is already covered by Task 1 — Compose rendering itself is not unit-tested; verification is a build + manual smoke.

**Interfaces:**
- Consumes: `ReviewUiState.currentPhoto` + `signals[currentPhoto.id]` (badges via Task 1 `badges()`), `isAnalyzing`/`analysisProgress`.
- Produces: visual-only changes; no new state.

- [ ] **Step 1: Implement** — Badge chips (`AssistChip`-style small `Surface` + `Text`) top-start of the card, capped at 3, from `signals[photo.id].badges()`. While `isAnalyzing`, `ReviewScreen` shows a `CircularProgressIndicator` + "Classifying photos… N%" overlay instead of the deck.
- [ ] **Step 2: Run** `./gradlew :app:assembleDebug` — Expected: BUILD SUCCESSFUL.
- [ ] **Step 3: Commit** `Show classification badges and analysis progress in the review UI`.

### Task 7: Full-suite verification, APK, push

- [ ] **Step 1:** `./gradlew :app:lint :app:testDebugUnitTest` — Expected: all green.
- [ ] **Step 2:** `bash scripts/build-rust-android.sh && ./gradlew :app:assembleDebug` — Expected: BUILD SUCCESSFUL; `unzip -l app-debug.apk | grep libphotocleaner` shows all 3 ABIs.
- [ ] **Step 3:** Commit (if anything is uncommitted), push to `rust-additions`:
  `git push origin rust/core-phases:rust-additions`

## Follow-ups (explicitly out of scope here)

- Room classification cache keyed by `(photoId, photoHash, modelVersion)` (AGENTS.md requirement; in-memory session cache only for now).
- CLIP embeddings replacing the ±1 hash pseudo-embedding, and real classifier confidence replacing the 0.5 constant.
- Protected-photo marking UI feeding the upstream filter (Rust never sees them; until the UI exists, nothing marks photos protected).
