import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask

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

val fullVersion: String = Regex("""__version__\s*=\s*"([^"]+)""")
    .find(repoRoot.resolve("squigmatch/__init__.py").readText())?.groupValues?.get(1) ?: "1.0.0"
val desktopVersion: String = fullVersion.substringBefore("-")   // an installer version has numbers only

compose.desktop {
    application {
        mainClass = "app.squigmatch.desktop.MainKt"
        // a bounded heap that gives memory back: the chart and the engine's JSON are the big allocators
        // four visible processors keep the JVM's own pools small; this does not pin the app to four cores or limit the engine
        jvmArgs += listOf("-Xmx256m", "-XX:+UseG1GC", "-XX:ActiveProcessorCount=4", "-XX:G1PeriodicGCInterval=15000")
        if (System.getProperty("os.name").startsWith("Windows")) {
            // Avoid G1 shrinking and regrowing during launch. C1 reduces startup and chart memory.
            // See docs/plans/windows-jvm.md for the measurements and throughput trade-off.
            jvmArgs += listOf("-Xms32m", "-XX:TieredStopAtLevel=1")
        }
        jvmArgs += "-Dsquigmatch.version=$fullVersion"   // betas too: the data folder records which version used it last
        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Exe)
            packageName = "SquigMatch"
            packageVersion = desktopVersion
            description = "SquigMatch — Parametric EQ matching, comparison, editor & hardware PEQ"
            vendor = "SquigMatch"
            // Modules needed by Compose Desktop, Skiko, JNA, and memory/GPU cache hooks.
            modules("java.instrument", "java.management", "jdk.unsupported", "java.prefs")
            // Keep Java Access Bridge available when enabled by the Windows user.
            if (System.getProperty("os.name").startsWith("Windows")) modules("jdk.accessibility")
            appResourcesRootDir.set(layout.projectDirectory.dir("app-resources"))
            windows {
                // the launcher and installer icon; the window and title bar read the same file (AppIcon.kt)
                iconFile.set(project.file("src/desktopMain/resources/squigmatch.ico"))
                menuGroup = "SquigMatch"
                shortcut = true
                perUserInstall = true
                upgradeUuid = "9D8C7A52-4F6B-4E13-9A2B-1C0F3E5D7B91"
            }
        }
    }
}


tasks.withType<Test>().configureEach { useJUnitPlatform() }

// Shrink only the finished Windows image. Compilation, local development and Android use full libraries.
if (System.getProperty("os.name").startsWith("Windows")) {
    val fullIcons = providers.gradleProperty("fullIcons").map { it.toBooleanStrict() }.orElse(false)
    val python = providers.environmentVariable("SQUIGMATCH_BUILD_PYTHON")
    val trimScript = repoRoot.resolve("packaging/trim_preview_icons.py")
    // Native installers otherwise run jpackage independently with the untrimmed classpath.
    tasks.withType<AbstractJPackageTask>().configureEach {
        if (name == "packageMsi" || name == "packageExe") {
            dependsOn("createDistributable")
            appImage.set(layout.buildDirectory.dir("compose/binaries/main/app/SquigMatch"))
        }
    }
    tasks.matching { it.name == "createDistributable" }.configureEach {
        inputs.property("fullIcons", fullIcons)
        inputs.files(trimScript, repoRoot.resolve("packaging/check_preview_notices.py"))
        doLast {
            if (!fullIcons.get()) {
                val command = python.orNull?.let { listOf(it) } ?: listOf("py", "-3.10")
                val process = ProcessBuilder(command + listOf(trimScript.path, "--gradle-image"))
                    .inheritIO().start()
                check(process.waitFor() == 0) { "Could not prepare the Windows icon subset" }
            }
        }
    }
}

// Run the desktop suite against a specific packaged image when requested.
providers.gradleProperty("iconPreview").orNull?.let { image ->
    val subset = repoRoot.resolve(image).resolve("app").canonicalFile
    val replacements = fileTree(subset) { include("material-icons-*.jar") }
    tasks.named<Test>("desktopTest") {
        val original = classpath.filter { it.name.startsWith("material-icons-") }
        classpath = classpath.filter { !it.name.startsWith("material-icons-") } + replacements
        inputs.files(original)
        systemProperty("squigmatch.iconPreview", subset.path)
        doFirst {
            check(original.files.size == 2 && replacements.files.size == 2) { "Expected two Material icon libraries in each set" }
            systemProperty("squigmatch.iconOriginals", original.asPath)
        }
    }
}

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
