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
    mainClass.set("app.soniva.desktop.MainKt")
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

// Collect runtime jars into build/jpackage-input for cross-platform app-image builds
val prepareJpackageInput = tasks.register<Sync>("prepareJpackageInput") {
    dependsOn(tasks.jar)
    from(tasks.jar)
    from(configurations.runtimeClasspath)
    into(layout.buildDirectory.dir("jpackage-input"))
}

// Self-contained app-image via JDK jlink + jpackage (no MSI)
val packageAppImage = tasks.register<Exec>("packageAppImage") {
    dependsOn(prepareJpackageInput)
    val javaHome = System.getProperty("java.home")
    val isWin = System.getProperty("os.name").lowercase().contains("win")
    val jpackageBin = File(javaHome, "bin/" + if (isWin) "jpackage.exe" else "jpackage").absolutePath
    val inputDir = layout.buildDirectory.dir("jpackage-input").get().asFile
    val outDir = layout.buildDirectory.dir("dist/app-image").get().asFile
    val mainJarName = tasks.jar.get().archiveFileName.get()
    val winIco = file("icons/soniva.ico")
    doFirst {
        outDir.deleteRecursively()
        outDir.mkdirs()
    }
    val cmd = mutableListOf(
        jpackageBin,
        "--type", "app-image",
        "--name", "Soniva",
        "--app-version", "0.1.0",
        "--vendor", "SuperZero1288",
        "--input", inputDir.absolutePath,
        "--main-jar", mainJarName,
        "--main-class", "app.soniva.desktop.MainKt",
        "--dest", outDir.absolutePath,
        "--java-options", "-Xmx512m",
        "--java-options", "-Dskiko.vsync.enabled=true",
    )
    if (isWin && winIco.isFile) {
        cmd += listOf("--icon", winIco.absolutePath)
    }
    commandLine(cmd)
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
