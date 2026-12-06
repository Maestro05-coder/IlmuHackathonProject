# Session Handoff — Rust Review-Deck Integration

A fresh agent session can pick up the integration work from this file alone.
Read it top to bottom, then execute the plan.

## 1. Where things stand (read first)

- **Branch:** local `rust/core-phases` = remote `rust-additions` on GitHub.
  Work here. **Never push to `main`.** Push with:
  `git push origin rust/core-phases:rust-additions`
- **Done (phases 0–6):** the Rust crate `rust/photocleaner-core` — dHash,
  blur/brightness, screenshot heuristics, duplicate grouping, junk-first
  scoring, cosine similarity + rerank, UniFFI `Core` bridge. 72/72 Rust
  tests, fmt + clippy clean. The `.so` is bundled in the APK and callable
  from Kotlin via `com.ilmu.photocleaner.data.rust.RustCore.core`.
- **Not done:** nothing in the app UI calls Rust yet. That is exactly what
  the integration plan covers.

## 2. The plan (the authority for execution)

`docs/superpowers/plans/2026-12-04-rust-review-integration.md`

- 7 tasks, each TDD (failing test first), one commit per task.
- Tasks are sequential: 1 → 2 → 3 → 4 → 5 → 6 → 7. Do not reorder.
- Execute with the executing-plans or subagent-driven-development skill,
  whichever the session prefers.
- After every task: `./gradlew :app:testDebugUnitTest` green, then commit,
  then push to `rust-additions`.

Refinements decided since the plan was written (apply these):

1. **Task 3 chunk size:** 100 photos per `analyzeBatch` call. Do not tune.
2. **Task 5 confidence:** constant `0.5f` until a CLIP classifier exists.
   Add a `// WHY TODO(clip)` comment at the call site.
3. **Task 5 undo snapshots:** store the deck order snapshot *before*
   mutation; cap the stack at `swipeHistory.size` (no unbounded growth).
4. **`RustEngine` seam (Task 5):** interface with the exact five `Core`
   methods the ViewModel needs; production impl delegates to
   `RustCore.core`. All ViewModel tests inject a fake.
5. **Do not wire `RustEngine` into Compose code.** The ViewModel is the
   only caller, matching the AGENTS.md UI rules.
6. **Thumbnail maxEdge 256 px** (Task 2 default). Smaller hurts the dHash;
   bigger wastes decode time.

## 3. Environment cheat-sheet

| Thing | Value |
|---|---|
| JDK | `JAVA_HOME=/home/maestro05/tools/jdk17` (export before Gradle) |
| Android SDK | `ANDROID_HOME=/home/maestro05/Android/Sdk` |
| NDK | `…/ndk/28.2.13676358` (installed) |
| Rust | `export PATH="$HOME/.cargo/bin:$PATH"` |
| Rebuild Rust `.so` | `bash scripts/build-rust-android.sh` |
| APK out | `android/app/build/outputs/apk/debug/app-debug.apk` |
| Rust tests | `cd rust && cargo fmt --check && cargo clippy --all-targets && cargo test` |
| Kotlin tests | `./gradlew :app:lint :app:testDebugUnitTest` |

Gradle note: `buildRust` runs before `preBuild` and silently skips when
cargo/NDK are missing — but with this machine's env exported it will run.

## 4. Definition of done for the whole integration

1. All 7 plan tasks committed and pushed to `rust-additions`.
2. `./gradlew :app:lint :app:testDebugUnitTest` green.
3. `bash scripts/build-rust-android.sh && ./gradlew :app:assembleDebug`
   succeeds; `unzip -l app-debug.apk | grep libphotocleaner` shows all
   three ABIs.
4. On-device smoke: pick an album → progress overlay → deck with badges →
   swipe a few photos → deck order visibly adapts; undo restores order.

## 5. Known traps

- Do not regenerate `uniffi/photocleaner/photocleaner.kt` by hand — it is
  generated (`cargo run --bin uniffi-bindgen -- generate --library
  rust/target/debug/libphotocleaner.so --language kotlin --out-dir
  rust/bindings`, then copy into `android/app/src/main/java/uniffi/`).
  It IS committed inside the app (deliberate — see commit `0cd642e`).
- `rust/bindings/` and `android/app/src/main/jniLibs/` are git-ignored.
- `blur_score` flags a *flat* image as blurry (score 0) — that is the
  metric, not a bug. Don't "fix" it.
- ReviewFocus items in the plan (large galleries, decode failure, EXIF
  rotation, rerank stability, undo+rerank) each have a test in their
  owning task — do not skip them.
