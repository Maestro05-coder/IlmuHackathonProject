# Smart Albums Phase 0 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Ship flag-based smart albums (Duplicates, Near-duplicates, Blurry, Too dark, Too bright) on the home screen with live counts from the existing whole-gallery background scan, where tapping one opens the existing swipe-review deck scoped to photos carrying that flag.

**Architecture:** No new screens and no new scanning — the existing `ReviewViewModel` gallery scan (`signalsCache`) already classifies everything; we surface per-flag counts into `ReviewUiState`, and generalize the review session's album selector into a `ReviewScope` (gallery / album / flag) so a flag predicate can drive the same deck, swipe, undo, and Apply flow. All work is Kotlin; Rust is untouched.

**Tech Stack:** Kotlin, Jetpack Compose (Material 3, material-icons-extended), kotlinx-coroutines-test + JUnit4 hand-written fakes (no Turbine/MockK in this repo).

**Spec:** `docs/superpowers/specs/2026-12-07-smart-albums-design.md` — Phase 0 (lines 87–92) plus the two "left to the builder" items it delegates: scan trigger (already resolved — permission grant starts the scan in `onPermissionsChanged`) and the scope enum (Task 2 below).

## Global Constraints

- No Rust changes, no FFI changes, no UniFFI regeneration, no new Gradle dependencies.
- No photo data leaves the device; no analytics.
- No screenshot smart album (removed by design Dec 2026).
- MVVM/UDF: composables stay stateless; only the ViewModel touches `RustEngine`/`Core`.
- Room persistence is Phase 1 — do not add any disk cache.
- Tests: JUnit4 + `kotlinx.coroutines.test`, hand-written fakes, `UnconfinedTestDispatcher`, backtick test names — match `ReviewViewModelAnalysisTest.kt` conventions.
- Branch: `feature/smart-albums-phase-0` created off `rust/core-phases`. Never push `main`.
- Build env: `JAVA_HOME=/home/maestro05/tools/jdk17`, `ANDROID_HOME=/home/maestro05/Android/Sdk`, run Gradle from `android/`.
- Commits: small, one logical change, imperative subject.
- Performance budget (context only — no model change this phase, no benchmark run required): 5,000 photos classified ≤ 60 s.

## Review Focus

Five input classes the spec implies but the happy-path tests don't exercise; each is pinned to the task that owns the code:

1. **Smart album tapped with zero matches** (scan not finished, or no photo carries the flag) → the row is disabled in UI, and if a `SelectScope(Flag)` event arrives anyway the deck is empty but navigable, never a crash. Test in Task 4.
2. **Scan still running when the flag deck opens** → the scan must NOT pause (album entry pauses it today; flag scope must not), and newly flagged photos join the deck. Tests in Tasks 4 and 5.
3. **Duplicate flags mid-scan** → duplicate/near-duplicate flags only become gallery-correct via whole-cache `flagDuplicates`; incremental flagging during the scan must be monotonic and the final pass stays authoritative. Test in Task 3.
4. **Restart / permission revoke mid-session** → counts, scope, and the flag-deck source list reset; nothing from the old session leaks. Tests in Tasks 3 and 4.
5. **Switching scopes while an album analysis is in flight** → `sessionGeneration` must suppress the stale write (a slow album analysis can never overwrite a newer flag session). Test in Task 4.

---

### Task 1: Domain models — `SmartAlbumFlag`, `SmartAlbum`, `ReviewScope`

**Files:**
- Create: `android/app/src/main/java/com/ilmu/photocleaner/domain/SmartAlbum.kt`
- Create: `android/app/src/main/java/com/ilmu/photocleaner/domain/ReviewScope.kt`
- Test: `android/app/src/test/java/com/ilmu/photocleaner/domain/SmartAlbumTest.kt`

