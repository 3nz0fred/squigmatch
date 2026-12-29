// SquigMatch for Android: a Jetpack Compose interface on the same Python engine as the PC app (via Chaquopy).
//
//     cd android && ./gradlew assembleDebug        -> app/build/outputs/apk/debug/app-debug.apk
//
// The version comes from squigmatch/__init__.py (packaging/release.py keeps that up to date), and the engine's
// Python files are copied in from the repository at build time, so there is only one copy of each.

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.chaquopy)
}

val repoRoot: File = rootProject.projectDir.parentFile

/** "7.4.0" from squigmatch/__init__.py. */
val appVersion: String = Regex("""__version__ = "([^"]+)"""")
    .find(repoRoot.resolve("squigmatch/__init__.py").readText())!!.groupValues[1]

/**
 * 7.4.0 -> 7040000, the same scheme the Briefcase builds used, so updates install over them.
 * A beta sits just below its stable release: 8.2.0-beta.3 -> 8019903 (above 8.1.0 = 8010000, below 8.2.0 = 8020000).
 */
val appVersionCode: Int = Regex("""^(\d+)\.(\d+)\.(\d+)(?:-beta\.([1-9]\d*))?$""").find(appVersion)!!.let { m ->
    val (a, b, c) = m.groupValues.subList(1, 4).map { it.toInt() }
    val beta = m.groupValues[4].takeIf { it.isNotEmpty() }?.toInt()
    a * 1_000_000 + b * 10_000 + c * 100 - (if (beta != null) 100 - beta else 0)
}

android {
    namespace = "app.squigmatch.android"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        // Same id as the earlier (Toga) app. Since 8.5 the signing key is private, so a build signed with the old
        // public debug key cannot be updated in place: those users uninstall and reinstall once.
        applicationId = "app.squigmatch.squigmatch_mobile"
        minSdk = 24
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersion
        // -PtestBuild: a build to try on a phone. It installs beside the published app, under its own name and with
        // its own data, because a local build has another signature and could only replace the app after an uninstall.
        val testBuild = providers.gradleProperty("testBuild").isPresent
        if (testBuild) applicationIdSuffix = ".test"
        manifestPlaceholders["appLabel"] = if (testBuild) "SquigMatch Test" else "SquigMatch"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }

    // Release builds are signed with the private SquigMatch key, which never lives in the repository: the release
    // workflow unpacks it from a GitHub secret and passes its path and password in these variables. A local build
    // without them is signed with this machine's own debug key (fine for testing, never published).
    val releaseKeystore = System.getenv("SQUIGMATCH_KEYSTORE")?.takeIf { it.isNotBlank() }?.let { file(it) }
    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = releaseKeystore
                storePassword = System.getenv("SQUIGMATCH_KEYSTORE_PASSWORD")
                keyAlias = "squigmatch"
                keyPassword = System.getenv("SQUIGMATCH_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false   // Chaquopy reaches Kotlin/Java classes by name; R8 needs keep rules first
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    buildFeatures { compose = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    testOptions { unitTests.all { it.useJUnitPlatform() } }
}

// ---- the Python engine
val pythonSrc = layout.buildDirectory.dir("python-src")

val syncEngine = tasks.register<Sync>("syncEngine") {
    description = "Copies the matching engine (no PC interface) into the app's Python sources."
    into(pythonSrc)
    from(repoRoot.resolve("squigmatch")) {
        into("squigmatch")
        exclude("ui/**", "audio.py", "__main__.py", "**/__pycache__/**")
    }
    from(repoRoot.resolve("squigmatch_mobile")) {
        into("squigmatch_mobile")
        include("__init__.py", "session.py", "bridge.py")
    }
}

chaquopy {
    defaultConfig {
        version = "3.10"   // Chaquopy publishes scipy (1.8.1) for Python 3.10 only
        pip {
            install("numpy==1.23.3")
            install("scipy==1.8.1")
            install("requests>=2.31,<3")
        }
    }
    sourceSets {
        getByName("main") { srcDir(pythonSrc) }
    }
}

tasks.configureEach {
    if (name.startsWith("merge") && name.endsWith("PythonSources")) dependsOn(syncEngine)
}

// The colour presets and style values are shared with the PC app: squigmatch/data/themes.json and styles.json are packed into the app's assets.
val themeAssets = layout.buildDirectory.dir("generated/theme-assets")
val syncThemes = tasks.register<Sync>("syncThemes") {
    description = "Copies the shared colour-theme presets, style values and EQ shapes into the app's assets."
    from(repoRoot.resolve("squigmatch/data/themes.json"), repoRoot.resolve("squigmatch/data/styles.json"), repoRoot.resolve("squigmatch/data/eq_shapes.json"))
    into(themeAssets)
}
android.sourceSets.getByName("main").assets.srcDir(themeAssets.get().asFile)
tasks.configureEach {
    // Everything that reads the app's assets (merge, lint, and the release-only lint-vital model task, which
    // doesn't start with "lint") must run after the copy, or Gradle refuses the build.
    if (name.startsWith("merge") && name.endsWith("Assets")) dependsOn(syncThemes)
    if (name.contains("lint", ignoreCase = true)) dependsOn(syncThemes)
}

dependencies {
    implementation(project(":shared"))
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.haze)
    implementation(libs.haze.blur)
    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}
