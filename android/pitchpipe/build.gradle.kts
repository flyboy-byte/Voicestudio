plugins {
    id("com.android.application")
}

android {
    namespace = "com.flyboybyte.pitchpipe"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.flyboybyte.pitchpipe"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"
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

    // the app is English only, with its words next to the code that shows them
    lint { disable += setOf("SetTextI18n", "AndroidGradlePluginVersion", "NewerVersionAvailable") }

    testOptions {
        unitTests.isIncludeAndroidResources = true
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

// No Java or Kotlin libraries in the app itself . These are for tests on the build machine only.
dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.16.1")
}
