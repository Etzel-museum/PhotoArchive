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

    // The release key is never in the repository: CI writes it from the repository's secrets
    // (SIGNING_KEYSTORE, base64 of a PKCS12 file, and SIGNING_PASSWORD). Every release is signed with it,
    // so each one installs as an update over the previous one.
    val keyFile = System.getenv("SIGNING_KEYSTORE_FILE")
    signingConfigs {
        if (keyFile != null) create("release") {
            storeFile = file(keyFile)
            storeType = "PKCS12"
            storePassword = System.getenv("SIGNING_PASSWORD")
            keyAlias = "photoarchive"
            keyPassword = System.getenv("SIGNING_PASSWORD")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (keyFile != null) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // No lint stop on the release build (CI builds only; checked by hand).
    lint {
        checkReleaseBuilds = false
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
