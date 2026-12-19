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
                implementation(libs.kotlinx.coroutines.core)
                implementation(libs.kotlinx.coroutines.swing)
                implementation(libs.kotlinx.serialization.json)
            }
        }
        val desktopTest by getting {
            dependencies {
                implementation(libs.junit.jupiter)
                runtimeOnly(libs.junit.platform.launcher)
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

tasks.withType<Test>().configureEach { useJUnitPlatform() }

// Dev helpers: ./gradlew :desktop:renderScreenshot -PinState=<state.json> -PoutPng=<png> (paths relative to the repo root), and :desktop:bench (timings through the real sidecar).
fun javaExecOn(name: String, main: String, argsList: () -> List<String>) = tasks.register<JavaExec>(name) {
    val comp = kotlin.targets.getByName("desktop").compilations.getByName("main")
    dependsOn("desktopMainClasses")
    classpath = files(comp.output.allOutputs, comp.runtimeDependencyFiles)
    mainClass.set(main)
    workingDir = repoRoot
    doFirst { args(argsList()) }
}
javaExecOn("renderScreenshot", "app.squigmatch.desktop.ScreenshotMain") { listOf(property("inState").toString(), property("outPng").toString()) }
javaExecOn("bench", "app.squigmatch.desktop.BenchMain") { listOfNotNull(findProperty("benchState")?.toString(), findProperty("benchHome")?.toString()) }
