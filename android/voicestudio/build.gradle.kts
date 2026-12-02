plugins {
    id("com.android.application")
}

android {
    namespace = "com.flyboybyte.voicestudio"
    compileSdk = 36
    ndkVersion = "27.1.12297006"

    defaultConfig {
        applicationId = "com.flyboybyte.voicestudio"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "1.1.0"
        // phones are arm; x86_64 covers Chromebooks and emulators
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }

    // Signing comes from the environment so no key or password is ever in the repo.
    // Without it the release APK is built unsigned.
    val keystore = System.getenv("KEYSTORE_FILE")?.takeIf { it.isNotBlank() }
    signingConfigs {
        if (keystore != null) {
            create("release") {
                storeFile = file(keystore)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (keystore != null) signingConfig = signingConfigs.getByName("release")
        }
        // The small release build, signed with the debug key so it can be installed for testing.
        create("preview") {
            initWith(getByName("release"))
            applicationIdSuffix = ".preview"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }

    sourceSets { getByName("main") { kotlin.srcDir("../shared/src") } }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    // the app is English only, with its words next to the code that shows them
    lint { disable += setOf("SetTextI18n", "AndroidGradlePluginVersion", "NewerVersionAvailable") }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        // lets Mp3Test load the library built by host-mp3.sh
        unitTests.all { test -> System.getenv("VOICEMP3_DIR")?.let { test.systemProperty("java.library.path", it) } }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // Keep the APK small and reproducible.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
    packaging {
        resources.excludes += setOf("kotlin/**", "META-INF/**", "**/*.kotlin_builtins", "DebugProbesKt.bin")
    }
}

// No Java or Kotlin libraries in the app itself (the only outside code is LAME, in src/main/cpp). These are for tests on the build machine only.
dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.16.1")
}