**Interfaces:**
- Consumes: existing `Flags` and `Album` in `com.ilmu.photocleaner.domain`.
- Produces (later tasks rely on these exact names):
  - `enum class SmartAlbumFlag(val label: String)` with exactly `DUPLICATE("Duplicates")`, `NEAR_DUPLICATE("Near-duplicates")`, `BLURRY("Blurry")`, `TOO_DARK("Too dark")`, `TOO_BRIGHT("Too bright")`
  - `data class SmartAlbum(val flag: SmartAlbumFlag, val photoCount: Int)`
  - `fun Flags.has(flag: SmartAlbumFlag): Boolean`
  - `sealed interface ReviewScope { val displayName: String }` with `data object Gallery`, `data class Album(val album: domain.Album)`, `data class Flag(val flag: SmartAlbumFlag)`

- [ ] **Step 1: Create branch**

```bash
git checkout -b feature/smart-albums-phase-0
```

- [ ] **Step 2: Write the failing tests** in `domain/SmartAlbumTest.kt`

```kotlin
package com.ilmu.photocleaner.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartAlbumTest {

    @Test
    fun `Flags maps every smart album flag to its boolean`() {
        val all = Flags(blurry = true, tooDark = true, tooBright = true, duplicate = true, nearDuplicate = true)
        SmartAlbumFlag.entries.forEach { flag -> assertTrue(all.has(flag)) }
        val none = Flags()
        SmartAlbumFlag.entries.forEach { flag -> assertFalse(none.has(flag)) }
    }

    @Test
    fun `smart album flag labels are the user-facing names`() {
        assertEquals("Duplicates", SmartAlbumFlag.DUPLICATE.label)
        assertEquals("Near-duplicates", SmartAlbumFlag.NEAR_DUPLICATE.label)
        assertEquals("Blurry", SmartAlbumFlag.BLURRY.label)
        assertEquals("Too dark", SmartAlbumFlag.TOO_DARK.label)
        assertEquals("Too bright", SmartAlbumFlag.TOO_BRIGHT.label)
    }

    @Test
    fun `review scope display names cover gallery album and flag`() {
        assertEquals("All photos", ReviewScope.Gallery.displayName)
        assertEquals("Camera", ReviewScope.Album(Album(10L, "Camera", 2, null)).displayName)
        assertEquals("Blurry", ReviewScope.Flag(SmartAlbumFlag.BLURRY).displayName)
    }
}
```

- [ ] **Step 3: Run the tests to verify they fail**

Run: `JAVA_HOME=/home/maestro05/tools/jdk17 ANDROID_HOME=/home/maestro05/Android/Sdk ./gradlew test --tests "com.ilmu.photocleaner.domain.SmartAlbumTest"` (from `android/`)
Expected: FAIL — unresolved references `SmartAlbumFlag`, `ReviewScope`.

- [ ] **Step 4: Implement `domain/SmartAlbum.kt`**

Exact contents pinned above in Interfaces; the five enum entries in that order, `SmartAlbum` data class, and the `Flags.has` extension function mapping each enum entry to its boolean field (`NEAR_DUPLICATE -> nearDuplicate`, etc.).

- [ ] **Step 5: Implement `domain/ReviewScope.kt`**

`sealed interface ReviewScope` with `displayName` and the three variants pinned in Interfaces. `Gallery.displayName` returns `"All photos"`; `Album` delegates to `album.displayName`; `Flag` delegates to `flag.label`.

- [ ] **Step 6: Run the tests to verify they pass**

Run: same Gradle command as Step 3.
Expected: PASS (3 tests).

- [ ] **Step 7: Commit**

```bash
git add android/app/src/main/java/com/ilmu/photocleaner/domain/SmartAlbum.kt \
        android/app/src/main/java/com/ilmu/photocleaner/domain/ReviewScope.kt \
        android/app/src/test/java/com/ilmu/photocleaner/domain/SmartAlbumTest.kt
git commit -m "Add SmartAlbumFlag and ReviewScope domain models"
```

---

### Task 2: Generalize session selection — `SelectScope` replaces `SelectAlbum`

Pure refactor: same behavior, wider payload. The existing test suite is the spec; updating its call sites first keeps it red-then-green.

