import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val apiBaseUrl = providers.gradleProperty("SPORTS_WORLD_API_BASE_URL")
    .orElse("")
    .get()

// AMap Web service key (REST, not the Android SDK key). Optional: empty means the app reverse
// geocodes through Nominatim only, and `address` stays "" when that fails too. Pass it as
// `-PAMAP_WEB_KEY=...` or in `client/gradle.properties`; it never enters the repo.
val amapWebKey = providers.gradleProperty("AMAP_WEB_KEY")
    .orElse("")
    .get()

// Release signing material lives outside the repository, next to the debug key:
//   $HOME/.android/campusrun-release.jks    the keystore (alias `campusrun`)
//   $HOME/.android/campusrun-release.pass   one line, same value for store and key
// A fresh clone or CI has neither, and must still be able to build, so signing is opt-in by
// existence: no keystore (or no password file) means the release APK comes out unsigned rather
// than the build failing. The password is only ever read from that file, never from the repo.
// `-PcampusrunSigning=disabled` forces the unsigned path (used to exercise it with the key
// still on disk, and to work around a Gradle daemon that was started with a different $HOME).
val signingHome: String = providers.environmentVariable("HOME").orNull
    ?: providers.systemProperty("user.home").get()
val releaseKeystoreFile = File(signingHome, ".android/campusrun-release.jks")
val releasePasswordFile = File(signingHome, ".android/campusrun-release.pass")
val releaseSigningEnabled =
    !providers.gradleProperty("campusrunSigning").orNull.equals("disabled", ignoreCase = true) &&
        releaseKeystoreFile.isFile && releasePasswordFile.isFile

