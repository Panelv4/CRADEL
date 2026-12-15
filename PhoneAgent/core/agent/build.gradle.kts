// Tri-platform Phase A: pure-JVM agent brain — policy engine, LLM backends,
// AgentLoop, action parser, observation strategy, audit retention. No Android
// SDK, no app code: every file here had zero android/androidx imports at
// extraction time, packages unchanged so every existing import keeps resolving
// (same trick as :core:geometry). The Android app and the future desktop shell
// both depend on this module.

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    id("jacoco")
}

jacoco {
    toolVersion = "0.8.11"
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":core:geometry"))
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlinx.coroutines.test)
}
