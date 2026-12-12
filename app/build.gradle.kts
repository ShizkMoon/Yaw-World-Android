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
    // Only cargo-ndk reads it (the Rust cores below); the same version release.yml installs.
    ndkVersion = "27.2.12479018"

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

// ---- The Rust cores (libprotocol.so, libsimulator.so) ----
//
// Neither library is checked in. Gradle builds each one with cargo-ndk whenever a package
// needs native libs, from the crate's checkout: a sibling of this repository by default, or
// wherever -PyawWorld.protocolHome= / -PyawWorld.simulatorHome= points (CI checks the crates
// out elsewhere). Cargo keeps its incremental cache in the crate's own target/, so an unchanged
// crate costs one no-op cargo run and an edit under the checkout rebuilds only what changed.
// JVM unit tests never reach these tasks: they load host DLLs through YAW_WORLD_*_HOME instead.

/** Builds one crate's `.so` for the only ABI the app ships. */
abstract class CargoNdkBuild : DefaultTask() {
    @get:Inject abstract val exec: ExecOperations
    @get:Internal abstract val crateDir: DirectoryProperty
    @get:Internal abstract val cargoOutDir: DirectoryProperty
    @get:Input abstract val libraryName: Property<String>
    @get:Input abstract val minSdk: Property<Int>
    @get:Input abstract val ndkDir: Property<String>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun build() {
        val crate = crateDir.get().asFile
        check(crate.resolve("Cargo.toml").isFile) {
            "Rust crate not found at $crate: clone it next to this repository, or pass " +
                "-PyawWorld.protocolHome=<path> / -PyawWorld.simulatorHome=<path> " +
                "(a Windows-style path on Windows)."
        }
        check(
            System.getenv("PATH").orEmpty().split(File.pathSeparator).any { dir ->
                File(dir, "cargo.exe").canExecute() || File(dir, "cargo").canExecute()
            },
        ) { "cargo is not on PATH: the build needs the Rust toolchain and cargo-ndk (AGENTS.md §3.3)." }

        val out = cargoOutDir.get().asFile
        exec.exec {
            workingDir = crate
            environment("ANDROID_NDK_HOME", ndkDir.get())
            commandLine(
                "cargo", "ndk", "-t", "arm64-v8a", "--platform", minSdk.get().toString(), "-o", out.absolutePath,
                "build", "--release", "--features", "jni-bridge",
            )
        }
        // cargo-ndk copies every `.so` lying in the target folder, stale artifacts under old crate
        // names included; only the crate's own library may reach the APK.
        val library = out.resolve("arm64-v8a/lib${libraryName.get()}.so")
        check(library.isFile) { "cargo-ndk did not produce $library." }
        val shipped = outputDir.get().file("arm64-v8a/${library.name}").asFile
        shipped.parentFile.mkdirs()
        library.copyTo(shipped, overwrite = true)
    }
}

androidComponents {
    // `ANDROID_NDK_HOME` when the shell exports one (some machines keep the NDK outside the SDK), else the SDK's.
    val ndkHome = providers.environmentVariable("ANDROID_NDK_HOME")
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .orElse(sdkComponents.ndkDirectory.map { it.asFile.absolutePath })
    val minSdkLevel = checkNotNull(android.defaultConfig.minSdk)
    val builds = listOf("protocol" to "yaw-world-protocol", "simulator" to "yaw-world-running-simulator").map { (name, repo) ->
        val crate = (findProperty("yawWorld.${name}Home") as String?)?.let(::file)
            ?: rootProject.layout.projectDirectory.dir("../$repo").asFile
        tasks.register<CargoNdkBuild>("build${name.replaceFirstChar(Char::uppercase)}Native") {
            description = "Builds lib$name.so with cargo-ndk."
            crateDir.set(crate)
            cargoOutDir.set(layout.buildDirectory.dir("intermediates/rust/$name"))
            libraryName.set(name)
            minSdk.set(minSdkLevel)
            ndkDir.set(ndkHome)
            outputDir.set(layout.buildDirectory.dir("generated/rustJniLibs/$name"))
            // Everything but the build cache and the VCS metadata: anything else in the checkout can
            // change the bytes, and cargo itself decides what a change actually rebuilds.
            inputs.files(fileTree(crate) { exclude("target", ".git") })
                .withPathSensitivity(PathSensitivity.RELATIVE)
            inputs.files(ndkHome.map { file("$it/source.properties") })
                .withPathSensitivity(PathSensitivity.ABSOLUTE)
        }
    }
    onVariants { variant ->
        builds.forEach { variant.sources.jniLibs?.addGeneratedSourceDirectory(it, CargoNdkBuild::outputDir) }
    }
}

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
