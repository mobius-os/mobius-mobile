import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.composeCompiler)
}

// Firebase is configured from google-services.json, downloaded from the Firebase console; the staging
// build's (another app ID, in its own Firebase project) is src/staging/google-services.json.
// Without it a build still runs, just without push notifications. Either file is enough: the builds
// without theirs skip it (the other file has no client for their app ID, which would fail them).
val productionFirebase = file("google-services.json").exists()
val stagingFirebase = file("src/staging/google-services.json").exists()
if (productionFirebase || stagingFirebase) {
    apply(plugin = libs.plugins.googleServices.get().pluginId)
    tasks.matching { it.name.startsWith("process") && it.name.endsWith("GoogleServices") }.configureEach {
        enabled = if (name == "processStagingGoogleServices") stagingFirebase else productionFirebase
    }
}

// Release signing uses the upload key described in keystore.properties at the repo root
// (storeFile, storePassword, keyAlias, keyPassword; kept out of git).
// Without it release builds are unsigned and Google Play won't accept them.
val keystoreProperties =
    rootProject.file("keystore.properties").takeIf { it.exists() }?.let { file ->
        Properties().apply { file.inputStream().use { load(it) } }
    }

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_11
    }
}
dependencies {
    implementation(project(":shared"))

    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    // Firebase brings in an old Fragment, which breaks registerForActivityResult.
    implementation(libs.androidx.fragment)
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.messaging)

    implementation(libs.compose.uiToolingPreview)
    debugImplementation(libs.compose.uiTooling)
}

android {
    namespace = "you.mobius.app"
    compileSdk = libs.versions.android.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "you.mobius.app"
        minSdk = libs.versions.android.minSdk.get().toInt()
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        versionCode = 10
        versionName = "1.6"
        // Production: the sign-in redirect's scheme (MobiusEnvironment.authScheme) and mobius.you.
        manifestPlaceholders["authScheme"] = "you.mobius.app"
        manifestPlaceholders["linkHost"] = "www.mobius.you"
        buildConfigField("boolean", "STAGING", "false")
    }
    keystoreProperties?.let { props ->
        signingConfigs {
            create("release") {
                storeFile = rootProject.file(props.getProperty("storeFile"))
                storePassword = props.getProperty("storePassword")
                keyAlias = props.getProperty("keyAlias")
                keyPassword = props.getProperty("keyPassword")
            }
        }
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            // R8 shrinks, optimizes and obfuscates the release build (Google Play checks for it).
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        // Talks to staging.mobius.you, installs next to the production app ("Möbius Staging") and goes
        // to testers, not to Google Play. Debuggable and signed with the debug key, like debug.
        create("staging") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".staging"
            versionNameSuffix = "-staging"
            manifestPlaceholders["authScheme"] = "you.mobius.app.staging"
            manifestPlaceholders["linkHost"] = "staging.mobius.you"
            buildConfigField("boolean", "STAGING", "true")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    lint {
        abortOnError = true
        // Also report on :shared, so one run covers the app and the shared code.
        checkDependencies = true
    }
}

// The staging app goes to testers, not through Google Play's checks: build it, so it keeps building.
tasks.named("check") { dependsOn("assembleStaging") }
