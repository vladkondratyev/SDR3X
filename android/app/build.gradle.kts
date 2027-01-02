import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val ks = rootProject.file("keystore/keystore.properties")

android {
    namespace = "ru.r3x.websdr"
    compileSdk = 34
    defaultConfig {
        applicationId = "ru.r3x.websdr"
        minSdk = 26
        targetSdk = 34
        versionCode = 18
        versionName = "2.4.2"
    }
    if (ks.exists()) signingConfigs.create("release") {
        storeFile = rootProject.file("keystore/release.jks")
        storePassword = Properties().apply { ks.inputStream().use { load(it) } }.getProperty("password")
        keyAlias = "websdr"
        keyPassword = storePassword
    }
    buildTypes.getByName("release") {
        isMinifyEnabled = true
        isShrinkResources = true
        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        signingConfig = signingConfigs.findByName("release")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303") // в Android он встроен, а в тестах заглушка
}