android {
    namespace = "com.campusrun.client"
    compileSdk = 36
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "com.campusrun.client"
        minSdk = 26
        targetSdk = 36
        versionCode = 7
        versionName = "0.5.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables { useSupportLibrary = true }

        // MapLibre ships one libmaplibre.so per ABI (~49 MB for all four):
        // arm64-v8a 13.1 MB, armeabi-v7a 9.5 MB, x86 13.4 MB, x86_64 13.4 MB.
        // x86 is dropped; debug keeps x86_64 for the emulator, release ships phones only.


        buildConfigField(
            "String",
            "SPORTS_WORLD_API_BASE_URL",
            "\"${apiBaseUrl.replace("\\", "\\\\").replace("\"", "\\\"")}\"",
        )
        // A/B switch for the map renderer: true = TextureView, false = SurfaceView. Editing this
        // value and rebuilding is the only way to compare the two on a device — there is no
        // runtime property on Android that reaches the app's JVM (see RunMapView's comment).
        buildConfigField("boolean", "MAP_TEXTURE_MODE", "true")
        buildConfigField(
            "String",
            "AMAP_WEB_KEY",
            "\"${amapWebKey.replace("\\", "\\\\").replace("\"", "\\\"")}\"",
        )
        // The basemap is drawn from OSM geometry (see `CampusRoads`), not fetched as tiles, so
        // there is no provider style to configure. AMap's tiles were tried and removed: their
        // style-7 vector layer hides this campus's lake under a park polygon, the satellite layer
        // carries no labels a runner can use mid-run, and neither is a stable contract to depend on.
    }

    signingConfigs {
        if (releaseSigningEnabled) {
            create("release") {
                storeFile = releaseKeystoreFile
                storePassword = releasePasswordFile.readText().trim()
                keyAlias = "campusrun"
                keyPassword = storePassword
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            ndk {
                abiFilters += setOf("arm64-v8a", "armeabi-v7a", "x86_64")
            }
        }
        release {
            isMinifyEnabled = false
            // Release targets phones only; the emulator x86_64 slice stays in debug.
            ndk {
                abiFilters += setOf("arm64-v8a", "armeabi-v7a")
            }
            // Only set when the keystore exists: without it AGP emits app-release-unsigned.apk,
            // which is what a keystore-less checkout is supposed to produce.
            signingConfig = signingConfigs.findByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

// The three `libcampusrun_core.so` files are checked-in artifacts: nothing in this build compiles
// them, so a stale copy would otherwise sail into the APK unnoticed. `src/main/jniLibs/SHA256SUMS`
// lists the sha256 of each one and this task is the tripwire: a mismatch, a missing file or an
// unlisted ABI fails the build before packaging. Only `libcampusrun_core.so` is checked; other
// libraries that happen to sit in jniLibs locally (libnetseckit, gitignored) are not this repo's
// artifact.
//
// Rebuilding the core stays a manual step:
//   cargo ndk -t arm64-v8a -t armeabi-v7a -t x86_64 -o ../client/app/src/main/jniLibs \
//       build --release --features jni-bridge
// After it, rewrite SHA256SUMS and bump `NativeCore.expectedCoreVersion` to the new
// `campus_version()` string.
val coreLibraryName = "libcampusrun_core.so"
val coreLibsDir = layout.projectDirectory.dir("src/main/jniLibs").asFile
val coreSumsFile = File(coreLibsDir, "SHA256SUMS")
val coreSoFiles = fileTree(coreLibsDir) { include("*/$coreLibraryName") }

fun sha256Of(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(size = 64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

val verifyCoreChecksums = tasks.register("verifyCoreChecksums") {
    group = "verification"
    description = "Compares jniLibs/*/$coreLibraryName against jniLibs/SHA256SUMS."
    inputs.file(coreSumsFile)
    inputs.files(coreSoFiles)
    doLast {
        val listed = LinkedHashMap<String, String>()
        coreSumsFile.readLines().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEach
            val parts = trimmed.split(Regex("\\s+"), limit = 2)
            if (parts.size != 2) {
                throw GradleException("jniLibs/SHA256SUMS: unparsable line: $line")
            }
            // `sha256sum` writes `<hash>  <path>`; a `*` after the separator means binary mode.
            listed[parts[1].removePrefix("*")] = parts[0].lowercase()
        }

        val problems = mutableListOf<String>()
        listed.forEach { (rel, want) ->
            val file = File(coreLibsDir, rel)
            if (!file.isFile) {
                problems += "$rel: listed in SHA256SUMS but missing on disk"
            } else {
                val got = sha256Of(file)
                if (got != want) {
                    problems += "$rel: sha256 mismatch (SHA256SUMS $want, on disk $got)"
                }
            }
        }
        coreSoFiles.files
            .map { it.relativeTo(coreLibsDir).invariantSeparatorsPath }
            .filter { it !in listed.keys }
            .forEach { problems += "$it: present in jniLibs but not listed in SHA256SUMS" }

        if (problems.isNotEmpty()) {
            throw GradleException(
                buildString {
                    appendLine("jniLibs core .so does not match jniLibs/SHA256SUMS:")
                    problems.forEach { appendLine("  - $it") }
                    append(
                        "Rebuild the core, then rewrite SHA256SUMS and NativeCore.expectedCoreVersion " +
                            "(see `.agents/knowledge/core-abi-surface.md`).",
                    )
                },
            )
        }
        logger.lifecycle("verifyCoreChecksums: ${listed.size} core .so match SHA256SUMS")
    }
}

// Packaging must not run on an unverified artifact.
tasks.named("preBuild") { dependsOn(verifyCoreChecksums) }

// Unit tests run on the desktop JVM, which has no Android `.so` — but the same core builds here
// as a Windows DLL (`cargo build` in `core/`, GNU toolchain, `core/target/debug`). Point the
// test JVM's `java.library.path` at it and `System.loadLibrary("campusrun_core")` succeeds, so
// `CoreRunPacket` (and the packet tests through it) exercise the *real* Rust core instead of a
// Kotlin oracle. No DLL simply leaves the path unchanged and the core falls back to answering
// nothing — tests that require it fail there, which is the honest reading.
android {
    testOptions {
        unitTests.all { test ->
            val dllDir = rootProject.file("../core/target/debug")
            if (dllDir.isDirectory) {
                test.systemProperty(
                    "java.library.path",
                    dllDir.absolutePath,
                )
            }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.06.01")

    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.webkit:webkit:1.14.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.2")
    implementation("androidx.navigation:navigation-compose:2.9.5")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3:1.4.0")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("com.google.code.gson:gson:2.13.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Offline renderer: style and every source are built from bundled / cached geometry.
    implementation("org.maplibre.gl:android-sdk:11.13.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")

    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
