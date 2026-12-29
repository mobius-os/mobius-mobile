import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidMultiplatformLibrary)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.kotlinSerialization)
    alias(libs.plugins.androidLint)
    alias(libs.plugins.roborazzi)
}

kotlin {
    listOf(
        iosArm64(),
        iosSimulatorArm64(),
    ).forEach { iosTarget ->
        iosTarget.binaries.framework {
            baseName = "Shared"
            isStatic = true
        }
    }

    android {
        namespace = "you.mobius.app.shared"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()

        compilerOptions {
            jvmTarget = JvmTarget.JVM_11
        }
        androidResources {
            enable = true
        }
        lint {
            abortOnError = true
        }
        withHostTest {
            isIncludeAndroidResources = true
        }
        withDeviceTestBuilder {
            sourceSetTreeName = "test"
        }.configure {
            instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        }
    }

    sourceSets {
        androidMain.dependencies {
            implementation(libs.compose.uiToolingPreview)
            implementation(libs.compose.uiTooling)
            implementation(libs.androidx.activity.compose)
            implementation(libs.androidx.webkit)
            implementation(libs.androidx.browser)
            implementation(libs.ktor.client.android)
        }
        commonMain.dependencies {
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.compose.ui)
            implementation(libs.compose.uiToolingPreview)
            implementation(libs.compose.components.resources)
            implementation(libs.androidx.lifecycle.runtimeCompose)
            implementation(libs.ktor.client.core)
            implementation(libs.kotlinx.serialization.json)
        }
        iosMain.dependencies {
            implementation(libs.ktor.client.darwin)
        }
        getByName("androidHostTest").dependencies {
            implementation(libs.junit)
            implementation(libs.robolectric)
            implementation(libs.roborazzi)
            implementation(libs.roborazzi.compose)
            implementation(libs.compose.uiTestJunit4)
        }
        // Tests on a device or emulator (connectedAndroidDeviceTest), for what only a real WebView does.
        getByName("androidDeviceTest").dependencies {
            implementation(libs.junit)
            implementation(libs.androidx.test.runner)
            implementation(libs.androidx.test.ext.junit)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
            implementation(libs.ktor.client.mock)
        }
    }
}

// The app's text is in src/commonMain/composeResources/values/strings.xml, with translations in
// values-<language> folders next to it; the screens read it through the generated Res class.
compose.resources {
    packageOfResClass = "you.mobius.app.resources"
}

dependencies {
    androidRuntimeClasspath(libs.compose.uiTooling)
}

// Store screenshots (StoreScreenshots.kt) are recorded into the build folder and then copied to the
// fastlane folders, where Play and App Store uploads expect them.
roborazzi {
    outputDir.set(layout.buildDirectory.dir("store-screenshots"))
}

// Start each render from an empty folder, so a renamed or removed shot doesn't reach fastlane again.
val storeScreenshotTests = tasks.withType<Test>().matching { it.name == "testAndroidHostTest" }
storeScreenshotTests.configureEach {
    val recorded = layout.buildDirectory.dir("store-screenshots")
    doFirst { recorded.get().asFile.deleteRecursively() }
}

// The workspace's web screens can't be rendered, so scripts/capture-web-screens.sh captures them from
// a running emulator and simulator; then the store screenshots are recorded with them.
// -Pplatform=android or -Pplatform=ios captures only that one.
val captureWebScreens = tasks.register<Exec>("captureWebScreens") {
    group = "store"
    description = "Captures the web screens from a running emulator and simulator, then updates the store screenshots."
    workingDir = rootProject.projectDir
    commandLine("scripts/capture-web-screens.sh", providers.gradleProperty("platform").getOrElse("all"))
    environment("ADB", androidComponents.sdkComponents.adb.get().asFile.path)
    // The script would otherwise run Gradle itself to update the store screenshots.
    environment("STORE_SCREENSHOTS", "skip")
    finalizedBy("storeScreenshots")
}
storeScreenshotTests.configureEach { mustRunAfter(captureWebScreens) }

tasks.register<Sync>("storeScreenshots") {
    group = "store"
    description = "Records the store screenshots and copies them to the fastlane folders."
    dependsOn("recordRoborazziAndroidHostTest")
    val recorded = layout.buildDirectory.dir("store-screenshots")
    val fastlane = rootProject.layout.projectDirectory.dir("fastlane")
    from(recorded)
    into(fastlane)
    eachFile {
        val (store, name) = file.name.removeSuffix(".png").split("_", limit = 2)
        path = when (store) {
            "android" -> if (name == "featureGraphic") {
                "metadata/android/en-US/images/featureGraphic.png"
            } else {
                "metadata/android/en-US/images/phoneScreenshots/$name.png"
            }

            else -> "screenshots/ios/en-US/$name.png"
        }
    }
    includeEmptyDirs = false
    // Sync would delete the hand-written listing text and the Play icon, so only the screenshots
    // and the feature graphic are its own.
    preserve {
        include("**")
        exclude(
            "metadata/android/en-US/images/phoneScreenshots/**",
            "metadata/android/en-US/images/featureGraphic.png",
            "screenshots/**",
        )
    }
    // App Store Connect refuses images with an alpha channel, which Roborazzi always writes.
    val iosScreenshots = fastlane.dir("screenshots/ios/en-US").asFile
    doLast {
        iosScreenshots.listFiles { file -> file.extension == "png" }.orEmpty().forEach { file ->
            val image = ImageIO.read(file)
            val opaque = BufferedImage(
                image.width,
                image.height,
                BufferedImage.TYPE_INT_RGB,
            )
            opaque.createGraphics().apply {
                drawImage(image, 0, 0, null)
                dispose()
            }
            ImageIO.write(opaque, "png", file)
        }
    }
}
