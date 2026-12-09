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

// Release credentials are supplied by CI from repository Actions secrets. Never check a
// keystore or signing passwords into this repository or gradle.properties.
val releaseKeystorePath = providers.environmentVariable("CRADEL_KEYSTORE_FILE").orNull
val releaseStorePassword = providers.environmentVariable("CRADEL_KEYSTORE_PASSWORD").orNull
val releaseKeyAlias = providers.environmentVariable("CRADEL_KEY_ALIAS").orNull
val releaseKeyPassword = providers.environmentVariable("CRADEL_KEY_PASSWORD").orNull
val releaseSigningValues = listOf(
    releaseKeystorePath,
    releaseStorePassword,
    releaseKeyAlias,
    releaseKeyPassword
)
require(releaseSigningValues.all { it.isNullOrBlank() } || releaseSigningValues.all { !it.isNullOrBlank() }) {
    "Set all CRADEL release-signing environment variables, or leave all unset."
}

// P1-10: line coverage for the Phase-1 core packages. Input to
// scripts/coverage_gate.py (CI-enforced >=80% on parser/policy/loop/backend).
tasks.register<JacocoReport>("coverageReport") {
    group = "verification"
    description = "JaCoCo line coverage over unit tests (P1-10 gate input)."
    dependsOn("testDebugUnitTest")
    val kotlinClasses = layout.buildDirectory.dir("tmp/kotlin-classes/debug").get().asFile
    classDirectories.from(
        fileTree(kotlinClasses) {
            exclude("**/R.class", "**/R$*.class", "**/BuildConfig.*", "**/Manifest*.*")
        }
    )
    sourceDirectories.from(files("src/main/java", "src/main/kotlin"))
    executionData.from(
        fileTree(layout.buildDirectory.dir("jacoco").get().asFile) { include("**/*.exec") }
    )
    reports {
        xml.required = true
        html.required = true
        csv.required = false
    }
}

android {
    signingConfigs {
        create("release") {
            if (!releaseKeystorePath.isNullOrBlank()) {
                storeFile = file(releaseKeystorePath)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    namespace = "dev.phoneagent"
    compileSdk = 34

    defaultConfig {
        applicationId = "dev.phoneagent"
        minSdk = 30
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0-phase1"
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
            if (!releaseKeystorePath.isNullOrBlank()) {
                signingConfig = signingConfigs.getByName("release")
            }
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

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)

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
