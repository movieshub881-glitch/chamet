# ChametAutoLogger

Native Kotlin Android app (`minSdk 26`, `targetSdk 34`) for capturing live race screens over games, running on-device Google ML Kit OCR, predicting race winners with a multi-factor weighted AI scoring engine inside a floating overlay window, and logging race history locally with Room.

## Features

1. **Floating Overlay Bubble (`SYSTEM_ALERT_WINDOW`)**: Draggable bubble and expandable HUD panel staying on top of games.
2. **MediaProjection Screen Capture**: Capture on-demand by tapping the floating bubble or enable **Auto-Capture every 3 seconds**.
3. **On-Device ML Kit OCR (`com.google.mlkit:text-recognition`)**:
   - Track types: `HIGH`, `EXP`, `DIRT`, `DESS`, `BUMPY`, `POT`
   - Track slots: `1`, `2`, `3`
   - Vehicles: `MOTOR`, `CAR`, `SPORT`, `ATV`, `ORV`, `SUV`, `STOCK`, `MONSTER`, `SUPER`
   - Winner text at race end
4. **Local Room Database**: Stores exact Date & Time timestamp, Track + Slot, 3-car lineup, and Winner.
5. **Multi-Factor Weighted AI Scoring Engine**: Combines Track Affinity (32%), Track+Slot Bayesian Historical Win Rate (28%), Recent Global Momentum (18%), Slot & Head-to-Head Matchup Edge (12%), and Base Class Rating (10%) with temperature-scaled softmax probabilities displayed directly inside the floating overlay window.
6. **History Screen**: Displays logged records in clean copyable text format with **Copy All** and **Clear All** actions.
7. **GitHub Actions CI**: Automated Gradle test & debug APK build in `.github/workflows/build-apk.yml`.

## Build Locally

```bash
./gradlew testDebugUnitTest assembleDebug
```

Debug APK output:
`app/build/outputs/apk/debug/app-debug.apk`
