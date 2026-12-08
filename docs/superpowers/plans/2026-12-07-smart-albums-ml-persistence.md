# Smart Albums ML + Persistence Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Classification survives app restarts via a Room cache (scan once, ever), ML Kit image labeling becomes the category source (confidence included), and the home screen gains Food/People/Documents/Pets/Scenery smart albums that open the swipe deck scoped to that category.

**Architecture:** Three layers on top of the shipped Phase 0 flag machinery: a Room `ClassificationCache` seeds the ViewModel's in-memory `signalsCache` at launch and persists chunk-granular results; a `CategoryClassifier` seam (ML Kit impl, fake in tests) feeds categories/confidence into the existing `RustPhotoAnalyzer` pipeline; and the `ReviewScope`/smart-album machinery generalizes from flags to categories. Rust core untouched.

**Tech Stack:** Kotlin, Jetpack Compose (Material 3), Room 2.6.1 + KSP 2.1.0-1.0.29, ML Kit Image Labeling 17.0.9 (on-device via Play Services), JUnit4 + coroutines-test with hand-written fakes.

**Spec:** `docs/superpowers/specs/2026-12-07-smart-albums-phase-1-2-design.md` (parent: `docs/superpowers/specs/2026-12-07-smart-albums-design.md`)

## Global Constraints

