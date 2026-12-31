import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.cartube.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.cartube.app"
        minSdk = 21          // Android 5+ (your screen is Android 6 = API 23)
        targetSdk = 34
        versionCode = 2
        versionName = "1.1"
        buildConfigField("String", "YT_API_KEY", "\"${localProps.getProperty("YT_API_KEY", "")}\"")
    }

    signingConfigs {
        // Signing key stays out of the repo: put these in local.properties
        //   SIGN_STORE_FILE=cartube.jks   SIGN_STORE_PASSWORD=...   SIGN_KEY_ALIAS=cartube   SIGN_KEY_PASSWORD=...
        // Keep the same keystore forever: updates must be signed with it to install over the old app.
        val storeFilePath = localProps.getProperty("SIGN_STORE_FILE")
        if (storeFilePath != null) create("release") {
            storeFile = rootProject.file(storeFilePath)
            storePassword = localProps.getProperty("SIGN_STORE_PASSWORD")
            keyAlias = localProps.getProperty("SIGN_KEY_ALIAS")
            keyPassword = localProps.getProperty("SIGN_KEY_PASSWORD")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.github.bumptech.glide:glide:4.16.0")
    implementation("com.pierfrancescosoffritti.androidyoutubeplayer:core:13.1.0")
}
