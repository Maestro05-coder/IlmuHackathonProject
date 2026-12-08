# Photo Cleaner — Android app

Kotlin + Jetpack Compose implementation of the core review loop: the app reads the
phone's photo gallery via MediaStore and presents photos one at a time —
swipe **left to delete**, **right to keep**. Marked photos are only deleted
after the user confirms "Apply deletions", and deletion is trash-first
(recoverable from the system gallery app). A Rust core (UniFFI) already
provides on-device analysis — duplicates, blur/darkness flags, junk-first
deck ordering, and swipe-based reranking — running as a whole-gallery
background scan with a global progress bar. No ML categories yet — those
are the next phases of the smart-albums design in the
[top-level README](../README.md).

## Features (current)

- **Album picker** — pick any album on the device (Camera, WhatsApp Images,
  Screenshots, …) or review the whole gallery, straight from the home screen.
- **Swipe review loop** — Tinder-style card stack: left = delete, right = keep,
  with progress ("123 / 400") and undo.
- **Background scan** — the whole gallery classifies in the background
  (Rust core): one global progress bar on every screen, a live notification
  when the app is backgrounded, results cached so entering albums is
  instant and pausing never loses progress.
- **Quality badges** — duplicate / near-duplicate / blurry / too dark /
  too bright per photo, feeding a junk-first deck order.
- **Safe deletion** — swipes only *mark* photos; deletion happens once, on
  "Apply", via `MediaStore.createTrashRequest()` so everything stays
  recoverable. On Android 9 and below it falls back to
  `createDeleteRequest()` / `RecoverableSecurityException` handling.
- **Privacy-first** — photos never leave the device; the repository only reads
  local MediaStore rows.

## Layout

```
app/src/main/java/com/ilmu/photocleaner/
  domain/     Pure models: Photo, Album, Category, Flags, PhotoSignals
  review/     ReviewViewModel + UiState + events (MVVM, UDF; scan orchestration)
  scan/       ScanForegroundService (background-scan notification + keep-alive)
  data/       PhotoRepository + MediaStorePhotoRepository (albums, photos, trash)
  data/rust/  RustPhotoAnalyzer + RustEngine + UniFFI bridge wrappers
  ui/         Compose screens: home (permission gate + album picker) /
              review (swipe cards) / summary (session complete)
  uniffi/     Generated UniFFI bindings (committed; never hand-edit)
```

## Build & run

Open this `android/` folder in Android Studio, or from a terminal:

```bash
./gradlew :app:assembleDebug        # build the APK
./gradlew :app:testDebugUnitTest    # run unit tests
```

On Windows:

```powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:testDebugUnitTest
```

Install `app/build/outputs/apk/debug/app-debug.apk` on a device/emulator
(API 26+). The first launch asks for photo access permission.

## Known limitations (mockup stage)

- No classification, caching, or personalization yet — those arrive with the
  Rust core (UniFFI) and ONNX/CLIP integration.
- No category/flag filtering (blurry, dark, duplicates, screenshots, …) —
  the home screen shows a mockup of the future category groups.
- On Android 9 and below, deleting other apps' photos may fail (no
  recoverable permission flow exists there).
