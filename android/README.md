# Photo Cleaner — Android app

Kotlin + Jetpack Compose implementation of the core review loop: the app reads the
phone's photo gallery via MediaStore and presents photos one at a time —
swipe **left to delete**, **right to keep**. Marked photos are only deleted
after the user confirms "Apply deletions", and deletion is trash-first
(recoverable from the system gallery app). No ML yet — this is the UI/flow
foundation for the classifier and personalization layers described in the
[top-level README](../README.md).

## Features (current)

- **Album picker** — pick any album on the device (Camera, WhatsApp Images,
  Screenshots, …) or review the whole gallery, straight from the home screen.
- **Swipe review loop** — Tinder-style card stack: left = delete, right = keep,
  with progress ("123 / 400") and undo.
- **Safe deletion** — swipes only *mark* photos; deletion happens once, on
  "Apply", via `MediaStore.createTrashRequest()` so everything stays
  recoverable. On Android 9 and below it falls back to
  `createDeleteRequest()` / `RecoverableSecurityException` handling.
- **Privacy-first** — photos never leave the device; the repository only reads
  local MediaStore rows.

## Layout

```
app/src/main/java/com/ilmu/photocleaner/
  domain/     Pure models: Photo, Album, SwipeDirection, SwipeDecision
  review/     ReviewViewModel + UiState + events (MVVM, UDF)
  data/       PhotoRepository + MediaStorePhotoRepository (albums, photos, trash)
  ui/         Compose screens: home (permission gate + album picker) /
              review (swipe cards) / summary (session complete)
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
