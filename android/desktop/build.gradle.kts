// SquigMatch for desktop: Compose for Desktop on the shared module.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
}

val repoRoot: File = rootProject.projectDir.parentFile

// The colour presets and style values are shared with the PC app and Android: one copy in squigmatch/data, copied
// into the classpath at build time (read back by readBundledText).
val bundledData = layout.buildDirectory.dir("generated/bundled-data")
val syncBundledData = tasks.register<Sync>("syncBundledData") {
    from(repoRoot.resolve("squigmatch/data/themes.json"), repoRoot.resolve("squigmatch/data/styles.json"))
    into(bundledData)
}

kotlin {
    jvm("desktop")

    sourceSets {
        val desktopMain by getting {
            resources.srcDir(bundledData)
            dependencies {
                implementation(project(":shared"))
                implementation(compose.desktop.currentOs)
                implementation(compose.material3)
            }
        }
    }
}

compose.desktop {
    application {
        mainClass = "app.squigmatch.desktop.MainKt"
    }
}

tasks.named("desktopProcessResources") { dependsOn(syncBundledData) }
