plugins {
    kotlin("jvm")
    `java-test-fixtures`
    id("ru.vyarus.animalsniffer")
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(17)
    }
}

dependencies {
    // Tree API only: no compiler plugin, matching HeliBoard's dependency.
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")

    // Check core's bytecode against Android API 21 (plus core-library-desugared
    // APIs), so calls newer than the app's minSdk fail the build.
    signature("com.toasttab.android:gummy-bears-api-21:0.16.0:coreLib2@signature")

    testImplementation(kotlin("test"))
    testImplementation("junit:junit:4.13.2")
    testFixturesImplementation("junit:junit:4.13.2")
}

tasks.test {
    // The dictionary data lives at the repository root and is not packed into the jar.
    systemProperty(
        "zhuyin.data.dir",
        rootProject.layout.projectDirectory.dir("data").asFile.absolutePath
    )
    // The next-word load test runs in a fresh JVM so the process-wide table starts empty.
    systemProperty("zhuyin.test.classpath", sourceSets["test"].runtimeClasspath.asPath)
}
