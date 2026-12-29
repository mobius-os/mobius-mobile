# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Overview

Kotlin Multiplatform + Compose Multiplatform app targeting Android and iOS (no desktop/JVM target is configured, despite the README mentioning `jvmMain`). Package: `you.mobius.app`. Versions are centralized in `gradle/libs.versions.toml`.

## Commands

- Build Android debug APK: `./gradlew :androidApp:assembleDebug`
- Staging app (talks to `staging.mobius.you`, installs next to the production app as "Möbius Staging"): Android `./gradlew :androidApp:assembleStaging` (`staging` build type, app ID `you.mobius.app.staging`, debuggable, debug-signed; built by `check`); iOS the "iosApp Staging" scheme (`Staging` configuration, `iosApp/Configuration/Staging.xcconfig`, `AppIcon-Staging`). The apps pick the server through `MobiusEnvironment` (shared code), set at launch from `BuildConfig.STAGING` / the `MobiusEnvironment` Info.plist key; its sign-in redirect scheme is `you.mobius.app.staging`. Staging push needs its own Firebase config (`androidApp/src/staging/google-services.json`); without it the staging build has no push.
- Build the Google Play bundle: `./gradlew :androidApp:bundleRelease` → `androidApp/build/outputs/bundle/release/androidApp-release.aab`. It is signed with the upload key from the git-ignored `keystore.properties` at the repo root (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`; `storeFile` is relative to the repo root or absolute); without that file the bundle is unsigned. Raise `versionCode` in `androidApp/build.gradle.kts` before every upload.
- Android/host tests: `./gradlew :shared:testAndroidHostTest`
- iOS simulator tests: `./gradlew :shared:iosSimulatorArm64Test`
- Single test: `./gradlew :shared:testAndroidHostTest --tests "you.mobius.app.SharedCommonTest"` (append `.methodName` for one method)
- iOS app: open `iosApp/` in Xcode 26.2 or later (Firebase's minimum; CI selects 26.3) and run (it links the static `Shared` framework built from `:shared`). Schemes: "iosApp" (Debug/Release, production) and "iosApp Staging". iPhone only. iOS push uses FirebaseMessaging (Swift package); the "Copy Firebase Config" build phase copies `iosApp/Firebase/GoogleService-Info.plist` (production) or `GoogleService-Info-Staging.plist` into the app, and without it the build has no push (see `iosApp/Firebase/README.md`). Declare any new required-reason API (UserDefaults, file timestamps, …) in `iosApp/iosApp/PrivacyInfo.xcprivacy`.

- Format check / auto-fix (ktlint via Spotless, all Kotlin incl. `iosMain` and `.gradle.kts`): `./gradlew spotlessCheck` / `./gradlew spotlessApply`. Rules live in `.editorconfig`; the trailing-comma settings are also passed in the root `build.gradle.kts` because ktlint ignores them from `.editorconfig` under Spotless.
- Android Lint (`androidApp` + `:shared` via `checkDependencies`): `./gradlew :androidApp:lint` → `androidApp/build/reports/lint-results-debug.html`. Lint can't see `iosMain`.
- Everything (formatting, lint, tests, store listing check): `./gradlew check`

## Store listing

- Text lives in `fastlane/metadata/android/en-US/` and `fastlane/metadata/ios/en-US/` (fastlane `supply`/`deliver` layout, not uploaded yet). `./gradlew verifyStoreListing` checks that each file exists and is within the store's limit (part of `check`).
- Screenshots: `./gradlew :shared:storeScreenshots` renders the native screens with Roborazzi/Robolectric (`shared/src/androidHostTest/.../StoreScreenshots.kt`, framed by `StoreFrame.kt`) and writes them into `fastlane/metadata/android/en-US/images/` (1080×1920 + 1024×500 feature graphic) and `fastlane/screenshots/ios/en-US/` (1290×2796, and 1206×2622 as `*_medium.png`; without alpha, which App Store Connect refuses). To add one, add a `StoreShot` to `Shots`. The web content (WebContainer) can't be rendered this way: `./gradlew captureWebScreens [-Pplatform=android|ios]` (runs `scripts/capture-web-screens.sh`, which also works on its own) captures it from a running emulator and simulator (signed in; needs adb and AXe) by tapping fixed positions (listed at the top of the script; update them when the device or the workspace's side menu changes), then regenerates the store images. Capture only from a workspace with nothing but sample chats: the menu shows every recent chat title, and it goes into the store listings. The iOS menu and store captures are edited by hand (sample chat titles; no "App Store" title) and a new capture overwrites them, so remove the "App Store" title again until the store is renamed in the workspace. Capturing is switched off for both platforms (`ANDROID_POSITIONS_CURRENT`, `IOS_POSITIONS_CURRENT` in the script) until the positions and the iOS crop are measured again. By hand: capture it on an emulator (`adb exec-out screencap -p`) or simulator (`xcrun simctl io booted screenshot`), crop off the status bar and navigation bar / home indicator, save it as `shared/src/androidHostTest/resources/store/<android|ios>_<name>.png` and show it with `WebCapture("<name>.png")` (iOS falls back to the Android capture). To navigate: `adb shell input tap x y` (pixels) on Android; on iOS, AXe `axe tap -x … -y … --tap-style physical --udid …` (points; the web view ignores the default tap style, and its elements aren't in the accessibility tree, so `--label` doesn't find them).
## Architecture

Three modules/projects:

- `:shared` — Kotlin Multiplatform library (`com.android.kotlin.multiplatform.library` plugin, AGP 9). Holds all UI (Compose) and logic. Source sets: `commonMain` (`App.kt` root composable, screens, account/sign-in logic), `androidMain` / `iosMain` (`*.android.kt` / `*.ios.kt` actuals; `iosMain/MainViewController.kt` exposes the Compose UI to iOS), plus `commonTest` (run on both platforms by the test tasks). Android config uses the `android { }` block inside `kotlin { }` (new KMP-library DSL), not a top-level `android` block.
- `:androidApp` — thin Android application; `MainActivity` hosts the shared `App()`. Only this module uses `com.android.application`.
- `iosApp/` — Xcode project (SwiftUI entry `iOSApp.swift`/`ContentView.swift`) embedding the shared Compose UI via `MainViewController`. Not part of the Gradle build.

Links to shared App Store apps (`https://www.mobius.you/store/<listing>`, `staging.mobius.you` in the staging app) open in the app: Android through the `autoVerify` intent filter, iOS through the associated domains entitlement, both ending in `SharedApp.open` (shared code), which `App.kt` turns into the App Store page of the user's workspace. The phone does so only once mobius.you's `/.well-known/assetlinks.json` or `/.well-known/apple-app-site-association` names this app; `staging.mobius.you` is behind a login, so there the phone can't read them.

New cross-platform code goes in `shared/src/commonMain`; use `expect`/`actual` (as with `SystemBackHandler` in `Platform.kt` or `rememberAuthSheet` in `Account.kt`) for platform-specific APIs. Targets are `iosArm64` and `iosSimulatorArm64` only (no x64 simulator).

On iOS the user agrees to sharing data with AI companies before any workspace opens (`AiConsentScreen`, App Review guideline 5.1.2(i)); `App.kt` checks it in front of the web view, so every way of opening a workspace goes through it. The answer is kept per account (`Account.agreeToAiSharing`). When the screen names more data or companies, change `AI_CONSENT_KEY` so everyone is asked again, and keep it in line with mobius.you/privacy.

User-visible text goes in `shared/src/commonMain/composeResources/values/strings.xml` (Compose Multiplatform resources, read with `stringResource(Res.string.…)`, `Res` in `you.mobius.app.resources`), never as literals in Compose code; translations go in `values-<language>/` next to it. Logic returns types, not text (`AccountError`, `SignOutReason`), and the screens turn them into strings. Exceptions: Android-only text used outside Compose (notification channels in `shared/src/androidMain/res` and `androidApp/src/main/res`), iOS `Info.plist` texts, the dev-only `FakeAuthDialog`, and the server's own error messages (`AccountError.Server`), shown as they are.
