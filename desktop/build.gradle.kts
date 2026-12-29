import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
    application
}

val sonivaVersion = "00.01.000-beta.1"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

tasks.withType<KotlinCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

val isWindowsHost = System.getProperty("os.name").lowercase().contains("win")
val winGenResDir = layout.buildDirectory.dir("generated-win-res")

val compileWinDecoder = tasks.register<Exec>("compileWinDecoder") {
    onlyIf { isWindowsHost }
    val csc = File("C:/Windows/Microsoft.NET/Framework64/v4.0.30319/csc.exe")
    val src = file("native/windows/SonivaWinDecoder.cs")
    val outExe = winGenResDir.get().file("bin/soniva-win-dec.exe").asFile
    inputs.file(src)
    outputs.file(outExe)
    doFirst { outExe.parentFile.mkdirs() }
    commandLine(csc.absolutePath, "/nologo", "/optimize+", "/platform:x64", "/target:exe", "/out:${outExe.absolutePath}", src.absolutePath)
}

val compileWinWmHelper = tasks.register<Exec>("compileWinWmHelper") {
    onlyIf { isWindowsHost }
    val csc = File("C:/Windows/Microsoft.NET/Framework64/v4.0.30319/csc.exe")
    val src = file("native/windows/SonivaWinWm.cs")
    val outExe = winGenResDir.get().file("bin/soniva-win-wm.exe").asFile
    inputs.file(src)
    outputs.file(outExe)
    doFirst { outExe.parentFile.mkdirs() }
    commandLine(csc.absolutePath, "/nologo", "/optimize+", "/platform:x64", "/target:exe", "/out:${outExe.absolutePath}", src.absolutePath)
}

sourceSets {
    main {
        // Reuse Android's bundled fonts (Geist / GenZenGothicKai) & SUPERNOVA wordmark PNG with zero duplication.
        resources.srcDir("../app/src/main/assets")
        resources.srcDir("../app/src/main/res/drawable-nodpi")
        if (isWindowsHost) resources.srcDir(winGenResDir)
    }
}

tasks.named("processResources") {
    if (isWindowsHost) {
        dependsOn(compileWinDecoder)
        dependsOn(compileWinWmHelper)
    }
}

application {
    mainClass.set("app.soniva.desktop.EngineMainKt")
}

dependencies {
    implementation(project(":core"))
    implementation("org.json:json:20231013")
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.animation)
    implementation(compose.foundation)
    implementation(compose.ui)
    testImplementation("junit:junit:4.13.2")
}

// Minimal headless JVM engine jars for the native Rust + iced (wgpu) UI (explicit allowlist — zero Compose/Skiko/AWT jars)
val prepareEngineLibs = tasks.register<Sync>("prepareEngineLibs") {
    dependsOn(tasks.jar)
    from(tasks.jar)
    from(configurations.runtimeClasspath) {
        include(
            "core*.jar",
            "kotlin-stdlib*.jar",
            "annotations-*.jar",
            "json-*.jar",
            "okhttp-*.jar",
            "okio-*.jar",
        )
    }
    into(layout.buildDirectory.dir("engine-libs"))
}

// Build native GPU Flutter Desktop frontend (Windows Direct3D/ANGLE, Linux GTK3/Wayland/X11, macOS Metal)
val buildFlutterUi = tasks.register<Exec>("buildFlutterUi") {
    val uiDir = file("ui-flutter")
    workingDir = uiDir
    val flutterBin = sequenceOf(
        File("C:/src/flutter/bin/" + if (isWindowsHost) "flutter.bat" else "flutter"),
        File(System.getProperty("user.home"), "flutter/bin/" + if (isWindowsHost) "flutter.bat" else "flutter"),
        File(if (isWindowsHost) "flutter.bat" else "flutter"),
    ).firstOrNull { it.isFile }?.absolutePath ?: if (isWindowsHost) "flutter.bat" else "flutter"
    val target = when {
        isWindowsHost -> "windows"
        System.getProperty("os.name").lowercase().contains("mac") -> "macos"
        else -> "linux"
    }
    commandLine(flutterBin, "build", target, "--release")
}

// Self-contained native app-image: Flutter GPU UI bundle + minimal headless engine JARs + jlink headless JRE
val packageAppImage = tasks.register("packageAppImage") {
    dependsOn(prepareEngineLibs, buildFlutterUi)
    val javaHome = System.getProperty("java.home")
    val jlinkBin = File(javaHome, "bin/" + if (isWindowsHost) "jlink.exe" else "jlink").absolutePath
    val engineLibsDir = layout.buildDirectory.dir("engine-libs").get().asFile
    val flutterReleaseDir = file("ui-flutter/build/windows/x64/runner/Release")
    val appDir = layout.buildDirectory.dir("dist/app-image/Soniva").get().asFile
    doLast {
        require(flutterReleaseDir.isDirectory && File(flutterReleaseDir, "Soniva.exe").isFile) {
            "Flutter Windows release bundle not found at ${flutterReleaseDir.absolutePath}"
        }
        appDir.deleteRecursively()
        appDir.mkdirs()

        // 1) Native GPU Flutter Windows bundle (Soniva.exe + flutter_windows.dll + data/)
        flutterReleaseDir.copyRecursively(appDir, overwrite = true)

        // 2) Minimal headless JVM engine JARs (~4 MB)
        val outEngine = File(appDir, "engine").apply { mkdirs() }
        engineLibsDir.listFiles { f -> f.isFile && f.extension == "jar" }?.forEach { jar ->
            jar.copyTo(File(outEngine, jar.name), overwrite = true)
        }

        // 3) Minimal headless jlink runtime (javax.sound.sampled + javax.imageio + HttpServer + TLS)
        val runtimeDir = File(appDir, "runtime")
        val proc = ProcessBuilder(
            jlinkBin,
            "--add-modules", "java.base,java.logging,java.desktop,java.net.http,jdk.httpserver,jdk.crypto.ec,java.management",
            "--strip-debug",
            "--no-header-files",
            "--no-man-pages",
            "--compress=zip-6",
            "--output", runtimeDir.absolutePath,
        ).inheritIO().start()
        val rc = proc.waitFor()
        if (rc != 0) error("jlink failed with exit code $rc")
    }
}

// Custom GPU-accelerated WPF Windows single-EXE installer (fixed size, WM-immune, custom chrome, update/downgrade/uninstall)
val buildWindowsInstaller = tasks.register<Exec>("buildWindowsInstaller") {
    dependsOn(packageAppImage)
    val script = file("installer/windows/build_installer.ps1")
    val appImg = layout.buildDirectory.dir("dist/app-image/Soniva").get().asFile
    val outExe = layout.buildDirectory.file("dist/Soniva-$sonivaVersion-windows-x64-setup.exe").get().asFile
    commandLine(
        "powershell.exe",
        "-NoProfile", "-ExecutionPolicy", "Bypass",
        "-File", script.absolutePath,
        "-AppImageDir", appImg.absolutePath,
        "-Version", sonivaVersion,
        "-OutExe", outExe.absolutePath,
    )
}
