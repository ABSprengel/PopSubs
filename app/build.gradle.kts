import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

// Release signing credentials live in local.properties (gitignored). They are absent on a fresh
// clone / CI, so the signing config is only created when all four keys are present — otherwise
// every task, debug builds included, would fail at configuration time.
val signingKeys = listOf(
    "signing.storeFile", "signing.storePassword", "signing.keyAlias", "signing.keyPassword"
)
val hasSigningConfig = signingKeys.all { !(localProps[it] as String?).isNullOrBlank() }

android {
    namespace = "io.github.absprengel.popsubs"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.absprengel.popsubs"
        minSdk = 21
        targetSdk = 35
        versionCode = 4
        versionName = "2.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (hasSigningConfig) {
            create("release") {
                // Resolved against the repo root, not the app module: local.properties lives at
                // the root, so a relative path in it should mean what it looks like it means.
                // Absolute paths are unaffected.
                storeFile = rootProject.file(localProps["signing.storeFile"] as String)
                storePassword = localProps["signing.storePassword"] as String
                keyAlias = localProps["signing.keyAlias"] as String
                keyPassword = localProps["signing.keyPassword"] as String
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (hasSigningConfig) {
                signingConfig = signingConfigs.getByName("release")
            } else {
                logger.warn(
                    "No signing.* keys in local.properties — release builds will be unsigned. " +
                        "See README for the required keys."
                )
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    buildFeatures {
        // logD() in Logging.kt gates debug logging on BuildConfig.DEBUG. AGP 8 no longer
        // generates BuildConfig unless this is asked for explicitly.
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions {
        jvmTarget = "11"
    }
    testOptions {
        // SubtitleParser calls android.util.Log; without this those stubs throw in JVM tests.
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.constraintlayout)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}