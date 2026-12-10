// Tri-platform Phase B: the PC shell — headless CLI that drives the very same
// :core:agent brain (loop, policy choke point, LLM backends) the Android app
// uses. Plain JVM on purpose: the Compose Multiplatform UI lands in Phase D;
// Phase B proves the loop boots, runs, and writes contract-shaped audit JSONL
// on a machine with no Android SDK at all.

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    id("application")
}

kotlin {
    jvmToolchain(17)
}

application {
    mainClass.set("dev.phoneagent.desktop.MainKt")
}

version = "0.1.0"

tasks.register<JavaExec>("generateDesktopAssets") {
    group = "craedel"
    description = "Export CRADEL logo PNG/ICO/SVG and an offscreen GUI screenshot from LogoRenderer"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("dev.phoneagent.desktop.gui.AssetGenKt")
    val out = layout.buildDirectory.dir("craedel-assets")
    args(out.get().asFile.absolutePath)
    outputs.dir(out)
    dependsOn(tasks.named("classes"))
}

dependencies {
    implementation(project(":core:agent"))
    implementation(project(":core:geometry"))
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)
    // Phase C: CDP transport (HTTP discovery + WebSocket protocol). Same
    // artifact :core:agent already uses — no new dependency coordinates.
    implementation(libs.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlinx.coroutines.test)
}
