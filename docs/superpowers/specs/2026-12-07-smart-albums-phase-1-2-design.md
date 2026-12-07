# Design: Smart Albums — ML Categories + Room Persistence (Phases 1+2)

Date: 2026-12-07
Status: draft — awaiting product-owner approval
Parent spec: `docs/superpowers/specs/2026-12-07-smart-albums-design.md` (this doc
details its Phase 1 and Phase 2; Phase 0 shipped on branch
`feature/smart-albums-phase-0`)

## Intent and why

Phase 0 shipped flag-based smart albums (Duplicates, Blurry, …) driven by the
Rust core. Two costs remain:

1. **Every launch re-analyzes everything.** Classification lives only in the
   ViewModel's in-memory `signalsCache`; a restart or permission flip clears
   it. With pure Rust hashing that was cheap. With ML inference per photo it
   is not — the product owner has ruled out full re-scans on every launch,
   full stop.
2. **No content categories.** The home screen cannot show `Food ×120`,
   `People ×540`, `Documents ×23` — the surface that competes with the stock
   gallery. Rust currently hardcodes `Category::Other`
   (`rust/photocleaner-core/src/ffi.rs:106`); categories need a real
   classifier.

This project delivers both, in that order: **Room persistence first (scan
once, ever), then ML Kit image labeling as the category source, then
category smart albums on the home screen opening the swipe deck.**

## Goals

- Classification survives app restarts: rows in Room keyed by
  `(photoId, photoHash, modelVersion)`; app start seeds the in-memory cache
  from Room and only new/changed photos get analyzed.
- On-device ML categorization via ML Kit Image Labeling: Food, People,
  Documents, Pets, Scenery albums with counts, opening the existing review
  deck scoped to that category.
- The classifier sits behind the existing `PhotoAnalyzer` seam so the future
  CLIP swap (parent spec Phase 3) is a drop-in.
- Confidence values replace the `CONFIDENCE_PLACEHOLDER` in
  `ReviewViewModel.scoreFor`, feeding the real Rust `score_photo` ranking.

## Non-goals / anti-goals

- No CLIP, no text embeddings, no natural-language search (parent Phase 3).
- No "Meme" smart album in this cut — ML Kit has no meme label and we will
  not fake one with a heuristic. `Category.MEME` stays in the enum (both
  sides of the FFI) for the CLIP phase; it simply never wins a label match.
- No cloud anything: ML Kit Image Labeling runs fully on-device; no photo
  data leaves the device (hard privacy rule, unchanged).
- No changes to the Rust core beyond what already exists — Rust stays
  hashing/flags/scoring/rerank. ML inference is Kotlin (AGENTS.md).
- No protected-photos feature (still unbuilt, separate effort).

## Constraints

- Performance budget (AGENTS.md): full scan of 5,000 photos in ≤ 60 s on a
  mid-range Android 12 phone. ML Kit labeling per photo must be benchmarked
  early on a real device with a ~5,000-photo fixture; recorded in `docs/`.
  Thumbnails only (label at ~256px, the same edge the grayscale decode
  uses) to keep per-photo cost in the tens of milliseconds.
- Thresholds (label confidence → category) live in ONE config location,
  each with a `// WHY` comment. Raw scores/confidences never reach the UI.
- Room stores classification rows only — never photo binaries (AGENTS.md).
- Android 14+ partial photo access must keep working (scan + cache flows
  operate on whatever MediaStore returns).
- MVVM/UDF: ViewModel remains the only caller of `RustEngine`/`Core` and
  now also of the classifier; Compose stays stateless.

## Approaches considered

### A: ML Kit Image Labeling (chosen — same call as the parent spec)

On-device labels + confidence (`Food`, `Person`, `Document`, `Pet`, `Plant`,
`Sky`, …) mapped onto our `Category` enum.

- **Pros:** days of work; model resolves via Google Play Services (no APK
  bloat) or bundles (~10 MB); battle-tested; matches the parent spec's
  "A first, then B".
- **Cons:** fixed vocabulary (no meme label, no text search); Google
  dependency; needs a color bitmap input (the current pipeline decodes
  grayscale for Rust, so ML adds its own decode pass).

### B: Quantized CLIP via ONNX Runtime (parent Phase 3)

