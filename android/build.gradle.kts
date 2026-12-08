plugins {
    id("com.android.library")
}

// Empty until Phase 2 adds the SQLite/SharedPreferences storage adapter.
android {
    namespace = "io.github.appleboblin.zhuyin.android"
    compileSdk = 37

    defaultConfig {
        // Match HeliBoard's minSdk, so integrating the library needs no bump.
        minSdk = 21
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
