// SquigMatch for desktop: Compose for Desktop on the shared module.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
}

val repoRoot: File = rootProject.projectDir.parentFile

kotlin {
    jvm("desktop") {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    sourceSets {
        val desktopMain by getting {
            dependencies {
                implementation(project(":shared"))
                implementation(compose.desktop.currentOs)
                implementation(compose.material3)
                implementation(libs.kotlinx.coroutines.core)
                implementation(libs.kotlinx.coroutines.swing)
                implementation(libs.kotlinx.serialization.json)
                // the native window chrome (Win32 window procedure, DWM): Apache-2.0 (JNA is dual LGPL-2.1 / Apache-2.0)
                implementation(libs.jna)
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
        // a bounded heap that gives memory back: the chart and the engine's JSON are the big allocators
        jvmArgs += listOf("-Xmx512m", "-XX:+UseG1GC", "-XX:G1PeriodicGCInterval=15000")
    }
}


tasks.withType<Test>().configureEach { useJUnitPlatform() }

// Dev helpers: ./gradlew :desktop:renderGallery [-PoutDir=<dir>] (the design-system gallery PNGs) and :desktop:galleryWindow (it live); ./gradlew :desktop:renderScreenshot -PinState=<state.json> -PoutPng=<png> (paths relative to the repo root), and :desktop:bench (timings through the real sidecar).
fun javaExecOn(name: String, main: String, argsList: () -> List<String>) = tasks.register<JavaExec>(name) {
    val comp = kotlin.targets.getByName("desktop").compilations.getByName("main")
    dependsOn("desktopMainClasses")
    classpath = files(comp.output.allOutputs, comp.runtimeDependencyFiles)
    mainClass.set(main)
    workingDir = repoRoot
    doFirst { args(argsList()); listOf("squigmatch.blur", "squigmatch.autoplay").forEach { k -> findProperty(k)?.let { jvmArgs("-D$k=$it") } } }
}
javaExecOn("renderScreenshot", "app.squigmatch.desktop.ScreenshotMain") { listOfNotNull(property("inState").toString(), property("outPng").toString(), findProperty("heightPx")?.toString()) }
javaExecOn("renderGallery", "app.squigmatch.desktop.GalleryMain") { listOfNotNull(findProperty("outDir")?.toString() ?: ".design/overhaul/phase2") }
javaExecOn("galleryWindow", "app.squigmatch.desktop.GalleryWindowMain") { emptyList() }
javaExecOn("bench", "app.squigmatch.desktop.BenchMain") { listOfNotNull(findProperty("benchState")?.toString(), findProperty("benchHome")?.toString()) }

// Dev helper: ./gradlew :desktop:printRunClasspath writes build/run-classpath.txt, to start the real window with plain `java -cp @... app.squigmatch.desktop.MainKt` (and -D flags) for a memory or screenshot run.
tasks.register("printRunClasspath") {
    val comp = kotlin.targets.getByName("desktop").compilations.getByName("main")
    dependsOn("desktopMainClasses")
    val out = layout.buildDirectory.file("run-classpath.txt")
    doLast { out.get().asFile.writeText((comp.output.allOutputs.files + comp.runtimeDependencyFiles!!.files).joinToString(File.pathSeparator)) }
}
