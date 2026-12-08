plugins {
    id("com.android.library")
}

// The Android storage adapter: SQLite for the user dictionary and learning.
android {
    namespace = "io.github.appleboblin.zhuyin.android"
    compileSdk = 37

    defaultConfig {
        // Match HeliBoard's minSdk, so integrating the library needs no bump.
        minSdk = 21
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(project(":core"))

    testImplementation(kotlin("test"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16.1")
    testImplementation("androidx.test:core:1.7.0")
    testImplementation(testFixtures(project(":core")))
}
