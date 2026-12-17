import com.android.build.api.artifact.ScopedArtifact
import com.android.build.api.variant.ScopedArtifacts
import java.io.ByteArrayOutputStream
import java.util.zip.ZipFile
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes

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
        versionCode = 11
        versionName = "0.7.2"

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
//
// Both sides of the JNI surface are written out by hand (external fun in Kotlin, fn Java_… in
// jni.rs) and nothing tells one about the other, so a change on one side alone otherwise surfaces
// as an UnsatisfiedLinkError at the first call. JniContractCheck sits between the builds and the
// package: the libraries reach the APK only once their Java_ exports together and the app's
// compiled native methods are the same set.

/** Builds one crate's `.so` for the only ABI the app ships. */
abstract class CargoNdkBuild : DefaultTask() {
    @get:Inject abstract val exec: ExecOperations
    @get:Internal abstract val crateDir: DirectoryProperty
    @get:Internal abstract val cargoOutDir: DirectoryProperty
    @get:Input abstract val libraryName: Property<String>
    @get:Input abstract val minSdk: Property<Int>
    @get:Input abstract val ndkDir: Property<String>
    @get:OutputFile abstract val library: RegularFileProperty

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
        val built = out.resolve("arm64-v8a/lib${libraryName.get()}.so")
        check(built.isFile) { "cargo-ndk did not produce $built." }
        val shipped = library.get().asFile
        shipped.parentFile.mkdirs()
        built.copyTo(shipped, overwrite = true)
    }
}

/** Hands the built libraries to the package once they export exactly the native methods the app declares. */
abstract class JniContractCheck : DefaultTask() {
    @get:Inject abstract val exec: ExecOperations
    @get:Input abstract val ndkDir: Property<String>
    @get:InputFiles abstract val libraries: ConfigurableFileCollection
    @get:InputFiles @get:Classpath abstract val classJars: ListProperty<RegularFile>
    @get:InputFiles @get:Classpath abstract val classesDirs: ListProperty<Directory>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun check() {
        val declared = (classesDirs.get() + classJars.get())
            .flatMap { classFilesOf(it) }
            .flatMap { jniNamesOf(it) }
            .toSortedSet()
        val nm = File(ndkDir.get(), "toolchains/llvm/prebuilt").walkTopDown().maxDepth(3)
            .filter { it.parentFile.name == "bin" && it.name.startsWith("llvm-nm") }.toList()
        check(nm.size == 1) {
            "expected one llvm-nm under ${ndkDir.get()}/toolchains/llvm/prebuilt/*/bin, found ${nm.size}"
        }
        val exported = libraries.files.sortedBy { it.name }.associateWith { library ->
            val symbols = ByteArrayOutputStream()
            exec.exec {
                commandLine(nm.single().absolutePath, "-D", "--defined-only", "--just-symbol-name", library.absolutePath)
                standardOutput = symbols
            }
            symbols.toString().lineSequence().filter { it.startsWith("Java_") }.toSortedSet()
        }
        val problems = buildList {
            (declared - exported.values.flatten()).forEach { add("declared in Kotlin, exported by no library: $it") }
            exported.forEach { (library, names) ->
                (names - declared).forEach { add("exported by ${library.name}, declared nowhere in Kotlin: $it") }
            }
        }
        check(problems.isEmpty()) {
            "The Rust libraries and the Kotlin external fun declarations disagree:\n  " +
                problems.joinToString("\n  ") +
                "\nRust exports: yaw-world-protocol/src/jni.rs, yaw-world-running-simulator/src/jni.rs; " +
                "CI builds them at CORE_REF / SIMULATOR_REF in release.yml."
        }
        libraries.files.forEach { library ->
            val shipped = outputDir.get().file("${library.parentFile.name}/${library.name}").asFile
            shipped.parentFile.mkdirs()
            library.copyTo(shipped, overwrite = true)
        }
    }

    /** The compiled class files at one place the project scope hands over: a directory is walked, a jar is read. */
    private fun classFilesOf(location: FileSystemLocation): List<ByteArray> {
        val file = location.asFile
        return if (file.isDirectory) {
            file.walkTopDown().filter { it.extension == "class" }.map { it.readBytes() }.toList()
        } else {
            ZipFile(file).use { zip ->
                zip.entries().asSequence().filter { it.name.endsWith(".class") }.map { zip.getInputStream(it).readBytes() }.toList()
            }
        }
    }

    /** The JNI names of the native methods one compiled class declares. */
    private fun jniNamesOf(classFile: ByteArray): Set<String> {
        // JNI takes `Java_`, the class's binary name with `_` for `/`, `_`, and the method name. One
        // that needs mangling (an underscore or `$` in either name, an overloaded external fun) comes
        // out different and is reported by the check as missing.
        val names = sortedSetOf<String>()
        ClassReader(classFile).accept(object : ClassVisitor(Opcodes.ASM9) {
            var prefix = ""

            override fun visit(
                version: Int,
                access: Int,
                name: String,
                signature: String?,
                superName: String?,
                interfaces: Array<out String>?,
            ) {
                prefix = "Java_" + name.replace('/', '_') + "_"
            }

            override fun visitMethod(
                access: Int,
                name: String,
                descriptor: String?,
                signature: String?,
                exceptions: Array<out String>?,
            ): MethodVisitor? {
                if (access and Opcodes.ACC_NATIVE != 0) names += prefix + name
                return null
            }
        }, ClassReader.SKIP_CODE)
        return names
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
            cargoOutDir.set(layout.buildDirectory.dir("intermediates/rust/cargo-ndk/$name"))
            libraryName.set(name)
            minSdk.set(minSdkLevel)
            ndkDir.set(ndkHome)
            library.set(layout.buildDirectory.file("intermediates/rust/$name/arm64-v8a/lib$name.so"))
            // Everything but the build cache and the VCS metadata: anything else in the checkout can
            // change the bytes, and cargo itself decides what a change actually rebuilds.
            inputs.files(fileTree(crate) { exclude("target", ".git") })
                .withPathSensitivity(PathSensitivity.RELATIVE)
            inputs.files(ndkHome.map { file("$it/source.properties") })
                .withPathSensitivity(PathSensitivity.ABSOLUTE)
        }
    }
    onVariants { variant ->
        val check = tasks.register<JniContractCheck>("check${variant.name.replaceFirstChar(Char::uppercase)}JniContract") {
            description = "Checks the Rust libraries against the Kotlin external fun declarations before packaging."
            ndkDir.set(ndkHome)
            libraries.from(builds.map { it.flatMap(CargoNdkBuild::library) })
            outputDir.set(layout.buildDirectory.dir("generated/rustJniLibs/${variant.name}"))
        }
        variant.artifacts.forScope(ScopedArtifacts.Scope.PROJECT).use(check).toGet(
            ScopedArtifact.CLASSES,
            { it.classJars },
            { it.classesDirs },
        )
        variant.sources.jniLibs?.addGeneratedSourceDirectory(check, JniContractCheck::outputDir)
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
