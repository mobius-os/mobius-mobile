plugins {
    // this is necessary to avoid the plugins to be loaded multiple times
    // in each subproject's classloader
    alias(libs.plugins.androidApplication) apply false
    alias(libs.plugins.androidLint) apply false
    alias(libs.plugins.androidMultiplatformLibrary) apply false
    alias(libs.plugins.composeMultiplatform) apply false
    alias(libs.plugins.composeCompiler) apply false
    alias(libs.plugins.kotlinMultiplatform) apply false
    alias(libs.plugins.kotlinSerialization) apply false
    alias(libs.plugins.googleServices) apply false
    alias(libs.plugins.spotless)
}

// ktlint formatting for all Kotlin sources (every source set, including iosMain) and build scripts.
// Rules are configured in .editorconfig. The trailing-comma settings are repeated here because
// ktlint doesn't pick them up from .editorconfig when run through Spotless; .editorconfig keeps
// them for the IDE formatter.
spotless {
    kotlin {
        target("**/src/**/*.kt")
        targetExclude("**/build/**")
        ktlint(libs.versions.ktlint.get())
            .setEditorConfigPath(rootProject.file(".editorconfig"))
            .editorConfigOverride(
                mapOf(
                    "ij_kotlin_allow_trailing_comma" to true,
                    "ij_kotlin_allow_trailing_comma_on_call_site" to true,
                ),
            )
    }
    kotlinGradle {
        target("*.gradle.kts", "*/*.gradle.kts")
        ktlint(libs.versions.ktlint.get())
            .setEditorConfigPath(rootProject.file(".editorconfig"))
            .editorConfigOverride(
                mapOf(
                    "ij_kotlin_allow_trailing_comma" to true,
                    "ij_kotlin_allow_trailing_comma_on_call_site" to true,
                ),
            )
    }
}

// Store listing text in fastlane/metadata (see storeScreenshots in :shared for the images): every
// file must be there, not empty and within the store's character limit.
val verifyStoreListing by tasks.registering {
    group = "verification"
    description = "Checks the store listing text in fastlane/metadata against the store limits."
    val metadata = layout.projectDirectory.dir("fastlane/metadata")
    inputs.dir(metadata)
    val limits = mapOf(
        "android/en-US/title.txt" to 30,
        "android/en-US/short_description.txt" to 80,
        "android/en-US/full_description.txt" to 4000,
        "android/en-US/changelogs/1.txt" to 500,
        "android/en-US/video.txt" to 255,
        "ios/en-US/name.txt" to 30,
        "ios/en-US/subtitle.txt" to 30,
        "ios/en-US/description.txt" to 4000,
        "ios/en-US/keywords.txt" to 100,
        "ios/en-US/promotional_text.txt" to 170,
        "ios/en-US/release_notes.txt" to 4000,
        "ios/en-US/marketing_url.txt" to 255,
        "ios/en-US/support_url.txt" to 255,
        "ios/en-US/privacy_url.txt" to 255,
    )
    doLast {
        val problems = limits.mapNotNull { (path, limit) ->
            val file = metadata.file(path).asFile
            val text = if (file.exists()) file.readText().trim() else null
            // Stores count characters, not UTF-16 units.
            val length = text?.codePointCount(0, text.length) ?: 0
            when {
                text == null -> "$path is missing"

                text.isEmpty() -> "$path is empty"

                length > limit -> "$path is $length characters, the limit is $limit"

                path.endsWith(
                    "keywords.txt",
                ) && ", " in text -> "$path has spaces after commas, which count toward the limit"

                else -> null
            }
        }
        check(problems.isEmpty()) { "Store listing problems:\n" + problems.joinToString("\n") { "  $it" } }
    }
}

tasks.named("check") { dependsOn(verifyStoreListing) }
