plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.mashok.vividcam"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.mashok.vividcam"
        minSdk = 29
        targetSdk = 34
        versionCode = 13
        versionName = "1.13"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    // One file per phone type instead of one fat file: the arm64 download is about half the size.
    splits {
        abi {
            isEnable = true
            reset()
            if (project.hasProperty("emu")) include("x86_64") else include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = false
        }
    }
    signingConfigs {
        create("fixed") {
            // one fixed key, so every new APK installs over the previous one
            storeFile = file("vividcam.jks")
            storePassword = "vividcam123"
            keyAlias = "vividcam"
            keyPassword = "vividcam123"
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("fixed")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    lint { abortOnError = false; checkReleaseBuilds = false }
    buildFeatures { buildConfig = true }
    flavorDimensions += "ai"
    productFlavors {
        create("full") { dimension = "ai" }
        create("lite") { dimension = "ai" }
    }
    androidResources { noCompress += "tflite" }
}
dependencies {
    val media3 = "1.4.1"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    implementation("androidx.media3:media3-transformer:$media3")
    implementation("androidx.media3:media3-effect:$media3")
    implementation("androidx.media3:media3-common:$media3")
    implementation("androidx.activity:activity-ktx:1.9.2")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    androidTestImplementation("androidx.test:runner:1.6.1")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    add("fullImplementation", "com.google.mediapipe:tasks-vision:0.10.14")
}
