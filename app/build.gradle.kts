import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) {
        keystorePropsFile.inputStream().use { load(it) }
    }
}

/**
 * Year-safe YY.MM.DD.NN versioning matching smart-home-heating (tools/sh_git_version.py):
 * - YY.MM.DD of the latest commit touching app inputs + NN = count of such commits on that day.
 * - Monotonic Android versionCode = YYMMDDNN (e.g. 26.12.27.02 -> 26122702 -> 27010101).
 * - Optional CI override: -PappVersion=26.12.27.02
 */
fun runGit(vararg args: String): String? {
    return try {
        val process = ProcessBuilder(listOf("git") + args)
            .directory(rootProject.projectDir)
            .redirectErrorStream(false)
            .start()
        val output = process.inputStream.bufferedReader().readText().trim()
        if (process.waitFor() == 0) output else null
    } catch (_: Throwable) {
        null
    }
}

val appVersionInputs = arrayOf("app", "build.gradle.kts", "settings.gradle.kts", "gradle")

fun computeGitVersionName(): String {
    val override = (project.findProperty("appVersion") as? String)?.trim()?.removePrefix("v")
    if (!override.isNullOrEmpty()) return override

    val dates = runGit("log", "HEAD", "--format=%cd", "--date=format:%y.%m.%d", "--", *appVersionInputs)
        ?.lines()
        ?.filter { it.isNotBlank() }
        .orEmpty()
    if (dates.isEmpty()) return "00.00.00.00"

    val latestDay = dates.first()
    val countOnDay = dates.takeWhile { it == latestDay }.size
    return "$latestDay.${countOnDay.toString().padStart(2, '0')}"
}

fun computeVersionCodeFromName(verName: String): Int {
    val parts = verName.removePrefix("v").split(".").mapNotNull { it.toIntOrNull() }
    if (parts.size != 4) return 1
    val (yy, mm, dd, nn) = parts
    return yy * 1_000_000 + mm * 10_000 + dd * 100 + nn.coerceIn(0, 99)
}

fun computeGitCommit(): String {
    val head = runGit("rev-parse", "--short=7", "HEAD") ?: return "unknown"
    val dirty = runGit("status", "--porcelain", "--", *appVersionInputs)
    return if (!dirty.isNullOrBlank()) "$head-dirty" else head
}

val computedVersionName = computeGitVersionName()
val computedVersionCode = computeVersionCodeFromName(computedVersionName)
val computedGitCommit = computeGitCommit()
println("[git-version] version=$computedVersionName code=$computedVersionCode commit=$computedGitCommit")

android {
    namespace = "com.carautohotspot.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.carautohotspot.app"
        minSdk = 29
        targetSdk = 35
        versionCode = computedVersionCode
        versionName = computedVersionName
        buildConfigField("String", "GIT_COMMIT", "\"$computedGitCommit\"")
    }

    signingConfigs {
        if (keystorePropsFile.exists()) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (keystorePropsFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
        aidl = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")

    // Optional Shizuku integration for background tethering (Hybrid mode)
    val shizukuVersion = "13.1.5"
    implementation("dev.rikka.shizuku:api:$shizukuVersion")
    implementation("dev.rikka.shizuku:provider:$shizukuVersion")

    // Unit tests
    testImplementation("junit:junit:4.13.2")
}
