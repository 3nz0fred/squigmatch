// Shared Kotlin Multiplatform code: Android plus a desktop JVM target.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

val repoRoot: File = rootProject.projectDir.parentFile

// The colour presets and style values are shared with the PC app and Android: one copy in squigmatch/data, copied into the
// desktop classpath at build time (read back by readBundledText; Android reads them from its assets instead).
val bundledData = layout.buildDirectory.dir("generated/bundled-data")
val syncBundledData = tasks.register<Sync>("syncBundledData") {
    from(repoRoot.resolve("squigmatch/data/themes.json"), repoRoot.resolve("squigmatch/data/styles.json"), repoRoot.resolve("squigmatch/data/eq_shapes.json"))
    into(bundledData)
}

kotlin {
    android {
        namespace = "app.squigmatch.shared"
        compileSdk {
            version = release(37) { minorApiLevel = 2 }
        }
        minSdk = 24
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
    jvm("desktop") {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    sourceSets {
        commonMain.dependencies {
            // their types appear in this module's public API
            api(compose.runtime)
            api(compose.foundation)
            api(compose.material3)
            // the Material Icons Rounded set (the same icons Android used from the AndroidX artifact), for :app and :desktop
            api(compose.materialIconsExtended)
            api(libs.kotlinx.serialization.json)
            api(libs.kotlinx.coroutines.core)
            // the glass material (a blurred, tinted pane over a coloured backdrop) is the same on Android and desktop
            api(libs.haze)
            api(libs.haze.blur)
            // MatchViewModel: a plain ViewModel shared by both apps
            api(libs.lifecycle.viewmodel.kmp)
        }
        val desktopMain by getting {
            resources.srcDir(bundledData)
        }
        val desktopTest by getting {
            dependencies {
                implementation(libs.junit.jupiter)
                runtimeOnly(libs.junit.platform.launcher)
            }
        }
    }
}

tasks.withType<Test>().configureEach { useJUnitPlatform() }

tasks.named("desktopProcessResources") { dependsOn(syncBundledData) }
