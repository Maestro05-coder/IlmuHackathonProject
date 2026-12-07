# Design: Typed rerank — cluster delete labels (invisible)

Date: 2026-12-07
Status: approved — scope narrowed by product-owner decision; implement
Branch: `additional-features` (off `feature/ui-restyle`; pushed only to
`origin/additional-features`, never to `main` or `feature/ui-restyle`)

## Scope decision (product owner, Dec 2026)

From three options — invisible typed rerank, visible streak mode with
banner + queued lookalikes, and a batch "select all lookalikes" offer
(batch rejected outright: no confidence in AI-batched deletion) — the
picked scope is **the invisible typed-rerank fix only**. Streak mode is
deferred until the CLIP embeddings of the smart-albums ML phase exist,
because on today's dHash embeddings a streak can only mean a
near-duplicate run, not the semantic "type" run the product owner wants
(the Tinder "girls we swipe are our type" experience). The deferred
design is preserved below so the CLIP phase can pick it up unchanged.

## Intent and why

The rerank loop already re-orders the deck "junk-most-like-your-deletes
first" after every swipe, but it blends **all** delete labels into one
centroid — delete one burst run and one re-saved-copy run and the two
average into mud. Fix: cluster the delete labels into separate runs and
score each candidate against the **best-matching** cluster.

**Embedding reality (builder-check finding, verified in
`RustPhotoAnalyzer.hashEmbedding`):** the personalization loop today
runs on ±1 vectors derived from the 64-bit dHash, *not* CLIP
embeddings. In that space cosine ≡ 1 − Hamming/32, so 0.75 means
Hamming ≤ 8: near-duplicate territory. Typed rerank therefore clusters
*near-identical* delete runs (burst shots, re-saved copies) — exactly
the real case of the centroid-blending bug. The rule is stated in
cosine terms that hold in both spaces; when CLIP lands, the same code
means "same type" and only the threshold rationale changes.

## Goals

- Distinct delete runs stay distinct in the rerank score: a candidate
  rises if it matches any one cluster strongly, not the average of
  everything deleted.
- Kept labels keep the single-centroid subtraction (keeps are diverse;
  their job is only to push lookalikes down).
- Existing `rerank()` signature, FFI surface, and bindings unchanged —
  the fix is internal to `rust/photocleaner-core`.
- Behavior-preserving degenerate case: when all deletes cluster
  together (single type), the score equals today's formula, so
  existing tests keep passing.

## Non-goals / anti-goals

- No UI change of any kind — the deck just gets better ordered.
- No streak detection, banner, queue, or FFI additions (deferred).
- No batch selection or bulk delete (rejected by product owner).
- No ML changes — embeddings from the existing pipeline only.

## Constraints

- Rust pure compute, `cargo fmt --check && cargo clippy && cargo test`
  green before commit; no binding regen (FFI untouched).
- New threshold in `config.rs` with a `// WHY` comment.
- Per-swipe cost is O(labels²·dim + remaining·clusters·dim): the
  pairwise label-clustering term dominates (final-review correction of
  an earlier, too-optimistic O(remaining × clusters × dim) claim). At
  today's 64-dim session scale that is ~50 ms release, pinned by
  `one_thousand_labels_cluster_fast`; if CLIP raises dim or labels go
  cross-session, switch to incremental clustering — union each new
  label against existing centroids only.

## Approaches considered

### A: Max-over-individual-labels (no clustering)

Score each candidate against every deleted embedding, take the max.

- **Pros:** trivial, no threshold.
- **Cons:** cost grows linearly with lifetime delete count on *every*
  swipe; one noisy outlier delete becomes a permanent attractor.

### B: Clustered labels, max over cluster centroids (picked)

Union-find the deleted embeddings at a cosine threshold (same pattern
as `duplicates.rs`), average each cluster into a centroid, score =
max over cluster centroids.

- **Pros:** cost bounded by cluster count; an outlier label averages
  into a cluster or stays one small cluster among many; degenerates
  exactly to current behavior when all deletes are one type.
- **Cons:** one new threshold.

### C: K-means over delete labels

- **Rejected:** arbitrary k, non-deterministic ties, overkill.

## The design

`rerank.rs` — scoring change only:

```
score(candidate) = RERANK_DELETED_WEIGHT · max_c sim(candidate, centroid_c)
                 − RERANK_KEPT_WEIGHT    · sim(candidate, kept_centroid)
```

`centroid_c` ranges over clusters of `labels.deleted` (union-find over
pairwise cosine ≥ `RERANK_LABEL_CLUSTER_SIMILARITY_THRESHOLD`,
centroids = per-cluster mean; empty set → no term, as today). Stable
sort, determinism, and empty-input behavior preserved.

`config.rs`:

- `RERANK_LABEL_CLUSTER_SIMILARITY_THRESHOLD = 0.75` — in today's ±1
  hash space that is Hamming ≤ 8 of 64 bits: label clusters are
  scoring-level groupings and deliberately sit *tighter* than the
  near-duplicate badge (Hamming ≤ 10) so a cluster means "confidently
  the same run". Re-justify against CLIP distributions when semantic
  embeddings land.

Tests (Rust): two distinct delete clusters — a candidate matching only
the smaller cluster ranks like-deleted above a candidate matching
neither, where the old blended centroid would flatten the difference;
degenerate single-cluster case equals old formula; empty labels leave
order unchanged (already covered, must keep passing); determinism and
stable-sort behavior preserved; odd/zero vectors behave as today.

Kotlin: no code change. `ReviewViewModel` calls `rerankDeck` exactly as
before; existing ViewModel tests unchanged.

## Deferred: streak mode (until CLIP embeddings)

Preserved from the reviewed draft, adapted when picked up:

- Streak = trailing run of N ≥ 3 deletes whose consecutive pairs have
  cosine ≥ threshold (then aligned with the near-duplicate badge,
  0.6875). Detection in the ViewModel; queue computed by a Rust
  `find_similar` matching **any streak member** (max, not a centroid —
  ±1 centroids of odd-length runs are meaningless).
- While active: deck = `findSimilar(...) + rest`, rest in rerank order;
  banner `<N> more like these ↓` with an X in `ReviewUiState`-driven
  Compose. Right-swipe, banner X, or queue exhaustion ends it; **undo
  always ends it** (kills the derived-queue-vs-snapshot conflict).
- Kotlin reads thresholds via a read-only `streakConfig()` FFI record —
  single source of truth in `config.rs`.
- No batch delete of the queue — every photo swiped individually.

## What's left to the builder

- Union-find implementation details in `rerank.rs` (mirror
  `duplicates.rs`).
- Unit-test fixtures with synthetic embedding clusters (existing
  deck-order test style).