**Files:**
- Modify: `android/app/src/main/java/com/ilmu/photocleaner/review/ReviewEvent.kt:19`
- Modify: `android/app/src/main/java/com/ilmu/photocleaner/review/ReviewUiState.kt:24,58-59`
- Modify: `android/app/src/main/java/com/ilmu/photocleaner/review/ReviewViewModel.kt:108,128,217,239-287,295,583`
- Modify: `android/app/src/main/java/com/ilmu/photocleaner/ui/home/HomeScreen.kt:104,109`
- Test (update): `ReviewViewModelTest.kt`, `ReviewViewModelAnalysisTest.kt`, `ReviewViewModelDeckOrderTest.kt` — every `ReviewEvent.SelectAlbum(x)` becomes `ReviewEvent.SelectScope(...)`; every `state.selectedAlbum` becomes `state.selectedScope`.

**Interfaces:**
- Consumes: `ReviewScope` from Task 1.
- Produces:
  - `data class SelectScope(val scope: ReviewScope) : ReviewEvent` — replaces `SelectAlbum`; `null` album payload maps to `ReviewScope.Gallery`.
  - `ReviewUiState.selectedScope: ReviewScope?` (default `null`, null = no session yet) — replaces `selectedAlbum`; `reviewScopeName` becomes `selectedScope?.displayName ?: "All photos"`.
  - `ReviewViewModel.onSelectScope(scope: ReviewScope)` — dispatches: `Gallery`/`Album` take the old `onSelectAlbum` path with `albumId = (scope as? ReviewScope.Album)?.album?.id`; `Flag` is handled in Task 4 (for now it can hit the gallery path).

- [ ] **Step 1: Update the three test files to the new event/state API**

Mechanical rename: `SelectAlbum(null)` → `SelectScope(ReviewScope.Gallery)`, `SelectAlbum(album)` → `SelectScope(ReviewScope.Album(album))`, `selectedAlbum` → `selectedScope`, `assertEquals(albums[0], state.selectedScope)` → `assertEquals(ReviewScope.Album(albums[0]), state.selectedScope)`.

- [ ] **Step 2: Run the suite to verify it fails to compile**

Run: `./gradlew test --tests "com.ilmu.photocleaner.review.*"` (env vars as Task 1)
Expected: FAIL — unresolved `SelectScope` / `selectedScope`.

- [ ] **Step 3: Implement the API change**

`ReviewEvent.kt`: replace `SelectAlbum` with the `SelectScope` variant above (keep the KDoc, note `null` album is gone — `ReviewScope.Gallery` is the whole gallery). `ReviewUiState.kt`: swap the field, re-point `reviewScopeName`. `ReviewViewModel.kt`: rename dispatch `is ReviewEvent.SelectScope -> onSelectScope(event.scope)`; in `onSelectScope` keep the old logic with same-scope check `val sameScope = sessionActive && scope == _uiState.value.selectedScope`, `albumId = (scope as? ReviewScope.Album)?.album?.id`; reset `selectedScope = null` in `onPermissionsChanged`, `loadAlbums` success, and `restart`. `HomeScreen.kt`: `onStartReview = { onEvent(ReviewEvent.SelectScope(ReviewScope.Gallery)) }` and `onAlbumSelected = { onEvent(ReviewEvent.SelectScope(ReviewScope.Album(it))) }`.

- [ ] **Step 4: Run the full suite to verify it passes**

Run: `./gradlew test` (env vars as Task 1)
Expected: PASS — all existing tests green, zero behavior change.

- [ ] **Step 5: Commit**

```bash
git add -A android/app/src
git commit -m "Generalize review session selection to ReviewScope"
```

---

### Task 3: Live smart-album counts from the scan (incl. incremental duplicate flagging)

**Files:**
- Modify: `android/app/src/main/java/com/ilmu/photocleaner/review/ReviewUiState.kt` (new field)
- Modify: `android/app/src/main/java/com/ilmu/photocleaner/review/ReviewViewModel.kt` (`refreshSmartAlbums`, incremental `flagDuplicates`, resets)
- Test: Create `android/app/src/test/java/com/ilmu/photocleaner/review/ReviewViewModelSmartAlbumsTest.kt`

