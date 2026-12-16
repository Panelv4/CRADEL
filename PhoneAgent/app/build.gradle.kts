import org.gradle.testing.jacoco.tasks.JacocoReport

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    id("jacoco")
}

jacoco {
    toolVersion = "0.8.11"
}

// P1-10: line coverage for the Phase-1 core packages. Input to
// scripts/coverage_gate.py (CI-enforced >=80% on parser/policy/loop/backend).
tasks.register<JacocoReport>("coverageReport") {
    group = "verification"
    description = "JaCoCo line coverage over unit tests (P1-10 gate input)."
    dependsOn("testDebugUnitTest")
    val kotlinClasses = layout.buildDirectory.dir("tmp/kotlin-classes/debug").get().asFile
    // Tri-platform Phase A: parser/policy/loop/backend classes moved to
    // :core:agent but are still executed by this module's unit tests, so the
    // gate report must analyse the core module's bytecode too (same packages,
    // same class names — gate prefixes keep matching).
    val coreAgentClasses = project(":core:agent").layout.buildDirectory.dir("classes/kotlin/main").get().asFile
    classDirectories.from(
        fileTree(kotlinClasses) {
            exclude("**/R.class", "**/R$*.class", "**/BuildConfig.*", "**/Manifest*.*")
        },
        fileTree(coreAgentClasses) {
            exclude("**/R.class", "**/R$*.class", "**/BuildConfig.*", "**/Manifest*.*")
        }
    )
    sourceDirectories.from(
        files("src/main/java", "src/main/kotlin"),
        project(":core:agent").file("src/main/kotlin")
    )
    // Phase B: the 47 relocated unit tests run under :core:agent:test, so pull
    // that task in and merge its JaCoCo exec file — otherwise their executions
    // vanish from the gate report and parser/policy/loop/backend drop to ~0%.
    dependsOn(":core:agent:test")
    executionData.from(
        fileTree(layout.buildDirectory.dir("jacoco").get().asFile) { include("**/*.exec") },
        fileTree(project(":core:agent").layout.buildDirectory.dir("jacoco").get().asFile) { include("**/*.exec") }
    )
    reports {
        xml.required = true
        html.required = true
        csv.required = false
    }
}

android {
    namespace = "dev.phoneagent"
    compileSdk = 34

    defaultConfig {
        applicationId = "dev.phoneagent"
        minSdk = 30
        targetSdk = 34
        versionCode = 3
        versionName = "0.3.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables { useSupportLibrary = true }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            applicationIdSuffix = ""
        }
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs = freeCompilerArgs + "-opt-in=kotlin.RequiresOptIn"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.all {
            // Pure-JVM tests: a small heap keeps them runnable on low-memory builders.
            it.maxHeapSize = "320m"
            it.testLogging { events("passed", "failed", "skipped") }
        }
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    // Phase 9 (G9): first :core:* extraction — packages unchanged, zero import churn.
    implementation(project(":core:geometry"))
    // Tri-platform Phase A: the extracted pure-JVM brain (policy, llm, loop,
    // parser, observation, audit retention) — same packages, so no import changed.
    implementation(project(":core:agent"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    implementation("androidx.camera:camera-view:1.3.4")

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.animation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)

    implementation(libs.androidx.datastore.preferences)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    // Shizuku (Apache-2.0): optional shell-level actions when the user has set it up.
    // The app works fully without it; nothing here is required.
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlinx.coroutines.test)

    // Phase 9 (P9-1): instrumented suite — AndroidKeyStore + real filesystem proof.
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.kotlinx.coroutines.android)
}
