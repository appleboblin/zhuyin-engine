plugins {
    id("com.android.library")
    kotlin("android")
}

// Empty until Phase 2 adds the SQLite/SharedPreferences storage adapter.
android {
    namespace = "io.github.appleboblin.zhuyin.android"
    compileSdk = 35

    defaultConfig {
        minSdk = 24
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(17)
}