**Interfaces:**
- Consumes: `SmartAlbum`, `SmartAlbumFlag`, `Flags.has` (Task 1); `analyzer.flagDuplicates(signals: Map<Long, PhotoSignals>): Map<Long, PhotoSignals>`.
- Produces:
  - `ReviewUiState.smartAlbums: List<SmartAlbum> = emptyList()` — always all five flags, in enum order, counts possibly 0. Home UI (Task 6) renders this.
  - `private fun ReviewViewModel.refreshSmartAlbums()` — recomputes counts from `signalsCache` into `uiState.smartAlbums`; called wherever scan progress refreshes.

- [ ] **Step 1: Write the failing tests** in `ReviewViewModelSmartAlbumsTest.kt`

Test conventions copied from `ReviewViewModelAnalysisTest.kt` (`StubEngine`, repository fake, `UnconfinedTestDispatcher`, one-shot collector). New fake:

```kotlin
/** Scan-shaped fake with configurable per-photo flags and duplicate marking. */
private class FlagsFakeAnalyzer(
    private val flagsByPhotoId: Map<Long, Flags>,
    private val duplicateIds: Set<Long> = emptySet(),
    private val gate: CompletableDeferred<Unit>? = null,
) : PhotoAnalyzer {
    var flagDuplicatesCalls = 0

    override suspend fun analyze(
        photos: List<Photo>,
        onProgress: suspend (Int, Int) -> Unit,
        onPartialResults: suspend (Map<Long, PhotoSignals>) -> Unit,
    ): Map<Long, PhotoSignals> {
        val first = photos.firstOrNull()
        if (first != null) onPartialResults(signalsFor(first))   // incremental delivery before the gate
        gate?.await()
        onProgress(photos.size, photos.size)
        return photos.associate { it.id to signalsFor(it) }
    }

    override suspend fun flagDuplicates(signals: Map<Long, PhotoSignals>): Map<Long, PhotoSignals> {
        flagDuplicatesCalls++
        return signals.mapValues { (id, s) ->
            if (id in duplicateIds) s.copy(flags = s.flags.copy(duplicate = true)) else s
        }
    }

    override fun hashEmbedding(hash: Long): FloatArray = FloatArray(64) { -1f }

    private fun signalsFor(photo: Photo) = PhotoSignals(
        photoId = photo.id, hash = photo.id, category = Category.OTHER,
        flags = flagsByPhotoId[photo.id] ?: Flags(), blurScore = 0f, lumaMean = 128f,
        embedding = FloatArray(64) { -1f },
    )
}
```

Repository: reuse the `ScannableRepository` shape (gallery + album 10 subset) from `ReviewViewModelAnalysisTest.kt`. Tests:

1. `smart album counts appear as the scan classifies photos` — flags `{1: Flags(blurry=true), 2: Flags(tooDark=true), 3: Flags()}`, ungated; `PermissionsChanged(true)`; assert `uiState.smartAlbums` has 5 entries in enum order with `BLURRY→1`, `TOO_DARK→1`, `DUPLICATE→0`.
2. `duplicate count grows monotonically while the scan runs` — `duplicateIds = {1L, 2L}`, gated: after `PermissionsChanged(true)` assert `isScanning` and `count(DUPLICATE) == 1` (photo 1 delivered incrementally); `gate.complete(Unit)` → `count(DUPLICATE) == 2`, `scanProgress == 100`, `!isScanning`.
3. `restart clears smart album counts` — after test 1's setup, `Restart` → `smartAlbums` is empty.

- [ ] **Step 2: Run the tests to verify they fail**

Run: `./gradlew test --tests "com.ilmu.photocleaner.review.ReviewViewModelSmartAlbumsTest"`
Expected: FAIL — `smartAlbums` unresolved / counts zero.

- [ ] **Step 3: Implement**

