plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// ট্যাগ v1.0.N ↔ versionCode 100+N: অ্যাপের আপডেটার (BgUpdater.BASE=100) এই নিয়মেই নতুন সংস্করণ চেনে
val runNo = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1

android {
    namespace = "com.alamgir.bmsclearvoice"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.alamgir.bmsclearvoice"
        minSdk = 26
        targetSdk = 34
        versionCode = 100 + runNo
        versionName = "1.0.$runNo"
    }
    // স্থির সাইনিং কী: সবসময় একই কী দিয়ে সই, তাই নতুন সংস্করণ আগেরটার ওপরেই ইনস্টল/আপডেট হয়
    signingConfigs {
        create("fixed") {
            storeFile = file("dr.keystore")
            storePassword = System.getenv("KS_PASS") ?: ""
            keyAlias = System.getenv("KEY_ALIAS") ?: ""
            keyPassword = System.getenv("KEY_PASS") ?: ""
        }
    }
    buildTypes {
        getByName("debug") { signingConfig = signingConfigs.getByName("fixed") }
        getByName("release") {
            signingConfig = signingConfigs.getByName("fixed")
            isMinifyEnabled = false
            isShrinkResources = false
        }
    }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
