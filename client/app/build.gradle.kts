import org.jetbrains.kotlin.gradle.dsl.JvmTarget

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
        versionCode = 6
        versionName = "0.5.0"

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

    implementation("com.squareup.retrofit2:retrofit:2.12.0")
    implementation("com.squareup.retrofit2:converter-gson:2.12.0")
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
