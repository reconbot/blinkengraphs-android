plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
    compilerOptions { allWarningsAsErrors = true }
}

dependencies {

    api(libs.serialization.json)
    testImplementation(libs.junit)
}

tasks.test {
    maxParallelForks = Runtime.getRuntime().availableProcessors()
    // The vectors are the authority, so a change to them reruns the tests.
    inputs.dir(rootDir.resolve("spec/vectors")).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("spec", rootDir.resolve("spec").path)
}
