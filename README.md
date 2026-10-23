# Möbius

Your apps and AI agents in one self-hosted workspace, now on your phone. The Möbius app opens your existing
workspaces from [mobius.you](https://mobius.you) on Android and iOS.

<p>
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1_start.png" width="160" alt="Start screen">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2_workspaces.png" width="160" alt="Workspaces">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3_workspace.png" width="160" alt="Workspace chat">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4_menu.png" width="160" alt="Side menu">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/5_store.png" width="160" alt="App Store">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/6_files.png" width="160" alt="Files">
</p>

### Project structure

This is a Kotlin Multiplatform project targeting Android, iOS.

* [/iosApp](./iosApp/iosApp) contains an iOS application. Even if you’re sharing your UI with Compose Multiplatform,
  you need this entry point for your iOS app. This is also where you should add SwiftUI code for your project.

* [/shared](./shared/src) is for code that will be shared across your Compose Multiplatform applications.
  It contains several subfolders:
  - [commonMain](./shared/src/commonMain/kotlin) is for code that’s common for all targets.
  - Other folders are for Kotlin code that will be compiled for only the platform indicated in the folder name.
    For example, if you want to use Apple’s CoreCrypto for the iOS part of your Kotlin app,
    the [iosMain](./shared/src/iosMain/kotlin) folder would be the right place for such calls.
    Similarly, if you want to edit the Desktop (JVM) specific part, the [jvmMain](./shared/src/jvmMain/kotlin)
    folder is the appropriate location.

### Running the apps

Use the run configurations provided by the run widget in your IDE's toolbar. You can also use these commands and options:

- Android app: `./gradlew :androidApp:assembleDebug`
- iOS app: open the [/iosApp](./iosApp) directory in Xcode and run it from there.

### Running tests

Use the run button in your IDE's editor gutter, or run tests using Gradle tasks:

- Android tests: `./gradlew :shared:testAndroidHostTest`
- iOS tests: `./gradlew :shared:iosSimulatorArm64Test`

### Store screenshots

The Play Store and App Store screenshots in [/fastlane](./fastlane) are generated, not drawn by hand. Each one is a
screen of the app in a phone frame with a caption, at the sizes the stores require (1080×1920 for Play, 1290×2796
for the App Store, plus Play's 1024×500 feature graphic). They're listed in
[StoreScreenshots.kt](./shared/src/androidHostTest/kotlin/you/mobius/app/StoreScreenshots.kt).

- **Native screens** (start, workspaces, files) are rendered from the Compose code, so they're always up to date:

  ```
  ./gradlew :shared:storeScreenshots
  ```

- **Workspace screens** (chat, side menu, App Store) are web pages inside the app, which can't be rendered that way.
  They're screenshots of the real app, taken on a running Android emulator and iOS simulator and kept in
  [resources/store](./shared/src/androidHostTest/resources/store). Capture them again when the workspace's look
  changes, or before a release, so the store pages show the app as it is:

  ```
  ./gradlew captureWebScreens                      # both platforms
  ./gradlew captureWebScreens -Pplatform=android   # or -Pplatform=ios
  ```

  This relaunches the app on each device, taps through to each screen, captures and crops it, and then updates the
  store screenshots. Before running it:

  - Start an Android emulator (1080×2400) and an iPhone 17 simulator, both with the app installed and signed in to a
    workspace that has a "Habit tracker" chat and the App Store pinned in its side menu.
  - Install [AXe](https://github.com/cameroncooke/AXe), which taps in the iOS simulator:
    `brew install cameroncooke/axe/axe`.

  The taps are at fixed positions for those two devices. If you use other devices, or the side menu changes, a
  capture lands on the wrong screen: update the positions at the top of
  [capture-web-screens.sh](./scripts/capture-web-screens.sh). If a page is still loading in a capture, give it more
  time, e.g. `LOAD_WAIT=12 PAGE_WAIT=6 ./gradlew captureWebScreens`.

Look through the images in [/fastlane](./fastlane) before committing them.

---

Learn more about [Kotlin Multiplatform](https://www.jetbrains.com/help/kotlin-multiplatform-dev/get-started.html)…