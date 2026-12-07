# Design: Typed Deck — cluster-aware rerank + streak queueing

Date: 2026-12-07
Status: draft — awaiting product-owner approval before any implementation
Branch: `additional-features` (off `feature/ui-restyle`; pushed only to
`origin/additional-features`, never to `main` or `feature/ui-restyle`)

## Intent and why

The app's pitch is Tinder-for-photos. On Tinder, swiping reveals your
"type" and the deck quietly fills with more of it. Our rerank already
moves lookalikes of deleted junk toward the front, but it blends **all**
deletes into one centroid — delete one burst run and one re-saved-copy run
and the "type" becomes mud. And the reordering is invisible: the user
never learns that the next 40 cards are exactly the junk run they're on.

**Embedding reality (builder-check finding, verified in
`RustPhotoAnalyzer.hashEmbedding`):** the personalization loop today
runs on ±1 vectors derived from the 64-bit dHash, *not* CLIP
embeddings — CLIP is the later smart-albums ML phase. In that space
cosine ≡ 1 − Hamming/32, so 0.75 means Hamming ≤ 8: near-duplicate
territory. Until CLIP lands, typed rerank clusters *near-identical*
delete runs (burst shots, re-saved copies) — the real case of the
centroid-blending bug — and streak mode fires on near-duplicate runs,
not semantic "types". Every rule below is stated in cosine terms that
hold in both spaces; when CLIP lands, the same code means "same type"
and only the threshold rationale changes.

This design adds two things the product owner picked from three options:

1. **Typed rerank (invisible)** — cluster the delete labels into
   separate "types"; a candidate rises if it matches the *hottest*
   matching type, not the average of everything deleted.
2. **Streak mode (visible)** — after N similar deletes in a row, the
   deck explicitly queues every remaining lookalike consecutively and a
   banner says how many are coming, so clearing a run is muscle-memory
   left-swipes.

Rejected option: a "select all N lookalikes, one confirm" batch offer.
The product owner is not confident in AI-batched deletion; bulk actions
also raise the safety bar. Swipe-review stays the only delete path.

## Goals

- Delete labels no longer average together: distinct junk types stay
  distinct in the rerank score.
- A detected swipe streak queues all remaining lookalikes together,
  ordered most-similar-first.
- The user sees how deep the run is ("12 more like these ↓") and can
  dismiss the queue with one tap.
- Every photo in the queue is swiped individually — swipe = decision,
  Apply = deletion is unchanged.
- Fully testable: Rust logic under `cargo test`, ViewModel logic under
  JUnit, matching existing deck-order test patterns.

## Non-goals / anti-goals

- No bulk-select or batch delete of the queued photos (anti-goal: the
  product owner explicitly distrusts it).
- No ML changes, no model changes, no new scan passes — embeddings from
  the existing pipeline are the only input.
- No persistence of streaks across sessions — a streak is
  session-scoped, like the rest of the review deck.
- Protected photos are never queued (they are already excluded from
  the deck; streak queueing only reorders deck members).

## Constraints

- Rust is pure compute; streak *detection* (counting consecutive
  similar deletes) is presentation logic and lives in the ViewModel,
  which is the only Kotlin caller of the bridge.
- Two small FFI additions only — `findSimilar(...)` and a read-only
  `streakConfig()` accessor (see below); regenerate bindings with the
  documented uniffi-bindgen command, never hand-edit.
- New thresholds live in `config.rs` with `// WHY` comments; raw
  scores never reach the UI (the banner shows counts, not scores).
- Per-swipe cost must stay in the same ballpark as today: the new call
  is O(remaining × dim), same shape as `rerank()`.

## Approaches considered

### A: Max-over-individual-labels (no clustering)

Score each candidate against every deleted embedding, take the max.

- **Pros:** trivial to implement, no threshold needed.
- **Cons:** cost grows linearly with lifetime delete count
  (candidates × labels × dim) on *every* swipe; one noisy delete
  label (an outlier photo) creates its own permanent attractor.

### B: Clustered labels, max over cluster centroids (picked)

Union-find the deleted embeddings at a cosine threshold (same pattern
as `duplicates.rs`), average each cluster into a centroid, score =
max over cluster centroids. Kept labels stay a single centroid —
keeps are diverse by nature and only need to push lookalikes down.

- **Pros:** cost stays O(candidates × clusters × dim) with few
  clusters; a single outlier label can't dominate (it averages into a
  cluster or stays a small one among many); the *cluster* concept is
  reused verbatim by streak queueing; when all deletes are one type it
  degenerates exactly to today's behavior.
- **Cons:** one new threshold (cluster similarity); slightly more code.

### C: K-means over delete labels

- **Rejected:** picks k arbitrarily, non-deterministic tie-breaking,
  overkill for "are these two photos the same type".

For streak queueing, the alternatives were doing all detection in Rust
(one bigger FFI surface) or extending `rerank()`'s return type
(changing an existing binding). Picked: one small new method
`findSimilar(...)` returning matched ids; the ViewModel owns streak
counting and splices the queue onto the reranked deck. Smallest FFI
delta, detection logic stays testable in Kotlin.

## The design

### Rust core

`rerank.rs` — scoring change only, signature unchanged:

```
score(candidate) = RERANK_DELETED_WEIGHT · max_c sim(candidate, centroid_c)
                 − RERANK_KEPT_WEIGHT    · sim(candidate, kept_centroid)
```

where `centroid_c` ranges over clusters of `labels.deleted`
(union-find over pairwise cosine ≥ `RERANK_LABEL_CLUSTER_SIMILARITY_THRESHOLD`,
centroids = per-cluster mean). Stable sort, determinism, and
empty-label behavior are preserved. When all deletes cluster together
the score equals the current formula, so existing tests keep passing.

New `find_similar(candidates, streak_labels) -> Vec<u64>` (new
`streak.rs` or inside `rerank.rs`): ids of candidates whose cosine to
**any streak member** (max over members, not the centroid) is ≥
`STREAK_SIMILARITY_THRESHOLD`, most-similar-first. The ViewModel passes
the streak's deleted embeddings. Max-over-members, not a centroid, is a
deliberate builder-check fix: centroids of ±1 hash vectors are
meaningless (an odd-length streak averages into {−1, −⅓, ⅓, 1}
components and a perfect lookalike of the newest delete can score below
threshold), while max-over-members works in hash space today and CLIP
space later.

`config.rs` — three new constants, each with a `// WHY`:

- `RERANK_LABEL_CLUSTER_SIMILARITY_THRESHOLD = 0.75` — in today's
  ±1 hash space that is Hamming ≤ 8 of 64 bits: label clusters are
  scoring-level groupings and deliberately sit *tighter* than the
  near-duplicate badge (Hamming ≤ 10) so a cluster means "confidently
  the same run". Re-justify against CLIP distributions when semantic
  embeddings land.
- `STREAK_MIN_LENGTH = 3` — two deletes are coincidence, three
  consecutive similar deletes is a pattern; small enough to trigger
  inside a burst run, large enough not to fire on noise.
- `STREAK_SIMILARITY_THRESHOLD = 0.6875` — exactly the existing
  near-duplicate badge threshold (Hamming ≤ 10 ≡ cosine 0.6875), so
  the streak queue agrees with what the UI already badges as
  "near-duplicate" — no photo the user sees badged fails to join the
  queue (builder-check consistency fix).

`ffi.rs` — two additions, regenerating bindings: `find_similar` on
`Core` as `findSimilar(photoIds, embeddings, streakEmbeddings) ->
List<ULong>`, and a read-only `streakConfig() -> StreakConfig` record
(`minLength`, `similarityThreshold`) so Kotlin streak detection reads
the same single source of truth in `config.rs` instead of hard-coding
duplicates (amends the earlier one-method constraint; drift between
the two sides is the bigger risk).

Tests: clustering splits two types and max-over-clusters beats the
blended centroid; degenerate single-cluster case matches old behavior;
`find_similar` ordering, threshold edges, empty inputs, dimension
mismatch; protected-photo concern covered Kotlin-side (queue only
reorders deck members).

### ViewModel

- Track the streak as a pure function of `swipeHistory`: the trailing
  run of deletes whose consecutive pairs each have cosine ≥ threshold
  (pairwise sims via the existing `similarity()` FFI, checked on
  `Dispatchers.Default`). A right-swipe or queue exhaustion ends it.
- **Undo always ends the streak** (builder-check fix: this replaces the
  earlier contradictory "recompute on undo"). Undo pops the newest
  swipe — during a streak that is a streak member — and a re-derived
  queue would disagree with the deck snapshot that undo restores
  verbatim. One rule kills the conflict: restore the snapshot, clear
  streak state, banner gone; the user rebuilds the run by swiping.
- While a streak of length ≥ `STREAK_MIN_LENGTH` is active, after each
  swipe the deck order becomes `findSimilar(...) + rest`, where `rest`
  is the normal rerank order with the queued ids removed. When the
  queue empties, the deck is already in reranked order — no jump.
- `ReviewUiState` gains `streakQueueCount: Int = 0` (0 = no banner)
  and a `dismissStreakQueue` event. Dismiss (banner X) drops the queue
  and re-derives the deck from plain rerank; the streak itself ends on
  the next right-swipe anyway.
- Undo already snapshots deck order and, per above, ends the streak;
  no streak state is ever snapshotted or recomputed on undo.

### Compose UI

- One banner composable in `ReviewScreen`, above the card stack:
  `"<N> more like these ↓"` with an X, styled to the restyle theme
  (near-black surface, blue accent, JetBrains Mono). Visible only when
  `streakQueueCount > 0`. No scores, no raw similarity values.
- Stateless, driven by `ReviewUiState`; X dispatches the dismiss event.

### Branching and delivery

Work on `additional-features` (already created, based on
`feature/ui-restyle` tip `e01340e`, in an isolated worktree so the
uncommitted `docs/readme` WIP is untouched). Push only
`origin/additional-features` when green. `main` and
`feature/ui-restyle` are never pushed.

Commits, small and imperative, roughly: cluster labels in rerank →
find_similar + FFI + bindings → ViewModel streak logic → banner UI →
docs.

## What's left to the builder

- Exact union-find implementation details in `rerank.rs` (mirror the
  `duplicates.rs` pattern).
- Banner composable placement/margins within the restyled
  `ReviewScreen` layout.
- Unit-test fixtures: synthetic embedding clusters (the existing
  deck-order tests already do this style).
