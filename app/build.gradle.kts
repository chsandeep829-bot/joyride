plugins { id("com.android.application") }

android {
    namespace = "inc.fun.joyride"
    compileSdk = 36
    dependenciesInfo { includeInApk = false }
    packaging.jniLibs.keepDebugSymbols += "**/*.so"
    defaultConfig {
        applicationId = "com.agentos.sandeep"
        minSdk = 26
        targetSdk = 35
        versionCode = 30
        versionName = "1.0.0"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    sourceSets.named("main") {
        java.directories.add("../kernel/service/src")
        kotlin.directories.add("../kernel/service/src")
        assets.directories.add("../kernel/runtime")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    val releaseStore = providers.environmentVariable("AGENTOS_STORE_FILE").orNull
    val releaseStorePassword = providers.environmentVariable("AGENTOS_STORE_PASSWORD").orNull
    val releaseKeyPassword = providers.environmentVariable("AGENTOS_KEY_PASSWORD").orNull
    if (releaseStore != null && releaseStorePassword != null && releaseKeyPassword != null) {
        signingConfigs.create("agentosRelease") {
            storeFile = file(releaseStore)
            storePassword = releaseStorePassword
            keyAlias = "agentos-release"
            keyPassword = releaseKeyPassword
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (releaseStore != null && releaseStorePassword != null && releaseKeyPassword != null) signingConfig = signingConfigs.getByName("agentosRelease")
        }
        debug { applicationIdSuffix = ".debug" }
    }
}

dependencies {
    implementation("androidx.activity:activity:1.13.0")
    implementation("io.github.dokar3:quickjs-kt-android:1.0.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("io.github.webrtc-sdk:android:150.7871.10")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}
