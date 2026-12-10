// SPDX-License-Identifier: GPL-3.0-or-later
// Banana Screen: the second device's app of the Banana Native screen link (azahar/README.md in the Banana Native repository).
// Plain Java and the platform only, so it runs on older tablets too.

plugins {
    id("com.android.application")
}

android {
    namespace = "dev.nxnative.screen"
    compileSdkVersion = "android-37"

    defaultConfig {
        applicationId = "dev.nxnative.screen"
        minSdk = 24
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets {
        named("main") {
            java.srcDir("../screenlink/common/java")
        }
    }

    lint {
        abortOnError = false
    }

    buildTypes {
        release {
            // The same key as the emulator's build (the debug key, or the CI's fixed one)
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
}
