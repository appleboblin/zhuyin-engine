plugins {
    kotlin("jvm")
    application
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(17)
    }
}

dependencies {
    implementation(project(":core"))
}

application {
    mainClass = "io.github.appleboblin.zhuyin.bench.MainKt"
}

// Paths in --args are relative to the repository root, as in the README:
// ./gradlew :bench:run --args="bench/phrases.tsv"
tasks.named<JavaExec>("run") {
    workingDir = rootProject.projectDir
}
