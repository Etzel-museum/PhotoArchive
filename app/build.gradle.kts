plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.davidlevi.photoarchive"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.davidlevi.photoarchive"
        minSdk = 29
        targetSdk = 34
        versionCode = 16
        versionName = "0.5.4"
    }

    // The recognition models ship native code for each processor: one small APK per ARM type for the
    // in-app update, and one with both for the first installation.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = true
        }
    }

    // Fixed, committed keystore so every CI build is signed with the same key and
    // installs as an update over the previous one (same approach as RadioAbba).
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug-keystore.jks")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging {
        // The universal APK would otherwise also carry the emulator (x86) builds.
        jniLibs.excludes += listOf("**/x86/*.so", "**/x86_64/*.so")
        // smbj's crypto library ships signing/license files that clash; none are needed at run time.
        resources.excludes += listOf(
            "META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/DEPENDENCIES",
            "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA"
        )
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.viewpager2:viewpager2:1.0.0")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    // On-device content recognition (models bundled in the app; nothing is sent anywhere).
    implementation("com.google.mlkit:image-labeling:17.0.9")
    implementation("com.google.mlkit:face-detection:16.1.7")
    implementation("com.google.mlkit:text-recognition:16.0.1")
    // Backup to a shared folder on a home PC (SMB 3, encrypted) and the automatic nightly run.
    implementation("com.hierynomus:smbj:0.13.0")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
}
