plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "au.nastv.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "au.nastv.app"
        minSdk = 24
        targetSdk = 34
        // Rises with every CI run so a newer build always counts as an update.
        versionCode = (System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1) + 100
        versionName = "0.3.0"
    }

    // One fixed key for every build, so a new APK installs over the old one.
    // The key is public on purpose: this is for sideloading, not for a store.
    signingConfigs {
        getByName("debug") {
            storeFile = rootProject.file("nastv-sideload.keystore")
            storePassword = "nastv-sideload"
            keyAlias = "nastv"
            keyPassword = "nastv-sideload"
        }
    }

    buildFeatures {
        viewBinding = true
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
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
    kotlinOptions {
        jvmTarget = "17"
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")
    implementation("androidx.media3:media3-cast:1.4.1")
    implementation("androidx.mediarouter:mediarouter:1.7.0")
    testImplementation("junit:junit:4.13.2")
}
