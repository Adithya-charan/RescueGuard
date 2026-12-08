import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Pure Kotlin/JVM: the whole RescueLink protocol lives here so it can be tested without a radio.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    api(libs.coroutines.core)
    api(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
}

tasks.test {
    // The vector test writes this file; the Python backend tests read the committed copy.
    systemProperty("vectors.out", layout.buildDirectory.file("test_vectors.json").get().asFile.absolutePath)
    testLogging { events("passed", "failed", "skipped") }
}