`ReviewUiState`: add `val smartAlbums: List<SmartAlbum> = emptyList()` (import from domain).
`ReviewViewModel`:
- Add `refreshSmartAlbums()`:
  ```kotlin
  private fun refreshSmartAlbums() {
      _uiState.update {
          it.copy(
              smartAlbums = SmartAlbumFlag.entries.map { flag ->
                  SmartAlbum(flag, signalsCache.values.count { s -> s.flags.has(flag) })
              }
          )
      }
  }
  ```
- Call it at the end of `refreshScanProgress()` (single choke point — that function already runs on every partial result and progress refresh in both scan and album paths), and additionally after the two `flagDuplicates` completion points that don't route through it: end of `startGalleryScan` (after the cache replace + `isScanning=false` update) and end of `runAnalysis`'s success branch (after `flagged` is computed and written to `uiState.signals`).
- Incremental duplicate flags: in `startGalleryScan`'s `onPartialResults`, after `signalsCache.putAll(partial)` run the same replace pattern the scan's completion already uses — `val flagged = analyzer.flagDuplicates(HashMap(signalsCache)); signalsCache.clear(); signalsCache.putAll(flagged)` — before `refreshScanProgress()`. WHY: duplicate flags are gallery-wide relations (a WhatsApp photo can pair with a Camera one); flagging per chunk keeps the Duplicates count live during the scan instead of popping in at 100%. Cost is one `findDuplicates` over the hash list per 100-photo chunk — cheap Rust sort/group work.
- Do NOT write `runAnalysis`'s album-scoped `flagged` results back into `signalsCache` (existing behavior; the scan's gallery-wide pass is authoritative).
- Reset `smartAlbums = emptyList()` in `onPermissionsChanged` and `restart` state resets.

- [ ] **Step 4: Run the tests to verify they pass**

Run: `./gradlew test --tests "com.ilmu.photocleaner.review.ReviewViewModelSmartAlbumsTest"`
Expected: PASS (3 tests). Then run the full suite (`./gradlew test`) — expected PASS (existing tests use identity `flagDuplicates` fakes, unaffected).

- [ ] **Step 5: Commit**

```bash
git add android/app/src/main/java/com/ilmu/photocleaner/review/ReviewUiState.kt \
        android/app/src/main/java/com/ilmu/photocleaner/review/ReviewViewModel.kt \
        android/app/src/test/java/com/ilmu/photocleaner/review/ReviewViewModelSmartAlbumsTest.kt
git commit -m "Surface live smart-album counts from the gallery scan"
```

---

### Task 4: Flag-scope review sessions — the deck from a flag predicate

**Files:**
- Modify: `android/app/src/main/java/com/ilmu/photocleaner/review/ReviewViewModel.kt`
- Test: `android/app/src/test/java/com/ilmu/photocleaner/review/ReviewViewModelSmartAlbumsTest.kt` (extend)

**Interfaces:**
- Consumes: `ReviewScope.Flag`, `SelectScope` (Tasks 1–2), `Flags.has`, `orderDeck(photos, signals)`, `startGalleryScan()`, `sessionGeneration`.
- Produces:
  - `private fun ReviewViewModel.onSelectFlagScope(flag: SmartAlbumFlag)` — builds the deck from the flag predicate and keeps the gallery scan running.
  - `private var ReviewViewModel.flagScopeGallery: List<Photo>?` — the gallery photo list a flag deck filters from; null outside flag sessions; cleared on every session reset (`onPermissionsChanged`, `restart`).
  - `reload()` handles `ReviewScope.Flag` by delegating to `onSelectFlagScope` (full rebuild — same reset semantics the other scopes get).

- [ ] **Step 1: Write the failing tests** (extend `ReviewViewModelSmartAlbumsTest.kt`, reusing `FlagsFakeAnalyzer` + repository fake)

