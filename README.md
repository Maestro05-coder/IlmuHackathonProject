# Photo Cleaner — IlmuHackathonProject

A mobile app that focuses on deleting photos. Take it as you will.

Review your gallery like Tinder: pick an album, swipe **left to delete** /
**right to keep**, and only when you hit **Apply** are the marked photos
moved to the system trash — recoverable, confirmed, and undoable.

> 📱 See [`android/README.md`](android/README.md) for the full app README:
> features, project layout, build & run instructions, and current limitations.

## What works today

- Album picker (whole gallery or any album: Camera, WhatsApp, Screenshots, …)
- Swipe review loop with progress and undo
- Safe, trash-first batch deletion via MediaStore
- Rust core (UniFFI): on-device whole-gallery background scan with a global
  progress bar, duplicate/blurry/dark flags, junk-first deck ordering, and
  swipe-based personalization (`rerank()`)
- Fully on-device — photos never leave the phone

## What's next

- Smart albums (Duplicates ×N, Blurry ×N, then Food/People/Documents via ML)
  — see `docs/superpowers/specs/2026-12-07-smart-albums-design.md`
- Natural-language search ("food") via CLIP embeddings (same design, Phase 3)
- See [`AGENTS.md`](AGENTS.md) for the full architecture plan

## Getting Started

Clone this repository to work on it locally:

```bash
git clone https://github.com/Maestro05-coder/IlmuHackathonProject.git
cd IlmuHackathonProject/android
./gradlew :app:assembleDebug
```

Open the `android/` folder in Android Studio to run the app on a device or
emulator (API 26+).
