# Design: Smart Albums — Duplicates, Food, People, Documents, and more

Date: 2026-12-07
Status: draft — awaiting product-owner review before any implementation

## Intent and why

The core pitch of the app is competing with the phone's stock gallery. A
Samsung/Google gallery already gives users: real albums (Camera, WhatsApp,
Screenshots…) and semantic search ("food" → photos of food). Our
differentiator must be the same surface with a deletion-first flow:
**tap a group, swipe it away in seconds.**

Product direction (product owner, Dec 2026): after a background scan of
the whole gallery, the home screen presents **smart albums** alongside
real ones — `Duplicates ×342`, `Blurry ×87`, later `Food ×120`,
`People ×540`, `Documents ×23`. Tapping one opens the existing swipe deck
scoped to those photos.

## Goals

- Home screen shows real albums + smart albums (grouped photo counts),
  populated by a whole-gallery background classification scan.
- Smart albums open the existing review deck (swipe → mark → Apply).
- Flag-based groups (Duplicates, Blurry, Too dark, Too bright) work with
  today's Rust core — no ML required.
- Content-based groups (Food, People, Documents, Pets, Memes, Scenery)
  appear via on-device ML classification, phase 2.
- Classification results persist (Room cache keyed by
  `(photoId, photoHash, modelVersion)`) so the user never pays the scan
  twice.

## Non-goals / anti-goals

- No photo data leaves the device (hard privacy rule).
- No screenshot smart album — removed by design (Dec 2026): the OS gallery
  already exposes a Screenshots album.
- Natural-language search is not in the first cut; it arrives with the
  CLIP phase and reuses the same embeddings.

## Constraints

- Performance budget (AGENTS.md): full scan of 5,000 photos in ≤ 60 s on
  a mid-range Android 12 phone, verified by instrumented release build.
- Kotlin is the ML runtime (ONNX Runtime Android / ML Kit); Rust stays
  pure compute (scoring, rerank, similarity). No ML in Rust.
- Whole-gallery scan must not block the UI, must survive album
  back-and-forth (in-session cache already does this for single albums),
  and must be pausable/cancellable with permission flips.

## Approaches considered

### A: ML Kit Image Labeling for categories (fast path)

Google's on-device `mlkit:image-labeling` returns labels + confidence
(`Food`, `Person`, `Document`, `Pet`, `Plant`, …) almost matching our
`Category` enum.

- **Pros:** days of work, small APK impact (model downloads on demand or
  bundled ~10 MB), battle-tested, no ML expertise needed.
- **Cons:** fixed label vocabulary; no text embeddings → no "search food"
  like Samsung; Google dependency; labels must be mapped to our enum.

### B: CLIP via ONNX Runtime (full vision, per original AGENTS.md plan)

Quantized int8 CLIP (`ViT-B/32`-class) run through `onnxruntime-android`
on `Dispatchers.Default`, batched over thumbnails. Stores a 512-dim
embedding per photo (Room BLOB), categories via a small set of text
prompts ("a photo of food", "a document", …) scored against embeddings.

- **Pros:** categories **and** natural-language search from one model;
  vocabulary is ours; embeddings feed rerank/similarity directly.
- **Cons:** ~50–80 MB quantized model to bundle or checksum-download;
  inference pipeline + threshold tuning; 60 s / 5k-photo budget is at
  risk and must be benchmarked early.

### Chosen: A first, then B — ML Kit ships the UX, CLIP replaces it later

Keep the classifier behind the existing `PhotoAnalyzer` seam so the swap
is a drop-in: **A** delivers smart albums within days; **B** (tracked as
its own project) adds text search and replaces A's label source. The
Room cache keys on `modelVersion`, so upgrading to CLIP does not
silently reuse stale ML Kit labels.

## Phased delivery

**Phase 0 — smart albums from flags (Rust only, no ML).**
Whole-gallery background scan (reuse `runAnalysis` pipeline; new
`ScanViewModel`/service orchestrating a gallery-wide pass with progress
on the home screen). Home screen gains a "Smart albums" section:
Duplicates, Near-duplicates, Blurry, Too dark, Too bright (counts from
classified photos). Deck scopes by flag predicate.

**Phase 1 — Room persistence.**
Classification rows `(photoId, photoHash, modelVersion, category,
flags, embedding BLOB)` written as the scan progresses. App start reads
the cache; only new/changed photos get analyzed. This kills the
"re-classify on every app launch" cost at the same scale AGENTS.md
already prescribes.

**Phase 2 — ML Kit categories.**
`mlkit/` wrapper implementing the `PhotoAnalyzer` ML supplement: label
each uncached thumbnail, map labels → `Category` (+confidence), keep
Rust for flags/hashes/rerank. New smart albums: Food, People, Documents,
Pets, Scenery, Memes (from label + confidence thresholds in the one
config location, each with a `// WHY`).

**Phase 3 — CLIP + natural-language search (its own project).**
Quantized CLIP via ONNX; text-image embedding similarity powers a search
bar on the home screen; replaces ML Kit as the category source. Reuses
`similarity()` in Rust and the rerank path.

## What each phase buys the user

| Phase | User-visible |
|---|---|
| 0 | "Duplicates ×342 / Blurry ×87" cards on home; clear junk in seconds |
| 1 | Scan happens once, ever; instant app start |
| 2 | "Food / People / Documents…" albums like Samsung's search results |
| 3 | Type "food" → photos of food; deck sorted by that query |

## Left to the builder

- Phase 0 scan orchestration: app-start trigger vs. first-home-visit
  trigger; Android 14+ partial-access interaction during a gallery-wide
  scan.
- Deck scoping: how a smart album maps onto `ReviewEvent.SelectAlbum`
  (needs a scope enum: album / flag / category, not just `albumId`).
- ML Kit label→`Category` mapping table and thresholds.
- Benchmark method + fixture set for the 60 s budget (recorded in
  `docs/`, per AGENTS.md).