- **Pros:** categories AND natural-language search from one model.
- **Cons:** ~50-80 MB model, threshold tuning, the 60 s budget at risk,
  weeks of work. Ruled out for this cut by the parent spec's sequencing.

### Model delivery (my call, within A)

Use ML Kit via Google Play Services (default on-demand resolution): zero
APK bloat, automatic updates. If Play Services is unavailable or slow to
resolve, the classifier degrades gracefully — flags/hashes still work,
category stays `OTHER`, and the category albums simply show no counts
(a scan still completes). We do not bundle the model in v1.

### Where ML runs in the pipeline (my call)

`RustPhotoAnalyzer.analyze()` keeps owning the chunk loop. Per chunk it
already decodes grayscale thumbnails for Rust; ML Kit labels the SAME
photos from a small RGB decode (ML Kit needs color; `InputImage` from the
photo URI sized to ~256px). Both run per chunk on `Dispatchers.Default`
(ML) / existing flow (Rust), results merged into `PhotoSignals` before
`onPartialResults` fires — so the cache write path (Room) and the deck
growth logic from Phase 0 see one combined signal per photo, unchanged.

## The design

### 1. Room persistence (parent Phase 1)

New `data/room/` package:

- `ClassificationEntity` — primary key `(photoId, modelVersion)`; columns:
  `photoHash: Long`, `dateModifiedMillis: Long`, `sizeBytes: Long`,
  `category: String?` (null = not yet labeled by ML), `confidence: Float`,
  `blurry/tooDark/tooBright/duplicate/nearDuplicate: Boolean`,
  `blurScore: Float`, `lumaMean: Float`,
  `embedding: ByteArray` (BLOB; 64-dim dHash embedding today, 512-dim CLIP
  later — same column). `Photo` already carries `sizeBytes`; it gains
  `dateModifiedMillis` (MediaStore `DATE_MODIFIED`) so changed photos are
  detectable at seed time without re-hashing.
