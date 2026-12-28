plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
    compilerOptions { allWarningsAsErrors = true }
}

// The tables are the spec's. Its scripts and its own examples are of no use to the app.
sourceSets.main { resources { srcDir(rootDir.resolve("spec/lookups")); exclude("**/*.py", "**/examples.json") } }

dependencies {
    api(project(":core"))
    api(libs.serialization.json)
    api(libs.coroutines.core)
    implementation(libs.re2j)
    implementation(libs.brotli)
    testImplementation(libs.junit)
}

tasks.test {
    maxParallelForks = Runtime.getRuntime().availableProcessors()
    // The vectors are the authority, so a change to them reruns the tests.
    inputs.files(rootDir.resolve("spec/vectors"), rootDir.resolve("spec/lookups")).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("spec", rootDir.resolve("spec").path)
}
