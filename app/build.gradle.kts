import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}


// Release signing material lives outside the repository, next to the debug key:
//   $HOME/.android/yaw-world-release.jks    the keystore (alias `yaw-world`)
//   $HOME/.android/yaw-world-release.pass   one line, same value for store and key
// A fresh clone or CI has neither, and must still be able to build, so signing is opt-in by
// existence: no keystore (or no password file) means the release APK comes out unsigned rather
// than the build failing. The password is only ever read from that file, never from the repo.
// `-PyawWorldSigning=disabled` forces the unsigned path (used to exercise it with the key
// still on disk, and to work around a Gradle daemon that was started with a different $HOME).
val signingHome: String = providers.environmentVariable("HOME").orNull
    ?: providers.systemProperty("user.home").get()
val releaseKeystoreFile = File(signingHome, ".android/yaw-world-release.jks")
val releasePasswordFile = File(signingHome, ".android/yaw-world-release.pass")
val releaseSigningEnabled =
    !providers.gradleProperty("yawWorldSigning").orNull.equals("disabled", ignoreCase = true) &&
        releaseKeystoreFile.isFile && releasePasswordFile.isFile

android {
    namespace = "gh.shizkmoon.yawworld"
    compileSdk {
        // 37.1 is a hard requirement of Compose UI 1.13 (aar-metadata: minCompileSdk=37,
        // minCompileMinorSdk=1); a plain compileSdk=37 fails the dependency check.
        version = release(37) { minorApiLevel = 1 }
    }
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "gh.shizkmoon.yawworld"
        minSdk = 26
        targetSdk = 37
        versionCode = 9
        versionName = "0.7.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables { useSupportLibrary = true }

        // Library string resources ship in ~86 languages; this app's own copy is Chinese-only
        // (hardcoded Compose text, three strings here), so keeping just en + zh-rCN collapses
        // resources.arsc from 474 KB to 29 KB. Add a locale here if the UI ever gets translated.
        resourceConfigurations += setOf("en", "zh-rCN")

        // The map is a pure-Compose Canvas (ui/map/RunMapView.kt): the GCJ-02 geometry is drawn
        // through one affine projection, no tile engine and no provider style. AMap's tiles were
        // tried and removed: their style-7 vector layer hides this campus's lake under a park
        // polygon, the satellite layer carries no labels a runner can use mid-run, and neither is
        // a stable contract to depend on.
    }

    signingConfigs {
        if (releaseSigningEnabled) {
            create("release") {
                storeFile = releaseKeystoreFile
                storePassword = releasePasswordFile.readText().trim()
                keyAlias = "yaw-world"
                keyPassword = storePassword
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            // The debug APK also runs R8 (still `isDebuggable=true`): the extended icon pack's
            // unreferenced ~17k icon classes were ~13 MB of the debug dex. Shrink + obfuscate
            // like release so install size stays sane; keep rules live in proguard-rules.pro.
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            ndk {
                abiFilters += setOf("arm64-v8a")
            }
        }
        release {
            // Release minifies too (same keep rules): unminified it shipped at 17.2 MB against
            // the debug APK's 9.2 MB — R8 brings it to 6.2 MB, same dex as debug.
            isMinifyEnabled = true
            // Release and debug ship the same arm64-only set.
            ndk {
                abiFilters += setOf("arm64-v8a")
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

// Unit tests run on the desktop JVM, which has no Android `.so` — but the protocol core
// (https://github.com/demoliisher/yaw-world-protocol, crate name `protocol`) builds the same core as a
// Windows DLL (`cargo build`, GNU toolchain, `target/debug/`). Point the test JVM's
// `java.library.path` at it and `System.loadLibrary("protocol")` succeeds, so `CoreRunPacket`
// (and the packet tests through it) exercise the *real* Rust core instead of a Kotlin oracle. No
// `YAW_WORLD_PROTOCOL_HOME` or no DLL simply leaves the path unchanged and the core falls back to
// answering nothing — tests that require it fail there, which is the honest reading.
android {
    testOptions {
        unitTests.all { test ->
            val dllDir = providers.environmentVariable("YAW_WORLD_PROTOCOL_HOME")
                .orNull?.let { file(it) }?.resolve("target/debug")
            // 第二个原生库（simulator，见 [[cargo-toolchain]] / NativeSimulator.kts）同理：
            // YAW_WORLD_SIMULATOR_HOME 指到它的 checkout，测试 JVM 一起吃 target/debug。
            val simDir = providers.environmentVariable("YAW_WORLD_SIMULATOR_HOME")
                .orNull?.let { file(it) }?.resolve("target/debug")
            val libraryPath = listOfNotNull(dllDir?.takeIf { it.isDirectory }, simDir?.takeIf { it.isDirectory })
                .joinToString(";")
            if (libraryPath.isNotEmpty()) {
                test.systemProperty("java.library.path", libraryPath)
            }
        }
    }
}

// `.so` 不入库，打包前确认它们存在：缺库时立刻失败，而不是静默产出一个启动即
// UnsatisfiedLinkError 的 APK。产物由 CI（.github/workflows/release.yml）或本地按
// AGENTS.md §3.3 用 cargo ndk 编出。只挂在原生库合并任务上，JVM 单元测试不依赖这两个文件。
val checkNativeLibraries by tasks.registering {
    val jniDir = layout.projectDirectory.dir("src/main/jniLibs/arm64-v8a")
    val expected = listOf("libprotocol.so", "libsimulator.so")
    doLast {
        val missing = expected.filterNot { jniDir.file(it).asFile.isFile }
        check(missing.isEmpty()) {
            "缺少原生库 ${missing.joinToString()}：按 AGENTS.md §3.3 用 cargo ndk 编出后放进 ${jniDir.asFile}"
        }
    }
}
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("NativeLibs") }
    .configureEach { dependsOn(checkNativeLibraries) }

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")

    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.webkit:webkit:1.18.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.navigation:navigation-compose:2.10.2")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("com.google.code.gson:gson:2.15.0")
    // No OkHttp: every byte on the wire goes through the Rust core (NativeCore.apiCall), and
    // ApiContractTest bans an own HTTP client in the interface layer.

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")

    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
