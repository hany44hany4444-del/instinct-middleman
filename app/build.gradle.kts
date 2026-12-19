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

android {
    namespace = "com.instinct.middleman"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.instinct.middleman"
        minSdk = 26
        targetSdk = 33
        versionCode = 14
        versionName = "0.9.0"
    }

    // One code base, two owners. A different applicationId means a different
    // install: its own prefs, its own pairing code, its own relay room. Neither
    // copy can read, overwrite or collide with the other.
    flavorDimensions += "owner"
    productFlavors {
        create("hany") {
            dimension = "owner"
            manifestPlaceholders["appLabel"] = "إنستنكت مساعد"
            resValue("string", "app_name", "إنستنكت مساعد")
            resValue("string", "accessibility_label", "إنستنكت مساعد — قراءة الشاشة")
            resValue("string", "device_name", "تليفون هاني")
        }
        create("tiktik") {
            dimension = "owner"
            applicationIdSuffix = ".tiktik"
            manifestPlaceholders["appLabel"] = "إنستنكت مساعد — تك تك"
            resValue("string", "app_name", "إنستنكت مساعد — تك تك")
            resValue("string", "accessibility_label", "إنستنكت مساعد — تك تك (قراءة الشاشة)")
            resValue("string", "device_name", "تليفون تك تك")
        }
    }

    signingConfigs {
        create("release") {
            if (keystorePropsFile.exists()) {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
                // Some OEM installers (ColorOS among them) are stricter than AOSP
                // about which signature schemes an APK carries, so ship all three.
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
                enableV4Signing = false
            }
        }
    }

    buildFeatures {
        aidl = true
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = false
            if (keystorePropsFile.exists() && !project.hasProperty("unsigned")) {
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

    lint {
        abortOnError = true
        checkReleaseBuilds = false
    }
}

// Framework APIs only, plus Shizuku's own client libraries vendored into libs/
// (MIT, see docs/SHIZUKU.md for the source and the checksums).
dependencies {
    implementation(files(rootProject.file("libs/api-13.1.5.aar")))
    implementation(files(rootProject.file("libs/provider-13.1.5.aar")))
    implementation(files(rootProject.file("libs/aidl-13.1.5.aar")))
    implementation(files(rootProject.file("libs/shared-13.1.5.aar")))
}
