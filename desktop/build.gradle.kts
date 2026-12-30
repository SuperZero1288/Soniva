import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    id("org.jetbrains.kotlin.jvm")
    application
}

val sonivaVersion = System.getenv("SONIVA_VERSION")?.takeIf { it.isNotBlank() } ?: "00.01.000-beta.1"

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

sourceSets {
    main {
        if (isWindowsHost) resources.srcDir(winGenResDir)
    }
}

tasks.named("processResources") {
    if (isWindowsHost) {
        dependsOn(compileWinDecoder)
    }
}

application {
    mainClass.set("app.soniva.desktop.EngineMainKt")
}

dependencies {
    implementation(project(":core"))
    implementation("org.json:json:20231013")
    testImplementation("junit:junit:4.13.2")
}

// Strict runtime engine JAR allowlist (zero Compose/Skiko/AWT/compile-only annotation bloat)
val prepareEngineLibs = tasks.register<Sync>("prepareEngineLibs") {
    dependsOn(tasks.jar)
    from(tasks.jar)
    from(configurations.runtimeClasspath) {
        include(
            "core.jar",
            "core-*.jar",
            "kotlin-stdlib-2.*.jar",
            "json-*.jar",
            "okhttp-*.jar",
            "okio-*.jar",
        )
        exclude(
            "core-common-*.jar",
            "kotlin-stdlib-jdk*.jar",
            "annotations-*.jar",
        )
    }
    into(layout.buildDirectory.dir("engine-libs"))
}

// Build native GPU Flutter Desktop frontend (Windows Direct3D/ANGLE, Linux GTK3/Wayland/X11, macOS Metal)
val buildFlutterUi = tasks.register<Exec>("buildFlutterUi") {
    val uiDir = file("ui-flutter")
    workingDir = uiDir
    val flutterBin = sequenceOf(
        System.getenv("FLUTTER_ROOT")?.takeIf { it.isNotBlank() }?.let { File(it, "bin/" + if (isWindowsHost) "flutter.bat" else "flutter") },
        File("C:/src/flutter/bin/" + if (isWindowsHost) "flutter.bat" else "flutter"),
        File(System.getProperty("user.home"), "flutter/bin/" + if (isWindowsHost) "flutter.bat" else "flutter"),
        File(if (isWindowsHost) "flutter.bat" else "flutter"),
    ).filterNotNull().firstOrNull { it.isFile }?.absolutePath ?: if (isWindowsHost) "flutter.bat" else "flutter"
    val target = when {
        isWindowsHost -> "windows"
        System.getProperty("os.name").lowercase().contains("mac") -> "macos"
        else -> "linux"
    }
    commandLine(
        flutterBin, "build", target, "--release",
        "--tree-shake-icons",
        "--split-debug-info=build/debug-symbols",
    )
}

// Self-contained native app-image: Flutter GPU UI bundle + minimal headless engine JARs + trimmed jlink JRE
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

        // 2) Minimal headless JVM engine JARs (~3 MB total)
        val outEngine = File(appDir, "engine").apply { mkdirs() }
        engineLibsDir.listFiles { f -> f.isFile && f.extension == "jar" }?.forEach { jar ->
            jar.copyTo(File(outEngine, jar.name), overwrite = true)
        }

        // 3) Minimal headless jlink runtime (drops unused java.net.http & java.management; zip-9 max compression)
        val runtimeDir = File(appDir, "runtime")
        val proc = ProcessBuilder(
            jlinkBin,
            "--add-modules", "java.base,java.logging,java.desktop,jdk.httpserver,jdk.crypto.ec",
            "--strip-debug",
            "--no-header-files",
            "--no-man-pages",
            "--compress=zip-9",
            "--output", runtimeDir.absolutePath,
        ).inheritIO().start()
        val rc = proc.waitFor()
        if (rc != 0) error("jlink failed with exit code $rc")

        // Prune dead SDK/linker/CLI artifacts never used by the headless engine at runtime (~1.6 MB saved)
        listOf(
            "lib/jvm.lib",
            "lib/jawt.lib",
            "lib/jrt-fs.jar",
            "bin/javaw.exe",
            "bin/keytool.exe",
            "bin/jwebserver.exe",
            "bin/splashscreen.dll",
        ).forEach { rel ->
            File(runtimeDir, rel).delete()
        }
    }
}

// Custom GPU-accelerated WPF Windows single-EXE installer (LZX:21 solid payload, WM-immune, update/downgrade/uninstall)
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
