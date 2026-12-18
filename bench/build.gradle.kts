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

// Timing needs the dictionary's internal preload entry point to wait for the
// background line index before it measures lookups.
tasks.named<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>("compileKotlin") {
    val coreJar = project(":core").tasks.named<Jar>("jar").flatMap { it.archiveFile }
    dependsOn(":core:jar")
    compilerOptions.freeCompilerArgs.add(
        coreJar.map { "-Xfriend-paths=${it.asFile.absolutePath}" }
    )
}