- No Rust changes, no FFI changes, no UniFFI regeneration. New Gradle deps allowed exactly: Room (`androidx.room:runtime`, `androidx.room:ktx`, `androidx.room:room-compiler` via KSP `2.1.0-1.0.29`, version `2.6.1`) and ML Kit (`com.google.mlkit:image-labeling:17.0.9`); entries in `android/gradle/libs.versions.toml` (kotlin = 2.1.0, agp = 8.7.3).
- Room stores classification rows only — never photo binaries.
- No photo data leaves the device; ML Kit Image Labeling on-device only.
- Thresholds/label mapping live in ONE config location, each with a `// WHY`; raw scores/confidences never reach the UI.
- `modelVersion` versions OUR mapping config (not Google's model); rows from other versions are invisible on load.
- No "Meme" album in this cut; `Category.MEME` stays in the enum, never wins a label match.
- Performance budget is a target, not a hard ship gate: benchmark on a physical device if one is attached, record the method + numbers in `docs/`; never block the scan on the ML model download.
- MVVM/UDF: ViewModel is the only caller of the analyzer/cache; Compose stays stateless; domain models pure Kotlin (no Android imports).
- Tests: JUnit4 + `kotlinx.coroutines.test`, hand-written fakes, `UnconfinedTestDispatcher`, backtick names — match `ReviewViewModelSmartAlbumsTest.kt` conventions.
- Branch: `feature/smart-albums-ml` created off `feature/smart-albums-phase-0` @ b1227ef. Never push `main`.
- Build env: `JAVA_HOME=/home/maestro05/tools/jdk17`, `ANDROID_HOME=/home/maestro05/Android/Sdk`, Gradle from `android/`. Focused tests: `./gradlew :app:testDebugUnitTest --tests "..."`.
- Commits: small, one logical change, imperative subject.

## Review Focus

1. **Second launch re-scans nothing** (the headline promise) — grant permission twice with a populated cache; analyzer call count stays 0. Test in Task 4.
2. **Photo edited elsewhere** (dateModified/size drift) — the stale row is ignored and the photo re-analyzed; the new row replaces it. Test in Task 4.
3. **Labeler unavailable at scan time** — rows persist unlabeled; a later launch with the labeler available re-analyzes ONLY the unlabeled photos. Test in Task 6.
4. **Restart duplicate counts are recomputed, not verbatim-stale** — the launch seed re-runs gallery-wide `flagDuplicates` over cached hashes and persists the diffs. Test in Task 4.
5. **modelVersion bump invalidates** — rows with an older version are never seeded; the gallery re-analyzes (mapping changes never reuse stale labels). Test in Task 4.
6. **Zero-count category album** — tapping it (or receiving the event anyway) yields an empty, navigable deck. Test in Task 7.

---

### Task 1: Domain groundwork — `Photo.dateModifiedMillis`, `PhotoSignals.confidence`

**Files:**
- Modify: `android/app/src/main/java/com/ilmu/photocleaner/domain/Photo.kt`
- Modify: `android/app/src/main/java/com/ilmu/photocleaner/domain/PhotoSignals.kt`
- Modify: `android/app/src/main/java/com/ilmu/photocleaner/data/MediaStorePhotoRepository.kt` (query `DATE_MODIFIED`)
- Modify: `android/app/src/main/java/com/ilmu/photocleaner/review/ReviewViewModel.kt` (`scoreFor`)
- Modify (mechanical): every `Photo(...)` construction site under `android/app/src/test/` plus any fake repos in main.

**Interfaces:**
- Produces:
  - `Photo(id: Long, uri: String, dateTakenMillis: Long, dateModifiedMillis: Long, displayName: String?, sizeBytes: Long)`
  - `PhotoSignals(..., confidence: Float)` included in `equals`/`hashCode`
  - `ReviewViewModel.scoreFor` passes `signals.confidence` (fallback to the existing 0.5f placeholder value when confidence is 0f — see Step 3)

- [ ] **Step 1: Write the failing tests**

In `PhotoSignalsTest.kt`: two `PhotoSignals` differing only in `confidence` are not equal. New test in `ReviewViewModelSmartAlbumsTest.kt`: a `FakeAnalyzer`-produced signal with `confidence = 0.8f` and one with `confidence = 0f` both leave the deck order identical to today (scoreFor's fallback keeps 0f behaving as the 0.5f placeholder) — assert via existing deck-order assertions, unchanged.

- [ ] **Step 2: Run to verify failure** — `:app:testDebugUnitTest --tests "com.ilmu.photocleaner.domain.PhotoSignalsTest"` (unresolved `confidence`).

- [ ] **Step 3: Implement**

`Photo` gains `dateModifiedMillis: Long` right after `dateTakenMillis` (KDoc: MediaStore DATE_MODIFIED seconds→millis; detects edits from other apps). `PhotoSignals.confidence: Float` with default `0f` (KDoc: 0f = not ML-labeled; heuristic-only signal). `scoreFor` in `ReviewViewModel`: `confidence = if (signals.confidence > 0f) signals.confidence else CONFIDENCE_PLACEHOLDER` — the constant and its TODO comment stay until Task 6 makes real confidences flow (the fallback preserves Phase 0 ordering exactly for unlabeled photos). Update every `Photo(...)` call site mechanically (tests pass `dateModifiedMillis` = any fixed value; the MediaStore repo reads the real column).

- [ ] **Step 4: Full suite green** — `./gradlew test`.

- [ ] **Step 5: Commit** — `git add -A android/app/src && git commit -m "Track photo modification time and signal confidence"` (create branch first: `git checkout -b feature/smart-albums-ml`).

---

### Task 2: Room layer — entity, DAO, database, cache

**Files:**
- Create: `android/app/src/main/java/com/ilmu/photocleaner/data/room/ClassificationEntity.kt`
- Create: `android/app/src/main/java/com/ilmu/photocleaner/data/room/ClassificationDao.kt`
- Create: `android/app/src/main/java/com/ilmu/photocleaner/data/room/ClassificationDatabase.kt`
- Create: `android/app/src/main/java/com/ilmu/photocleaner/data/room/ClassificationCache.kt`
- Create: `android/app/src/main/java/com/ilmu/photocleaner/data/ClassificationModelVersion.kt`
- Modify: `android/app/build.gradle.kts`, `android/gradle/libs.versions.toml`, root + app `build.gradle.kts` plugin blocks (KSP)
- Test: `android/app/src/test/java/com/ilmu/photocleaner/data/room/ClassificationCacheTest.kt`

**Interfaces:**
- Produces (Task 4 consumes):
  - `object ClassificationModelVersion { const val CURRENT = 1 }`
  - `data class CachedClassification(photoId: Long, dateModifiedMillis: Long, sizeBytes: Long, labeled: Boolean, signals: PhotoSignals)` — `signals.category` is `OTHER` when `labeled == false`
  - `interface ClassificationCache { suspend fun load(modelVersion: Int): Map<Long, CachedClassification>; suspend fun store(rows: List<CachedClassification>) }` — store upserts on `(photoId, modelVersion)`
  - `class RoomClassificationCache(context: Context) : ClassificationCache` (real impl; DAO-backed, `Dispatchers.IO`)

- [ ] **Step 1: Write the failing tests** for the pure mapper + a fake-DAO-backed cache round-trip

Test the entity↔domain mapping directly (fake DAO implementing `ClassificationDao`'s surface as an in-memory map — the DAO interface, not the Room-generated impl): store a `CachedClassification` (labeled FOOD, confidence 0.9f, flags, embedding) → load returns an equal one; unlabeled row round-trips `labeled == false`, `category == OTHER`; rows stored under a different `modelVersion` are not returned by `load(CURRENT)`; a re-store with the same photoId+modelVersion replaces the row. Embedding round-trips bit-exact (store as `FloatArray` → `ByteArray` via float bits).

- [ ] **Step 2: Run to verify failure** (unresolved classes).

- [ ] **Step 3: Implement**

Gradle: add `room = "2.6.1"`, `ksp = "2.1.0-1.0.29"`, `mlkitImageLabeling = "17.0.9"` versions (ML Kit dep itself lands in Task 6); `room-runtime`, `room-ktx`, `room-compiler`, `ksp` plugin entries; apply KSP in the app module. Entity: primary key `(photoId, modelVersion)`; columns `photoHash: Long`, `dateModifiedMillis: Long`, `sizeBytes: Long`, `category: String?` (null = unlabeled), `confidence: Float`, `blurry/tooDark/tooBright/duplicate/nearDuplicate: Boolean`, `blurScore: Float`, `lumaMean: Float`, `embedding: ByteArray`. DAO: `@Upsert suspend fun upsertAll(rows: List<ClassificationEntity>)`, `@Query("SELECT * FROM classifications WHERE modelVersion = :v") suspend fun loadAll(v: Int): List<ClassificationEntity>`, `@Query("DELETE FROM classifications WHERE modelVersion != :v") suspend fun purgeOtherVersions(v: Int)`. Database: version 1, `fallbackToDestructiveMigration()` (pre-release posture, noted in KDoc). `RoomClassificationCache` holds the DAO behind the interface; the mapping functions are pure and package-visible for the tests.

- [ ] **Step 4: Full suite green + compile** — `./gradlew test` (Room KSP codegen runs in `compileDebugKotlin`).

- [ ] **Step 5: Commit** — `git add -A android/app/src android/gradle android/build.gradle.kts && git commit -m "Add Room classification cache"`.

---

### Task 3: Classifier seam + label mapping config

**Files:**
- Create: `android/app/src/main/java/com/ilmu/photocleaner/data/mlkit/CategoryClassifier.kt`
- Create: `android/app/src/main/java/com/ilmu/photocleaner/data/mlkit/CategoryMappingConfig.kt`
- Test: `android/app/src/test/java/com/ilmu/photocleaner/data/mlkit/CategoryMappingConfigTest.kt`

**Interfaces:**
- Consumes: `Photo`, `Category`.
- Produces (Tasks 6-7 consume):
  - `data class LabeledCategory(val category: Category, val confidence: Float)`
  - `interface CategoryClassifier { suspend fun classify(photos: List<Photo>): Map<Long, LabeledCategory> }`
  - `object CategoryMappingConfig { const val MODEL_VERSION = 1; const val MIN_CONFIDENCE = 0.7f; fun map(labels: List<Pair<String, Float>>): LabeledCategory? }` — top ML Kit label above threshold wins; null = unlabeled

- [ ] **Step 1: Write the failing tests** — pure `map()` behavior: `("Food", 0.9f)` → FOOD/0.9f; `("Food", 0.9f), ("Person", 0.6f)` → FOOD (top label wins, not first-declared); `("Food", 0.5f)` → null (below MIN_CONFIDENCE); `("Document", 0.85f)` → DOCUMENT; `("Dog", 0.8f)` → PET; `("Sky", 0.8f)` → SCENERY; `("Screenshot", 0.9f)` → null (unmapped label); empty list → null.

- [ ] **Step 2: Run to verify failure.**

- [ ] **Step 3: Implement**

`CategoryMappingConfig` holds the label→`Category` table (map Food→FOOD; Person/People→PEOPLE; Document/TextDocument/Receipt→DOCUMENT; Dog/Cat/Pet/Animal→PET; Plant/Tree/Flower/Sky/Grass/Landmark/Water/Beach/Mountain→SCENERY) with a `// WHY` on the table and on `MIN_CONFIDENCE = 0.7f` (ML Kit confidences on clean thumbnails sit well above this; lower admits noise). `MODEL_VERSION` is the single bump-on-mapping-change constant; `ClassificationModelVersion.CURRENT` (Task 2) delegates to it — ONE location, `ClassificationModelVersion.CURRENT = CategoryMappingConfig.MODEL_VERSION`. `CategoryClassifier` interface + KDoc describing the CLIP swap contract.

- [ ] **Step 4: Full suite green.**

- [ ] **Step 5: Commit** — `git add android/app/src && git commit -m "Add category classifier seam and label mapping"`.

---

### Task 4: ViewModel cache flow — seed, persist, re-flag

**Files:**
- Modify: `android/app/src/main/java/com/ilmu/photocleaner/review/ReviewViewModel.kt`
- Modify: `android/app/src/main/java/com/ilmu/photocleaner/review/ReviewViewModel.kt` factory (wire `RoomClassificationCache`)
- Test: extend `android/app/src/test/java/com/ilmu/photocleaner/review/ReviewViewModelSmartAlbumsTest.kt` (new fake `ClassificationCache` + tests)

**Interfaces:**
- Consumes: `ClassificationCache`, `CachedClassification`, `ClassificationModelVersion.CURRENT`, `Photo.dateModifiedMillis` (Tasks 1-2).
- Produces: `ReviewViewModel(repository, analyzer, engine, cache: ClassificationCache, defaultDispatcher)` — constructor gains the cache param; factory builds the Room impl; all existing test constructors pass a fake.

- [ ] **Step 1: Write the failing tests** (fake cache: in-memory map recording `store()` calls; configurable per-photo rows)

1. `second launch with a populated cache analyzes nothing` — fake cache returns rows for all photos; `PermissionsChanged(true)`; `Restart`; `PermissionsChanged(true)` again → `analyzer.analyzeCalls == 0`, `scanProgress == 100`, smart-album counts seeded from the cache.
2. `a photo edited elsewhere is re-analyzed` — cached row's `dateModifiedMillis`/`sizeBytes` disagree with the repository's `Photo` → only that photo lands in the analyzer's batch.
3. `duplicate counts are recomputed after restart` — cache returns unflagged rows for two photos whose fake `flagDuplicates` marks as duplicates; after grant, the Duplicates count is 2 (seed re-runs `flagDuplicates`) and the corrected rows were `store()`d.
4. `rows with an older modelVersion are never seeded` — `load()` returns rows only for `CURRENT` (fake honors the argument); rows the fake would return for version 0 are invisible → full analyze.
5. `partial scan results are persisted chunk-granular` — gated analyzer emits a partial result → the fake cache received exactly those rows before the gate releases.

- [ ] **Step 2: Run to verify failure** (new tests fail: analyzeCalls > 0, counts not seeded).

- [ ] **Step 3: Implement**

- Constructor param `cache`; factory: `RoomClassificationCache(application)`.
- Seed (in `startGalleryScan`, before computing `todo`, and in `onPermissionsChanged`'s scan start): `val cached = cache.load(ClassificationModelVersion.CURRENT)`; for each gallery photo, seed `signalsCache[photo.id]` only when `cached[photo.id]` exists AND its `dateModifiedMillis == photo.dateModifiedMillis && sizeBytes == photo.sizeBytes`; keep `persistedFlags: HashMap<Long, Flags>` snapshot of what was seeded/stored; after seeding, if the cache is non-empty run `analyzer.flagDuplicates(signalsCache)` once, diff vs `persistedFlags`, update cache + snapshot (cheap: hashes cached, Rust groups).
- Persist: in the scan's `onPartialResults`, album-path `onPartialResults`, and both completion points, `store()` the affected rows (built from the `Photo` list + signals) off the main thread; update `persistedFlags` for stored ids.
- Flag-diff persistence: after each gallery-wide `flagDuplicates` replace, `store()` only ids whose flags differ from `persistedFlags`.
- `Restart`/`onPermissionsChanged` clear `persistedFlags` with `signalsCache`.

- [ ] **Step 4: Full suite green** (existing tests construct the VM with a fake cache — update mechanically).

- [ ] **Step 5: Commit** — `git add -A android/app/src && git commit -m "Seed and persist classification across launches"`.

---

### Task 5: ML Kit classifier + analyzer merge + backfill rule

**Files:**
- Create: `android/app/src/main/java/com/ilmu/photocleaner/data/mlkit/MlKitCategoryClassifier.kt`
- Modify: `android/app/src/main/java/com/ilmu/photocleaner/data/rust/RustPhotoAnalyzer.kt` (+ `PhotoAnalyzer.categorizes`)
- Modify: `android/app/src/main/java/com/ilmu/photocleaner/review/ReviewViewModel.kt` (backfill todo rule)
- Modify: `android/app/src/main/java/com/ilmu/photocleaner/review/ReviewViewModel.kt` factory
- Modify: `android/app/build.gradle.kts` (ML Kit dep)
- Test: extend `android/app/src/test/java/com/ilmu/photocleaner/review/ReviewViewModelSmartAlbumsTest.kt` + new pure-merge test file `android/app/src/test/java/com/ilmu/photocleaner/data/mlkit/SignalMergeTest.kt`

**Interfaces:**
- Consumes: `CategoryClassifier`, `LabeledCategory` (Task 3); `ClassificationCache` seeded rows (Task 4).
- Produces:
  - `class MlKitCategoryClassifier(context: Context) : CategoryClassifier` — device-only (compile gate, no unit test)
  - `PhotoAnalyzer` gains `val categorizes: Boolean` (default false) — true when a labeler is active
  - Pure function `mergeLabels(signals: Map<Long, PhotoSignals>, labels: Map<Long, LabeledCategory>): Map<Long, PhotoSignals>` — copies with category/confidence set
  - `ReviewViewModel` todo rule: `todo = all.filter { it.id !in signalsCache || (analyzer.categorizes && unlabeledIds.contains(it.id)) }` where `unlabeledIds` tracks seeded rows with `labeled == false`

- [ ] **Step 1: Write the failing tests**

`SignalMergeTest`: labeled signal gets FOOD + 0.9f; unlabeled (missing from labels map) stays OTHER/0f; merge never touches flags/hash/embedding. ViewModel test: `a later launch backfills only unlabeled photos when the labeler is active` — fake analyzer with `categorizes = true`, fake cache returns all rows seeded but half unlabeled → analyzer batch contains exactly the unlabeled ids; with `categorizes = false` (pre-ML posture) the batch is empty.

- [ ] **Step 2: Run to verify failure.**

- [ ] **Step 3: Implement**

`MlKitCategoryClassifier`: `ImageLabeling.getClient(...)` per chunk, `InputImage` from photo URI via a small RGB decode (bounded ~256px), labels → `CategoryMappingConfig.map(topLabels)`; labeler-unavailable (Play Services missing) → returns empty map (photos stay unlabeled; never throws into the scan). `RustPhotoAnalyzer` gains a `classifier: CategoryClassifier?` constructor param (default null): after each chunk's Rust results, call `classifier.classify(chunk)` (skip when null), merge via `mergeLabels`, include in `onPartialResults`; `categorizes` = `classifier != null`. ViewModel: maintain `unlabeledIds` from the seed (Task 4's seed records `labeled`); apply the todo rule; `CONFIDENCE_PLACEHOLDER` and its TODO comment are deleted — `scoreFor` uses `signals.confidence` with the 0f→0.5f fallback (now meaning "unlabeled behaves as before"). Factory: `RustPhotoAnalyzer(repository, classifier = MlKitCategoryClassifier(app))`. Add the ML Kit dependency entry to the version catalog + app module.

- [ ] **Step 4: Full suite green** (`./gradlew test` compiles the ML Kit path).

- [ ] **Step 5: Commit** — `git add -A android/app/src android/gradle && git commit -m "Classify categories with ML Kit and backfill unlabeled photos"`.

---

### Task 6: Category smart albums — counts, scope, deck

**Files:**
- Modify: `android/app/src/main/java/com/ilmu/photocleaner/domain/ReviewScope.kt` (`Category` variant)
- Modify: `android/app/src/main/java/com/ilmu/photocleaner/domain/SmartAlbum.kt` (category albums)
- Modify: `android/app/src/main/java/com/ilmu/photocleaner/review/ReviewUiState.kt`
- Modify: `android/app/src/main/java/com/ilmu/photocleaner/review/ReviewViewModel.kt` (counts + `onSelectCategoryScope` + generalize `refreshFlagDeck`)
- Test: extend `ReviewViewModelSmartAlbumsTest.kt`

**Interfaces:**
- Consumes: `Category`, `ReviewScope`, `refreshSmartAlbums`, `onSelectFlagScope` (Phase 0).
- Produces:
  - `ReviewScope.Category(val category: Category) : ReviewScope` (`displayName` = the category's badge label)
  - `ReviewUiState.categorySmartAlbums: List<SmartAlbum>` — five entries (FOOD, PEOPLE, DOCUMENT, PET, SCENERY), enum order, counts from labeled signals only
  - `ReviewViewModel.onSelectCategoryScope(category: Category)` — mirrors `onSelectFlagScope` with predicate `signalsCache[id]?.category == category && confidence > 0f`
  - `refreshSmartDeck()` — `refreshFlagDeck` generalized to a scope predicate (flag OR category); Phase 0 tests keep passing

- [ ] **Step 1: Write the failing tests**

1. `category counts appear from labeled signals only` — analyzer/fake signals with labeled FOOD/PEOPLE rows + unlabeled rows → counts count only labeled; OTHER and MEME never counted.
2. `entering a category scope builds the deck from that category` — deck ids == labeled photos of that category; `reviewScopeName` correct; `NavigateToReview` emitted; scan keeps running (isScanning true with gated fake).
3. `zero-count category scope yields an empty navigable deck` — no error, photos empty, navigation emitted.
4. `category deck appends newly classified photos` — gated scan classifies more FOOD photos mid-session → deck grows append-only, currentIndex preserved.

- [ ] **Step 2: Run to verify failure.**

- [ ] **Step 3: Implement** — mirror the Phase 0 flag-scope structure exactly; generalize `refreshFlagDeck` into `refreshSmartDeck(scope predicate)` (flag path behavior unchanged); `reload()` handles `ReviewScope.Category` like `Flag`; `smartAlbums`/`categorySmartAlbums` both refreshed in `refreshSmartAlbums()`.

- [ ] **Step 4: Full suite green.**

- [ ] **Step 5: Commit** — `git add -A android/app/src && git commit -m "Scope review sessions and smart albums by category"`.

---

### Task 7: Home UI — category rows

**Files:**
- Modify: `android/app/src/main/java/com/ilmu/photocleaner/ui/home/HomeScreen.kt`

**Interfaces:**
- Consumes: `ReviewUiState.categorySmartAlbums`, `ReviewEvent.SelectScope(ReviewScope.Category(category))`.
- Produces: `SmartAlbumsCard` renders category rows (Icons: FOOD→`Icons.Filled.Restaurant`, PEOPLE→`Icons.Filled.People`, DOCUMENT→`Icons.Filled.Description`, PET→`Icons.Filled.Pets`, SCENERY→`Icons.Filled.Landscape`), zero-count disabled; `ComingSoonCard` removed (its copy promised ML "later" — it's here now).

No unit tests (repo has no Compose UI tests); lint + compile is the gate.

- [ ] **Step 1: Implement** — category rows after the flag rows in the same card (or a second card "What's in your photos" — implementer's layout call within the existing card pattern); wire clicks to `SelectScope(ReviewScope.Category(it))`; delete `ComingSoonCard` and its call site.
- [ ] **Step 2: Verify** — `./gradlew :app:lintDebug` + `./gradlew test`.
- [ ] **Step 3: Commit** — `git add -A android/app/src && git commit -m "Show category smart albums on the home screen"`.

---

### Task 8: Whole-branch verification

- [ ] **Step 1:** `./gradlew lint test` from `android/` — BUILD SUCCESSFUL.
- [ ] **Step 2:** `git diff --stat feature/smart-albums-phase-0..HEAD -- rust/` empty (Rust untouched).
- [ ] **Step 3:** If a physical device is attached: install the debug APK, run a first scan, force-stop, relaunch — verify the scan bar completes instantly (cache hit) and Food/People/etc. counts appear immediately; record the 60 s-budget benchmark method + wall-clock numbers in `docs/benchmarks.md` (target, not gate). If no device, note that in the final report.
- [ ] **Step 4:** Final whole-branch review per the SDD process.

---

## Self-review notes

- Spec coverage: Room persistence (Tasks 2, 4), ML Kit categories + confidence + seam (Tasks 3, 5), category albums + deck scoping (Tasks 6, 7), modelVersion policy (Tasks 2-4), backfill-on-unlabeled (Task 5), benchmark (Task 8). Deferred by design: CLIP, memes, natural-language search, protected photos.
- Plan rulings recorded: entity `category: String?` (null = unlabeled) with a separate `confidence` column per the approved doc; unlabeled seeding is unconditional but backfill re-analysis only happens when `analyzer.categorizes` is true (keeps Task 4's "scan once" working pre-ML and makes degradation recoverable after Task 5); `PhotoSignals.confidence == 0f` means unlabeled in memory.
- Types cross-checked: `CachedClassification`, `ClassificationCache`, `CategoryClassifier`, `LabeledCategory`, `CategoryMappingConfig.map`, `mergeLabels`, `categorizes`, `ReviewScope.Category`, `categorySmartAlbums`, `onSelectCategoryScope`, `refreshSmartDeck` — identical across tasks.
