# Typed Rerank — Cluster Delete Labels Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Cluster the delete labels in Rust `rerank()` so distinct junk runs stop averaging into one centroid; a candidate now scores against the best-matching cluster.

**Architecture:** One internal change to `rerank()` in the Rust core: union-find the deleted-label embeddings at a cosine threshold (mirroring `duplicates.rs`), average each cluster into a centroid, and replace the single deleted-centroid term with a max-over-cluster-centroids term. No FFI, binding, or Kotlin changes.

**Tech Stack:** Rust (no new crates), existing `cosine_similarity`, existing inline `#[cfg(test)] mod tests` convention.

**Spec:** `docs/superpowers/specs/2026-12-07-type-streak-deck-design.md`

## Global Constraints

- `cargo fmt --check && cargo clippy && cargo test` green before every commit.
- New threshold lives in `config.rs` with a `// WHY` comment; no threshold literals elsewhere.
- `rerank()` signature, FFI surface, and generated bindings are untouched.
- Stable sort and determinism preserved: equal scores keep original relative order.
- Before pushing: `./gradlew lint test` (env: `JAVA_HOME=/home/maestro05/tools/jdk17`, `ANDROID_HOME=/home/maestro05/Android/Sdk`).
- Push only `origin additional-features`; never `main` or `feature/ui-restyle`.

## Review Focus

- All deletes one cluster → behaves exactly like today's single centroid (pinned by Task 1 Step 1 test `single_cluster_equals_old_behavior`).
- Empty deleted labels → no deleted term, deck order unchanged (existing test `empty_labels_leave_order_unchanged` must keep passing).
- Many mutually dissimilar deletes (all singleton clusters) → no panic, deterministic order (pinned by Task 1 Step 1 test `singleton_clusters_are_deterministic`).
- Label/candidate dimension mismatch → `DimensionMismatch` error propagates as today (existing test `missing_embedding_dimensions_are_rejected` must keep passing).
- Empty candidates → empty output (existing test `empty_candidates_yield_empty_output` must keep passing).

---

### Task 1: Cluster delete labels in `rerank()`

**Files:**
- Modify: `rust/photocleaner-core/src/config.rs` (append one constant)
- Modify: `rust/photocleaner-core/src/rerank.rs` (scoring + tests)

**Interfaces:**
- Consumes: `cosine_similarity(&[f32], &[f32]) -> Result<f32, CoreError>` (unchanged); `Labels { kept, deleted }` (unchanged); `RERANK_DELETED_WEIGHT`, `RERANK_KEPT_WEIGHT` (unchanged).
- Produces: `pub fn rerank(candidates: &[Candidate], labels: &Labels) -> Result<Vec<u64>, CoreError>` — same signature, new scoring. Nothing downstream changes.

- [ ] **Step 1: Write the failing tests** in `rerank.rs` `mod tests` (existing `cand`/`Labels` helpers):