- `ClassificationDao` — `upsertAll(rows)` (chunk-granular, called from the
  analyzer's `onPartialResults` path on `Dispatchers.IO`),
  `loadAll(): List<ClassificationEntity>`, and
  `purgeNotIn(modelVersion)`/`clear()` for maintenance.
- `ClassificationDatabase` + a small `ClassificationCache` repository
  wrapping DAO → domain mapping (`PhotoSignals`).

Flow changes in `ReviewViewModel`:

- On permission grant (before starting the gallery scan): load all rows
  with the current `modelVersion` **whose `dateModifiedMillis` and
  `sizeBytes` match the MediaStore row** — those seed `signalsCache`;
  photos whose stored row drifted (edited elsewhere) or that have no row
  are uncached and get analyzed. The existing
  `todo = all.filter { it.id !in signalsCache }` then naturally skips
  everything cached — **scan once, ever**.
- Every `signalsCache` growth path that already exists (scan partials,
  scan completion, album analysis) additionally persists the new/changed
  rows via the cache repository. Chunk-granular: a cancelled scan never
  loses what it analyzed (matches the existing in-session guarantee).
- Duplicate flags are a gallery-wide relation: a new chunk can flip
  `duplicate=true` on a photo persisted 40 chunks ago. After each
  gallery-wide `flagDuplicates` pass, diff each entry's flags against an
  in-memory snapshot of what was persisted and upsert only the changed
  rows. And after seeding from Room on launch, re-run `flagDuplicates`
  once over the loaded cache (cheap: hashes are cached, Rust does the
  grouping) and persist the diffs — so post-restart duplicate counts are
  correct, not verbatim-stale.
- `modelVersion` is a single constant next to the classifier config;
  it versions **our label mapping/thresholds** (Google's Play Services
  model updates itself silently; we accept marginal label drift rather
  than invalidate the cache). Bumping it makes old rows invisible on
  load (and purgeable) — a mapping change never silently reuses stale
  labels (parent spec requirement).
- Photos scanned while the ML labeler was unavailable persist with
  `category = null` (labeled marker). On a later launch they are part of
  `todo` again and get re-analyzed — a bounded backfill of only the
  unlabeled photos, never a full gallery re-scan.
- Rows for photos deleted from the gallery are harmless (load intersects
  with what the scan queries) and get purged opportunistically.

### 2. ML Kit categories (parent Phase 2)

New `data/mlkit/` package:

- `CategoryClassifier` interface (the seam the CLIP swap replaces):
  `suspend fun classify(photos: List<Photo>): Map<Long, LabeledCategory>`
  where `LabeledCategory(category: Category, confidence: Float)`.
- `MlKitCategoryClassifier` — ML Kit `ImageLabeling` client over small RGB
  decodes, labeled off the main thread, per-chunk. First-run policy: the
  scan NEVER blocks on the Play Services model download — Rust hashing
  proceeds immediately; photos analyzed before the labeler resolves
  persist with `category = null` and are backfilled on a later launch.
  `PhotoSignals` gains a `confidence: Float` field (persisted, replacing
  the `CONFIDENCE_PLACEHOLDER` in `ReviewViewModel.scoreFor`) so deck
  ordering is identical on the first session and every cached one.
- `CategoryMappingConfig` — the ONE threshold/config location: the
  label→`Category` table (e.g. `Food`→FOOD, `Person`→PEOPLE,
  `Document`/`TextDocument`→DOCUMENT, `Dog`/`Cat`/`Pet`→PET,
  `Plant`/`Tree`/`Sky`/`Landmark`/…→SCENERY, everything else→OTHER) and the
  per-entry minimum confidence, each line with a `// WHY`. Top label wins;
  below threshold → OTHER.
- `RustPhotoAnalyzer` takes a `CategoryClassifier` (default: the ML Kit
  one; tests inject a fake) and merges its results into the signals it
  already produces; `confidence` replaces
  `ReviewViewModel.CONFIDENCE_PLACEHOLDER` in `scoreFor` (the placeholder
  and its TODO comment go away).

### 3. Category smart albums (UI + deck)

- Domain: `ReviewScope.Category(category: Category)` (the scope enum from
  Phase 0 grows its fourth variant — this is exactly what it was built
  for); `CategorySmartAlbum(category: Category, photoCount: Int)` or
  `SmartAlbum` generalized, whichever fits the existing shape cleanly.
- `ReviewUiState.categorySmartAlbums` computed in `refreshSmartAlbums()`
  from `signalsCache` (same choke point as the flag counts).
- Home: the Phase 0 `SmartAlbumsCard` grows the category rows (Food,
  People, Documents, Pets, Scenery — five, not six: memes deferred);
  the `ComingSoonCard` shrinks to a one-line "type to search arrives with
  the ML update" hint or is removed.
- Deck: `onSelectCategoryScope` mirrors `onSelectFlagScope` (gallery
  photos filtered by `signalsCache[id]?.category == category`; the scan
  keeps running; `refreshFlagDeck` generalizes to append newly classified
  matches — same append-only machinery).

## Delivery order (each step shippable, on top of `feature/smart-albums-phase-0`)

1. **Room cache** with today's heuristic signals — kills the per-launch
   rescan immediately, user-visible win on its own.
2. **ML Kit classifier wiring** — categories become real in
   `PhotoSignals`; confidence feeds scoring. No UI change yet (badges on
   review cards start showing real categories).
3. **Category smart albums** — home rows + deck scoping + live counts.

## What each step buys the user

| Step | User-visible |
|---|---|
| Room cache | Scan happens once, ever; app start is instant |
| ML Kit wiring | Review-card badges say "Food"/"Document" for real |
| Category albums | "Food ×120 / People ×540" cards; clear a category in seconds |

## Left to the builder

- Exact Room schema/DAO details and migration posture (v1 destroy-and-
  rebuild is acceptable pre-release).
- Completeness of the label→Category table (ML Kit returns ~400+ labels;
  map the plausible winners, default the rest to OTHER).
- The on-device benchmark method + fixture for the 60 s budget, recorded
  in `docs/` per AGENTS.md.
- How `refreshFlagDeck` generalizes (rename to `refreshSmartDeck` with a
  predicate per scope) without breaking the Phase 0 tests.

## Risks

- **Per-photo ML cost** could threaten the 60 s budget at 5k photos —
  benchmark in step 2 before building step 3 UI; if over budget, batch
  tuning or smaller input images.
- **Play Services unavailable** (no Google services device): category
  albums show zero counts, everything else works — graceful, tested via
  the fake.
- **First-run double decode** (grayscale for Rust + RGB for ML) — bounded
  by thumbnail size; if the benchmark says so, share one RGB decode and
  derive grayscale from it (builder's call).
