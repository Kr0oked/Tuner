# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

Simple tuner app for Android (Kotlin + Jetpack Compose), published on F-Droid and Google Play.
Package: `com.bobek.tuner`.

## Build & Test Commands

```bash
# Unit tests
./gradlew test

# Instrumented tests (requires connected device/emulator)
./gradlew connectedAndroidTest

# Check formatting (spotlessCheck), then run all tests, auto-creating/booting/shutting down a Test_Phone AVD for the
# instrumented ones
bundle exec fastlane android test

# Build debug APK
./gradlew assembleDebug

# Build release APK (requires signing env vars)
bundle exec fastlane android apk

# Run lint
./gradlew lint

# Check / apply formatting via Spotless (configured in the root build.gradle.kts):
# ktfmt (kotlinlang style, 120 columns) + GPL license header (spotless/license-header.txt) for .kt/.kts,
# flexmark for Markdown (except the generated fastlane/README.md),
# trailing whitespace / final newline / no tabs for XML, TOML, properties, fastlane files.
# spotlessCheck also runs as part of ./gradlew check and in the .githooks/pre-commit hook.
./gradlew spotlessCheck
./gradlew spotlessApply

# Enable the versioned git hooks (once per clone); pre-commit aborts on formatting violations
git config core.hooksPath .githooks

# Screenshots via Fastlane; each lane grabs a light (1.png) and dark (2.png) shot
bundle exec fastlane android grab_screens               # creates Screenshots_* AVDs if missing, boots each in turn
bundle exec fastlane android setup_screenshot_emulators # just create any missing Screenshots_* AVDs, without grabbing screenshots
bundle exec fastlane android grab_screen_phone          # requires a connected/already-running device
bundle exec fastlane android grab_screen_seven_inch
bundle exec fastlane android grab_screen_ten_inch

# Regenerate fastlane/metadata/android/*/images/featureGraphic.png from the app icon,
# app/src/main/res/values/colors.xml theme colors, and each locale's translated app name.
# Requires python3-pillow (built with libraqm). Needed fonts are downloaded automatically
# on first run into fastlane/.fonts-cache/ (git-ignored), so a network connection is
# needed the first time only.
bundle exec fastlane android generate_feature_graphics
```

Fastlane release builds require env vars: `KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`.
Google Play deployment additionally requires `ANDROID_JSON_KEY_FILE`.

## Architecture

The app follows MVVM in a single-Activity Compose setup with audio capture running on a background coroutine:

- **`TunerApplication`** — Hilt entry point
- **`MainActivity`** — Single Compose activity; hosts `AppViewModel` and `TunerViewModel`
- **`AppViewModel`** — Night mode preference via `StateFlow`; reads from `SettingsRepository`
- **`TunerViewModel`** — All tuner state via `StateFlow`; manages `AudioRecord` session on an IO coroutine; keeps screen
  on while listening; loaded from `SettingsRepository` on init

### Key Packages

What belongs where, rather than an inventory; a class is named only when it carries a rule worth knowing.

- **`domain/`**: pure-Kotlin pitch detection, unit-testable without Android. `PitchDetector` — YIN algorithm
  (de Cheveigné & Kawahara, 2002) at 44.1kHz PCM FLOAT; `DetectedNote` — note name, octave, frequency, cents
  deviation.
- **`data/`**: immutable preference models, e.g. `AppNightMode`, `PreferenceChoice`.
- **`settings/`**: the `SettingsRepository` interface and its Jetpack DataStore implementation
  (`DataStoreSettingsRepository`, bound in `SettingsModule`); keys live in `PreferenceConstants`. A new setting also
  needs loading and debounced persisting in `AppViewModel` or `TunerViewModel`, a row in `SettingsScreen`, and the
  two test fakes (`AppViewModelTest`, `TunerViewModelTest`).
- **`licenses/`**: `LicenseRepository` reads the app and third-party license texts from `res/raw`.
- **`ui/`**: Compose code, one subpackage per screen (`tuner/`, `settings/`, `licenses/`) plus `theme/`.
  `MainContent` hosts navigation. Follows Material 3 Expressive: secondary screens use a collapsing flexible top app
  bar (`LargeFlexibleTopAppBar` / `MediumFlexibleTopAppBar` with `exitUntilCollapsedScrollBehavior`) and plain
  `ListItem`s, not `SegmentedListItem`; the shared `NavigateBackButton` lives in `AppBars.kt`. Buttons pass
  `shapes = ...Defaults.shapes()`. While no note is detected, the listening state shows `InputLevelIndicator`, a mic
  icon whose halo follows the input level, not a `LoadingIndicator`: the app is ready and waiting for sound, not
  loading. Single-choice options use the selectable `ListItem(selected, onClick)` with a leading
  `RadioButton(onClick = null)`, not hand-rolled `selectable` rows. `*Emphasized` type styles mark focal text only
  (section headers, selected option, current values, the 0¢ target); the note name keeps its custom bold size, which
  is already heavier. The `CentsBarMeter` keeps its no-bounce spring so the needle doesn't overshoot the measured
  cents. Navigation transitions in `MainContent` take their specs from `MaterialTheme.motionScheme`. The XML themes
  inherit from `Theme.Material3Expressive.*`.

### Data Flow

Microphone → `AudioRecord` (IO coroutine in `TunerViewModel`) → `PitchDetector` (YIN) → `FrequencySmoothing` (EMA) →
`NoteConfirmationGate` (3-frame debounce) → `TunerState` `StateFlow` → `TunerScreen`

Settings changes are debounced 1 second before being written to DataStore.

## Tech Stack

- **UI:** Jetpack Compose + Material 3 Expressive (`MaterialExpressiveTheme`, `MotionScheme.expressive()`),
  Navigation Compose
- **DI:** Hilt + KSP
- **Persistence:** DataStore Preferences
- **Audio:** Android `AudioRecord` (PCM FLOAT, 44.1kHz), YIN pitch detection
- **Build:** AGP 9.x, Kotlin 2.x, Java 11 toolchain
- **Testing:** JUnit4, Compose UI Test, kotlinx-coroutines-test, Fastlane Screengrab

## Branch Notes

`master` is the main branch used for releases and PRs.