1. `entering a flag scope builds the deck from flagged photos only` — flags `{1: blurry, 2: none, 3: blurry}`, ungated; `PermissionsChanged(true)`; `SelectScope(ReviewScope.Flag(SmartAlbumFlag.BLURRY))`; assert `uiState.photos.map { it.id } == listOf(1L, 3L)`, `uiState.signals.keys == setOf(1L, 3L)`, `reviewScopeName == "Blurry"`, and `NavigateToReview` was emitted.
2. `entering a flag scope keeps the gallery scan running` — 3 gallery photos, gated analyzer, flags `{1: blurry, 3: blurry}`; `PermissionsChanged(true)` (partial delivers photo 1); `SelectScope(Flag(BLURRY))`; assert `uiState.isScanning` is still true (album entry pauses the scan — flag scope must not) and `uiState.photos.map { it.id } == listOf(1L)`; then `gate.complete(Unit)`.
3. `flag scope with zero matches yields an empty navigable deck` — no flags configured; scan completes; `SelectScope(Flag(BLURRY))`; assert `photos.isEmpty()`, no error, `NavigateToReview` emitted.
4. `switching from an album to a flag scope discards the stale album analysis` — gated analyzer; `PermissionsChanged(true)`; `SelectScope(ReviewScope.Album(Album(10L, "Camera", 2, "content://media/1")))` (analysis suspended); `SelectScope(Flag(BLURRY))`; `gate.complete(Unit)`; assert `!isAnalyzing`, `reviewScopeName == "Blurry"`, `error == null`.

- [ ] **Step 2: Run the tests to verify they fail**

Run: `./gradlew test --tests "com.ilmu.photocleaner.review.ReviewViewModelSmartAlbumsTest"`
Expected: FAIL — flag scope falls through to the album/gallery path (deck unfiltered, scan paused).

- [ ] **Step 3: Implement `onSelectFlagScope`**

In `onSelectScope`, dispatch `is ReviewScope.Flag -> onSelectFlagScope(scope.flag)`; everything else keeps the existing album path (album scope pauses the scan as today). `onSelectFlagScope`:

```kotlin
private fun onSelectFlagScope(flag: SmartAlbumFlag) {
    if (_uiState.value.isLoading) return
    sessionActive = true
    sessionGeneration++
    analysisJob?.cancel()          // a stale album analysis must never write into this session
    // WHY no scanJob.cancel: album entry pauses the scan because the album
    // needs *different* photos first; a flag deck needs exactly what the
    // scan is still producing — it must keep running (Task 5 appends).
    flagScopeGallery = null
    viewModelScope.launch {
        _uiState.update { it.copy(isLoading = true, error = null, selectedScope = ReviewScope.Flag(flag)) }
        repository.loadPhotos(null)
            .onSuccess { gallery ->
                flagScopeGallery = gallery
                val deck = gallery.filter { photo -> signalsCache[photo.id]?.flags?.has(flag) == true }
                val signals = deck.mapNotNull { photo -> signalsCache[photo.id]?.let { photo.id to it } }.toMap()
                _uiState.update {
                    it.copy(
                        isLoading = false, photos = orderDeck(deck, signals), signals = signals,
                        currentIndex = 0, keptIds = emptySet(), deletedIds = emptySet(),
                        swipeHistory = emptyList(), deletionState = DeletionState.IDLE, finished = false,
                    )
                }
                if (gallery.any { it.id !in signalsCache } && scanJob?.isActive != true) startGalleryScan()
                _oneShots.tryEmit(ReviewOneShot.NavigateToReview)
            }
            .onFailure { throwable ->
                _uiState.update {
                    it.copy(isLoading = false, error = throwable.message ?: "Could not load photos")
                }
            }
    }
}
```

Also: `reload()` — `val scope = _uiState.value.selectedScope; if (scope is ReviewScope.Flag) { onSelectFlagScope(scope.flag); return }` before the existing logic (swap the old `album?.id` read for `(scope as? ReviewScope.Album)?.album?.id`). Clear `flagScopeGallery = null` in `onPermissionsChanged` and `restart`.

- [ ] **Step 4: Run the tests to verify they pass**

