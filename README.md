# ChametAutoLogger

Native Kotlin Android app (`minSdk 26`, `targetSdk 34`) for capturing live race screens over games, running spatially-mapped on-device ML Kit OCR, predicting race winners with an Adaptive Self-Learning 6-Factor AI Engine, and logging race history locally with Room.

## Features

1. **Floating Overlay Bubble & Expandable HUD (`SYSTEM_ALERT_WINDOW`)**:
   - Unobtrusive draggable bubble over games.
   - Live AI Accuracy %, Streak, and Evaluated Count bar.
   - 1-tap manual override chips for Track, Slot, and each of the 3 cars.
   - Predicted winner badge, calibrated probability bars, signal reasons, and 3 Quick-Save Winner buttons (`[WIN CAR 1]`, `[WIN CAR 2]`, `[WIN CAR 3]`).
   - Built-in OCR Debug toggle displaying raw OCR text vs. matched Track + Slot + Vehicles.
2. **In-Memory MediaProjection Screen Capture**:
   - Capture on-demand (2-frame burst) when tapping the bubble or enable **Auto-Capture every 3 seconds**.
   - Crops system status/navigation bars, applies subtle contrast pre-processing, and immediately recycles all `Bitmap` objects in memory (`bitmap.recycle()`) with zero internal storage bloat.
3. **Robust Spatial & Fuzzy ML Kit OCR**:
   - Sorts `textBlock.boundingBox` and `element.boundingBox` top-to-bottom and left-to-right to map tracks and vehicles to horizontal slots (`Slot 1`, `Slot 2`, `Slot 3`).
   - OCR-aware Levenshtein distance fuzzy matching (`HlGH`, `0IRT`, `DE5S`, `P0T`, `M0NSTER`, etc.) for all 6 Tracks (`HIGH`, `EXP`, `DIRT`, `DESS`, `BUMPY`, `POT`) and 9 Vehicles (`MOTOR`, `CAR`, `SPORT`, `ATV`, `ORV`, `SUV`, `STOCK`, `MONSTER`, `SUPER`).
   - 2-frame consensus voting buffer eliminates flickering false detections.
4. **Adaptive Self-Learning 6-Factor AI Engine (`updateAIBrain`)**:
   - 6 dynamic weights normalized to `100.0%` (defaults: `EXACT 40%`, `SLOT 24%`, `TRACK 16%`, `H2H 8%`, `FORM 7%`, `POS 5%`).
   - Online learning (`lr = 1.2`, minimum floor `2.0%`) adjusts factor weights after every logged race and persists learned state in Room (`ai_brain_state`).
5. **Enhanced History & Export Screen**:
   - 2x3 Self-Learned Weights grid (`EXACT`, `SLOT`, `TRACK`, `H2H`, `FORM`, `POS`) + live accuracy summary.
   - **Copy All as Text** exports summary header + learned weights + timestamped records.
   - **Reset AI Brain & Data** clears race logs and restores default weights with confirmation.
6. **GitHub Actions CI**: Automated Gradle test & debug APK build in `.github/workflows/build-apk.yml`.

## Build Locally

```bash
./gradlew testDebugUnitTest assembleDebug
```
