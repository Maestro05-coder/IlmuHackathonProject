# Photo Cleaner — Android app

Kotlin + Jetpack Compose mockup of the core review loop: the app reads the
phone's photo gallery via MediaStore and presents photos one at a time —
swipe **left to delete**, **right to keep**. Marked photos are only deleted
after the user confirms "Apply deletions", and deletion is trash-first
(recoverable from the system gallery app). No ML yet — this is the UI/flow
foundation.

## Layout

```
app/src/main/java/com/ilmu/photocleaner/
  domain/     Pure models: Photo, SwipeDirection, SwipeDecision
  review/     ReviewViewModel + UiState + events (MVVM, UDF)
  data/       PhotoRepository + MediaStorePhotoRepository
  ui/         Compose screens: home / review (swipe cards) / summary
```

## Build & run

Open this `android/` folder in Android Studio, or from a terminal:

```powershell
.\gradlew.bat :app:assembleDebug        # build the APK
.\gradlew.bat :app:testDebugUnitTest    # run unit tests
```

Install `app\build\outputs\apk\debug\app-debug.apk` on a device/emulator
(API 26+). The first launch asks for photo access permission.

## Known limitations (mockup stage)

- Whole-gallery review only (no album picker yet).
- No classification, caching, or personalization — those arrive with the
  Rust core and ONNX integration.
- On Android 9 and below, deleting other apps' photos may fail (no
  recoverable permission flow exists there).
