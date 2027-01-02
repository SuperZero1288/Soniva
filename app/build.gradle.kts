import java.security.KeyStore
import java.security.MessageDigest

plugins {
    id("com.android.application")
}

// Single source of truth for FORM Versioning Specification (FORM MAJOR.CHANNEL.REVISION[-PATCH])
val formVersionBody = "00.beta.6"
val appVersionCode = 99
val formMatch = Regex("""^([0-9]{2,})\.(beta|rl)\.(0|[1-9][0-9]*)(?:-([1-9][0-9]*))?$""")
    .matchEntire(formVersionBody)
    ?: throw GradleException("Invalid FORM version: $formVersionBody")
val formMajor = formMatch.groupValues[1].toInt()
val formChannel = formMatch.groupValues[2]
val formRevision = formMatch.groupValues[3].toInt()
if (formMajor == 0 && formChannel != "beta") {
    throw GradleException("FORM 00 generation allows beta only: $formVersionBody")
}
if (formMajor == 1 && formChannel == "beta" && formRevision == 0) {
    throw GradleException("FORM 01.beta.0 is forbidden (first MAJOR 01 version is 01.rl.0): $formVersionBody")
}
val formVersionName = "FORM $formVersionBody"
val formReleaseTag = "FORM-$formVersionBody"
val formIsPrerelease = formChannel == "beta"
val formApkName = "Soniva-$formReleaseTag.apk"

val releaseStore = file(
    providers.environmentVariable("SONIVA_KEYSTORE")
        .orElse("${System.getProperty("user.home")}/.android/soniva-release/soniva-release.p12")
        .get()
)
val releasePassword: String? = providers.environmentVariable("SONIVA_KEYSTORE_PASSWORD").orNull
val releaseAlias = "soniva"
val pinnedCertSha256 = "451ca2dc1b9ea4203bdd0e4046fefcbb6758ce20069a7c82d973ce430549a38d"

android {
    namespace = "app.soniva"
    compileSdk = 37

    defaultConfig {
        applicationId = "app.soniva"
        minSdk = 14
        targetSdk = 37
        versionCode = appVersionCode
        versionName = formVersionName
    }

    signingConfigs {
        create("release") {
            storeFile = releaseStore
            storeType = "PKCS12"
            storePassword = releasePassword
            keyAlias = releaseAlias
            keyPassword = releasePassword
            enableV1Signing = true // Android 4.0 through 6
            enableV2Signing = true
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    packaging {
        jniLibs { useLegacyPackaging = true }
    }
}

val verifyReleaseKey = tasks.register("verifySonivaReleaseKey") {
    doLast {
        if (releasePassword.isNullOrEmpty() || !releaseStore.isFile) {
            throw GradleException("Soniva release signing credentials missing. Run .\\tools\\build-soniva-release.ps1 or set SONIVA_KEYSTORE / SONIVA_KEYSTORE_PASSWORD.")
        }
        val ks = KeyStore.getInstance("PKCS12")
        releaseStore.inputStream().use { ks.load(it, releasePassword.toCharArray()) }
        val cert = ks.getCertificate(releaseAlias)
        val actualSha256 = cert?.encoded?.let { enc ->
            MessageDigest.getInstance("SHA-256").digest(enc).joinToString("") { "%02x".format(it) }
        }
        if (!ks.isKeyEntry(releaseAlias) || actualSha256 != pinnedCertSha256) {
            throw GradleException("Keystore does not contain the pinned Soniva release certificate ($pinnedCertSha256).")
        }
    }
}

tasks.matching { it.name in setOf("validateSigningRelease", "packageRelease", "signReleaseBundle") }
    .configureEach { dependsOn(verifyReleaseKey) }

tasks.register("printSonivaReleaseInfo") {
    doLast {
        println(
            """{"version":"$formVersionBody","version_name":"$formVersionName","version_code":$appVersionCode,"tag_name":"$formReleaseTag","name":"Soniva — $formVersionName","prerelease":$formIsPrerelease,"apk":"$formApkName"}"""
        )
    }
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:3.12.13")
    implementation("org.conscrypt:conscrypt-android:2.5.2")
    testImplementation("junit:junit:4.13.2")
}
