plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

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

    buildTypes {
        release {
            isMinifyEnabled = false
            // Deliberately no signingConfig: the release APK comes out unsigned and
            // scripts/release.sh signs it with apksigner, which prompts for the password. Keeps the
            // keystore password out of Gradle and out of every file. Debug builds use AGP's
            // debug keystore as usual.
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