```rust
#[test]
fn minority_cluster_lookalike_outranks_blended_match() {
    // Two deletes point [1,0], one points [0,1]: two clusters. X is a
    // minority-cluster lookalike, Y leans majority but is not pure.
    // Old blended centroid ([2/3,1/3]) ranked Y first; max-over-clusters
    // must rank X first.
    let cands = vec![cand(1, &[0.0, 1.0]), cand(2, &[3.0, 1.0])];
    let labels = Labels {
        kept: vec![],
        deleted: vec![vec![1.0, 0.0], vec![1.0, 0.0], vec![0.0, 1.0]],
    };
    let out = rerank(&cands, &labels).unwrap();
    assert_eq!(out, vec![1, 2]);
}

#[test]
fn single_cluster_equals_old_behavior() {
    // All deletes within the cluster threshold: one cluster, one centroid,
    // same ranking as the old global centroid.
    let cands = vec![cand(1, &[1.0, 0.0]), cand(2, &[0.0, 1.0])];
    let labels = Labels {
        kept: vec![],
        deleted: vec![vec![2.0, 0.0], vec![3.0, 0.0]],
    };
    assert_eq!(rerank(&cands, &labels).unwrap(), vec![1, 2]);
}

#[test]
fn singleton_clusters_are_deterministic() {
    // Three mutually dissimilar deletes (three singleton clusters in
    // 3-d space): no panic, deterministic, stable on ties.
    let cands = vec![cand(1, &[1.0, 0.0, 0.0]), cand(2, &[0.0, 1.0, 0.0])];
    let labels = Labels {
        kept: vec![],
        deleted: vec![
            vec![1.0, 0.0, 0.0],
            vec![0.0, 1.0, 0.0],
            vec![0.0, 0.0, 1.0],
        ],
    };
    let a = rerank(&cands, &labels).unwrap();
    let b = rerank(&cands, &labels).unwrap();
    assert_eq!(a, b);
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `cargo test minority_cluster_lookalike_outranks_blended_match single_cluster singleton` (from `rust/photocleaner-core`)
Expected: `minority_cluster_lookalike_outranks_blended_match` FAILS (old blended centroid orders `[2, 1]`); the other two PASS already (they pin behavior that must not regress).

- [ ] **Step 3: Add the threshold to `config.rs`**

```rust
/// Minimum cosine similarity at which two deleted-label embeddings join
/// the same rerank cluster.
///
/// WHY: in today's ±1 dHash embeddings this is Hamming ≤ 8 of 64 bits —
/// deliberately tighter than the near-duplicate badge (Hamming ≤ 10) so
/// a scoring cluster means "confidently the same run". Re-justify
/// against CLIP distributions when semantic embeddings land.
pub const RERANK_LABEL_CLUSTER_SIMILARITY_THRESHOLD: f32 = 0.75;
```

- [ ] **Step 4: Implement the clustering in `rerank.rs`**

Add a private `deleted_centroids(labels: &Labels, dim: usize) -> Result<Vec<Vec<f32>>, CoreError>`: union-find over `labels.deleted` indices (path-halving `find`, mirroring `duplicates.rs`), joining pairs with `cosine_similarity(a, b)? >= RERANK_LABEL_CLUSTER_SIMILARITY_THRESHOLD`; per-cluster mean as centroid; validate every label's length against `dim` (error `DimensionMismatch` as today). In `rerank()`: replace the deleted-centroid term with `RERANK_DELETED_WEIGHT * max(centroids.iter().map(cosine(...))?)` (no term when the centroid list is empty). Keep the kept-labels single centroid, stable sort, and error propagation exactly as now.

- [ ] **Step 5: Run all Rust tests**

Run: `cargo test` (from `rust/photocleaner-core`)
Expected: all pass — the 3 new tests plus the 8 existing rerank tests and the `ffi.rs` `rerank_deck_orders_like_deleted_first`.

- [ ] **Step 6: Lint and format**

Run: `cargo fmt --check && cargo clippy && cargo test`
Expected: all clean.

- [ ] **Step 7: Commit**

```bash
git add rust/photocleaner-core/src/rerank.rs rust/photocleaner-core/src/config.rs
git commit -m "Cluster delete labels in rerank so distinct runs stop blending"
```

### Task 2: Full verification, push, APK refresh

**Files:**
- No code files; verifies and ships Task 1.

**Interfaces:**
- Consumes: Task 1's committed change on branch `additional-features`.

- [ ] **Step 1: Full Kotlin suite** — Run: `./gradlew lint test` in `android/` (with `JAVA_HOME`/`ANDROID_HOME` env). Expected: BUILD SUCCESSFUL, 0 failures.
- [ ] **Step 2: Push** — Run: `git push origin additional-features`. Expected: new remote branch created; `main`/`feature/ui-restyle` untouched.
- [ ] **Step 3: Rebuild APK into outputs** — Run: `./gradlew assembleDebug` in `android/`, then copy `app/build/outputs/apk/debug/app-debug.apk` to `outputs/apk/additional-features-debug.apk` (overwrite). Expected: fresh APK including the typed rerank.
