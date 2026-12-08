# PhotoSweep

Clear years of photo junk in minutes — without a single photo leaving your phone.

A privacy-first Android app that turns cleaning your camera roll into a
Tinder-style swipe session: **left to delete, right to keep**, with an
on-device analysis engine that puts the junk in front of you first.

## Download

**[⬇ PhotoSweep.apk — direct download](https://github.com/Maestro05-coder/IlmuHackathonProject/releases/download/v1.0/PhotoSweep.apk)**

Install on any Android 8+ phone: tap the link, open the downloaded file,
and allow "install unknown apps" when prompted. No account, no cloud —
every photo stays on your device. See the
[v1.0 release notes](https://github.com/Maestro05-coder/IlmuHackathonProject/releases/tag/v1.0)
for what's inside.

**[📄 Proof of users](https://docs.google.com/document/d/1ORvhg5311zy02Wjg_yvWoXfsrGsOBApCTIX5CruC74o/edit?usp=sharing)** — feedback and results from real users trying PhotoSweep.

## The problem

Camera rolls accrete. Blurry shots that looked fine in the viewfinder. Three
near-identical versions of the same group photo. Too-dark restaurant pics.
400 screenshots saved from two years of "I'll read this later". A typical
gallery is thousands of photos, and a large slice of them is dead weight.

Deleting that weight today is painful:

- **Built-in galleries have no review loop.** You select, tap, select, tap —
  one at a time, with no sense of progress and no way to jump straight to
  the junk.
- **The junk isn't labeled.** Nothing tells you *which* photos are blurry,
  duplicated, or dark — you have to open each one to find out.
- **"Cleanup" apps that do this exist in the cloud.** They scan your photos
  on someone else's servers. For a folder containing your entire life, that
  is the wrong trade.

The result: nobody cleans their gallery, and it keeps growing.

## The solution

PhotoSweep flips the interaction. Instead of browsing and selecting, you
**review like a deck of cards**:

1. **Load** — pick an album or the whole gallery; a background scan hashes
   and scores every photo (duplicates, blur, darkness) while a global
   progress bar fills.
2. **Surface the junk** — smart albums and quality flags let you jump
   straight into "all my duplicates" or "everything blurry" instead of
   wading through good photos to find bad ones.
3. **Swipe** — left marks for deletion, right keeps. Swiping is fast,
   physical, and undoable — and every swipe teaches the deck: photos
   similar to ones you deleted surface earlier, ones like photos you kept
   sink.
4. **Apply** — a swipe never deletes. Marked photos are batched into a
   single confirmation, then moved to the system trash
   (`MediaStore.createTrashRequest()`) — recoverable from your gallery app,
   with undo before you leave the screen.

Everything — hashing, scoring, flags, personalization — runs on the device.
No account, no upload, no network calls with your photos.

## How the AI works

No server, no magic — a small pipeline of on-device signals and models:

- **Spotting near-duplicates.** Every photo gets a *perceptual hash*: a tiny
  fingerprint of what the image *looks like*, not its bytes. Photos with
  almost-identical fingerprints are the same photo three times over — the
  classic burst-shot problem, solved without comparing pixels.
- **Judging quality.** Blur and darkness are measured directly from image
  statistics, so the shaky shot and the pitch-dark restaurant photo get
  flagged before you ever waste a swipe on them.
- **Knowing what's in a photo.** An on-device ML model (Google ML Kit)
  labels each photo — person, food, document, pet, plant — and maps the
  label to a category, so "all my food pics" or "all my receipts"
  becomes one jump instead of a scroll marathon. Cheap signals run
  first, and the model is only invoked where semantics are actually
  needed.
- **Learning your taste.** Every swipe is a label. Photos similar to ones
  you deleted move toward the front of the deck; ones like photos you kept
  sink. The more you swipe, the more the deck leads with junk you'd
  actually delete.

All of it runs on the phone: hashing and scoring in a small Rust core,
category recognition with on-device ML models. Photos never leave the
device, and nothing is uploaded to train anything.

## What works today

- Album picker (whole gallery or any album: Camera, WhatsApp, Screenshots, …)
- Whole-gallery background scan with global progress bar and a
  foreground-service notification
- Junk-first deck ordering — duplicates, blurry, and dark photos come to
  the top of the review queue
- Per-photo quality badges: duplicate / near-duplicate / blurry / too dark /
  too bright
- Swipe review loop with progress, undo, and swipe-based personalization
- Safe deletion: swipes only mark; "Apply" batches one confirmed,
  trash-first request
- Fully on-device — photos never leave the phone

**Performance target:** a full scan of 5,000 photos in under 60 seconds on
a mid-range phone.

## Build & run

```bash
git clone https://github.com/Maestro05-coder/IlmuHackathonProject.git
cd IlmuHackathonProject/android
./gradlew :app:assembleDebug        # debug APK → app/build/outputs/apk/debug/
./gradlew :app:testDebugUnitTest    # Kotlin unit tests
```

Open the `android/` folder in Android Studio to run on a device or emulator
(API 26+); the first launch asks for photo access.

Rust core (optional — bindings are committed, so the app builds without it):

```bash
cd rust/photocleaner-core
cargo fmt --check && cargo clippy && cargo test
```

## Repo layout

```
android/   the app (Kotlin + Jetpack Compose)
rust/      the analysis core (hashing, scoring, flags, personalization)
docs/      design specs and notes
```

App-level details: [`android/README.md`](android/README.md) ·
full architecture: [`AGENTS.md`](AGENTS.md)
