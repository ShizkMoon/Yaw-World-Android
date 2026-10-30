import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.campusrun.secprobe"
    compileSdk = 36
    buildToolsVersion = "37.0.0"

    defaultConfig {
        // Overridable so the same harness can test package-name binding without a code change:
        //   ./gradlew :app:assembleRelease -Psecprobe.appId=com.zjwh.android_wh_physicalfitness
        applicationId = (project.findProperty("secprobe.appId") as String?) ?: "com.campusrun.secprobe"
        minSdk = 26
        targetSdk = (project.findProperty("secprobe.targetSdk") as String?)?.toInt() ?: 33
        // Match the shipped app so any manifest-derived pins see the same values.
        versionCode = (project.findProperty("secprobe.versionCode") as String?)?.toInt() ?: 407
        versionName = (project.findProperty("secprobe.versionName") as String?) ?: "7.3.93"
    }

    buildTypes {
        release {
            // Non-debuggable, unminified, signed with the local debug key: the intent is to
            // isolate the "debug flag" variable from everything else.
            isMinifyEnabled = false
            isDebuggable = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}
