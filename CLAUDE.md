# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Overview

Kotlin Multiplatform + Compose Multiplatform app targeting Android and iOS (no desktop/JVM target is configured, despite the README mentioning `jvmMain`). Package: `you.mobius.app`. Versions are centralized in `gradle/libs.versions.toml`.

## Commands

- Build Android debug APK: `./gradlew :androidApp:assembleDebug`
- Android/host tests: `./gradlew :shared:testAndroidHostTest`
- iOS simulator tests: `./gradlew :shared:iosSimulatorArm64Test`
- Single test: `./gradlew :shared:testAndroidHostTest --tests "you.mobius.app.SharedCommonTest"` (append `.methodName` for one method)
- iOS app: open `iosApp/` in Xcode and run (it links the static `Shared` framework built from `:shared`).

- Format check / auto-fix (ktlint via Spotless, all Kotlin incl. `iosMain` and `.gradle.kts`): `./gradlew spotlessCheck` / `./gradlew spotlessApply`. Rules live in `.editorconfig`; the trailing-comma settings are also passed in the root `build.gradle.kts` because ktlint ignores them from `.editorconfig` under Spotless.
- Android Lint (`androidApp` + `:shared` via `checkDependencies`): `./gradlew :androidApp:lint` → `androidApp/build/reports/lint-results-debug.html`. Lint can't see `iosMain`.
- Everything (formatting, lint, tests): `./gradlew check`

## Architecture

Three modules/projects:

- `:shared` — Kotlin Multiplatform library (`com.android.kotlin.multiplatform.library` plugin, AGP 9). Holds all UI (Compose) and logic. Source sets: `commonMain` (`App.kt` root composable, screens, account/sign-in logic), `androidMain` / `iosMain` (`*.android.kt` / `*.ios.kt` actuals; `iosMain/MainViewController.kt` exposes the Compose UI to iOS), plus `commonTest` (run on both platforms by the test tasks). Android config uses the `android { }` block inside `kotlin { }` (new KMP-library DSL), not a top-level `android` block.
- `:androidApp` — thin Android application; `MainActivity` hosts the shared `App()`. Only this module uses `com.android.application`.
- `iosApp/` — Xcode project (SwiftUI entry `iOSApp.swift`/`ContentView.swift`) embedding the shared Compose UI via `MainViewController`. Not part of the Gradle build.

New cross-platform code goes in `shared/src/commonMain`; use `expect`/`actual` (as with `SystemBackHandler` in `Platform.kt` or `rememberAuthSheet` in `Account.kt`) for platform-specific APIs. Targets are `iosArm64` and `iosSimulatorArm64` only (no x64 simulator).