Run: `./gradlew test --tests "com.ilmu.photocleaner.review.ReviewViewModelSmartAlbumsTest"` then the full `./gradlew test`.
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add android/app/src/main/java/com/ilmu/photocleaner/review/ReviewViewModel.kt \
        android/app/src/test/java/com/ilmu/photocleaner/review/ReviewViewModelSmartAlbumsTest.kt
git commit -m "Scope review sessions by smart-album flag"
```

---

### Task 5: Append-only deck growth while the flag session is open

**Files:**
- Modify: `android/app/src/main/java/com/ilmu/photocleaner/review/ReviewViewModel.kt`
- Test: `android/app/src/test/java/com/ilmu/photocleaner/review/ReviewViewModelSmartAlbumsTest.kt` (extend)

**Interfaces:**
- Consumes: `refreshSmartAlbums()` (Task 3), `flagScopeGallery` (Task 4), `deckGeneration`.
- Produces: `private fun ReviewViewModel.refreshFlagDeck()` — called from `refreshSmartAlbums()`; appends newly flagged photos to the end of an active flag deck.

- [ ] **Step 1: Write the failing test**

`flag deck appends newly flagged photos as the scan continues` — same setup as Task 4 test 2: gated, partial delivers blurry photo 1; `SelectScope(Flag(BLURRY))`; assert deck `[1]`; `gate.complete(Unit)` (scan classifies 2 and 3, photo 3 blurry); assert `uiState.photos.map { it.id } == listOf(1L, 3L)` (photo 1 kept in place, photo 3 appended), `currentIndex == 0`, `!isScanning`.

- [ ] **Step 2: Run the test to verify it fails**

Run: `./gradlew test --tests "com.ilmu.photocleaner.review.ReviewViewModelSmartAlbumsTest"`
Expected: the new test FAIL — deck stays `[1]` after the scan finishes.

- [ ] **Step 3: Implement `refreshFlagDeck`**

```kotlin
private fun refreshFlagDeck() {
    val state = _uiState.value
    val scope = state.selectedScope as? ReviewScope.Flag ?: return
    val gallery = flagScopeGallery ?: return
    if (!sessionActive || state.isLoading) return
    val inDeck = state.photos.mapTo(HashSet()) { it.id }
    val fresh = gallery.filter { photo ->
        photo.id !in inDeck && signalsCache[photo.id]?.flags?.has(scope.flag) == true
    }
    if (fresh.isEmpty()) return
    val freshSignals = fresh.mapNotNull { photo -> signalsCache[photo.id]?.let { photo.id to it } }.toMap()
    deckGeneration++   // discard any in-flight rerank: its snapshot lacks the appended photos
    _uiState.update { it.copy(photos = it.photos + orderDeck(fresh, freshSignals), signals = it.signals + freshSignals) }
}
```

Call it at the end of `refreshSmartAlbums()`. WHY append-only instead of a full reorder: the user is mid-deck (swipes, undo snapshots, in-flight rerank); a full reorder would shuffle photos under their thumb and break undo snapshots. New photos join the end in junk-first order among themselves. Known accepted limitation: an undo after an append restores a snapshot without the appended photos (they return on the next scan refresh).

- [ ] **Step 4: Run the tests to verify they pass**

Run: `./gradlew test --tests "com.ilmu.photocleaner.review.ReviewViewModelSmartAlbumsTest"` then the full `./gradlew test`.
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add android/app/src/main/java/com/ilmu/photocleaner/review/ReviewViewModel.kt \
        android/app/src/test/java/com/ilmu/photocleaner/review/ReviewViewModelSmartAlbumsTest.kt
git commit -m "Grow flag decks as the gallery scan finds new matches"
```

---

### Task 6: Home screen — the Smart albums section

**Files:**
- Modify: `android/app/src/main/java/com/ilmu/photocleaner/ui/home/HomeScreen.kt`

**Interfaces:**
- Consumes: `ReviewUiState.smartAlbums`, `ReviewEvent.SelectScope(ReviewScope.Flag(flag))`, `SmartAlbum`, `SmartAlbumFlag` (stateless composable + callbacks only — no logic).
- Produces: `private fun SmartAlbumsCard(smartAlbums: List<SmartAlbum>, onFlagSelected: (SmartAlbumFlag) -> Unit)` — follows the `AlbumsCard`/`AlbumRow` pattern.

No unit tests — this repo has no Compose UI tests; `./gradlew lint` + compilation is the gate.

- [ ] **Step 1: Implement `SmartAlbumsCard` and wire it in**

- New `SmartAlbumsCard` composable, rendered in the `else` branch of `HomeScreen` (after `AlbumsCard`): an `ElevatedCard` titled `"Smart albums"` with one `SmartAlbumRow` per entry, mirroring `AlbumRow`'s layout (48.dp leading icon, name, `"$photoCount photos"`, `clickable` when enabled).
- `SmartAlbumRow`: `enabled = album.photoCount > 0` — disabled rows are not clickable and render at reduced emphasis (`MaterialTheme.colorScheme.onSurfaceVariant` for the count, alpha `0.38f` on the row content). Icon per flag (all in `material-icons-extended`, already a dependency): `DUPLICATE → Icons.Filled.ContentCopy`, `NEAR_DUPLICATE → Icons.Filled.FilterNone`, `BLURRY → Icons.Filled.BlurOn`, `TOO_DARK → Icons.Filled.DarkMode`, `TOO_BRIGHT → Icons.Filled.LightMode`.
- Row click: `onFlagSelected(album.flag)`; wiring in `HomeScreen`: `SmartAlbumsCard(state.smartAlbums) { flag -> onEvent(ReviewEvent.SelectScope(ReviewScope.Flag(flag))) }`, guarded by `if (state.smartAlbums.isNotEmpty())`.
- `ComingSoonCard` (the mockup at `HomeScreen.kt:323-348`): remove `"Duplicates"` from its disabled chip list (it is now a real smart album — People/Food/Memes/Documents stay disabled), and retitle its body to `"Semantic categories arrive with the ML update."` (keep the card so the Phase 2 surface stays visible but honest).

- [ ] **Step 2: Verify lint and compilation**

Run: `./gradlew :app:lintDebug` (env vars as Task 1)
Expected: BUILD SUCCESSFUL, no new lint issues.

- [ ] **Step 3: Commit**

```bash
git add android/app/src/main/java/com/ilmu/photocleaner/ui/home/HomeScreen.kt
git commit -m "Show smart albums on the home screen"
```

---

### Task 7: Whole-branch verification

**Files:** none (verification only)

- [ ] **Step 1: Full gate**

Run from `android/`: `JAVA_HOME=/home/maestro05/tools/jdk17 ANDROID_HOME=/home/maestro05/Android/Sdk ./gradlew lint test`
Expected: BUILD SUCCESSFUL, all tests green.

- [ ] **Step 2: Confirm the Rust core is untouched**

Run: `git diff --stat rust/` from the repo root (against the branch point).
Expected: empty — no Rust or binding changes in this phase.

- [ ] **Step 3: Manual smoke (optional, if a device/emulator is attached)**

Install the debug APK, grant photo access, watch the smart-album counts grow with the scan bar, tap `Blurry` (or whichever is non-zero), swipe a few cards, undo, Apply, and confirm the trash flow works from a flag deck.

---

## Self-review notes

- Spec coverage: Phase 0 line items — scan reuse (exists), home smart-albums section (Task 6), five flag groups (Tasks 1/6), counts from classified photos (Task 3), deck scopes by flag predicate (Tasks 4/5). Scan-trigger and partial-access "left to the builder" items are already settled by the shipped scan implementation; the scope enum is Task 2.
- Rust, Room, ML Kit, and CLIP are explicitly out of scope (Phases 1–3).
- Types cross-checked: `SmartAlbumFlag` / `SmartAlbum` / `ReviewScope` / `SelectScope` / `smartAlbums` / `selectedScope` / `flagScopeGallery` / `refreshSmartAlbums` / `refreshFlagDeck` / `onSelectFlagScope` are used identically in every task that names them.
