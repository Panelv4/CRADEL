// Phase 9 (G9): pure-Kotlin geometry module — ScrollGeometry + CoordinateMapper.
// No Android SDK, no app code: the arithmetic that decides WHERE a tap lands and
// which way a scroll drags, isolated so it can be reused by future :core:* modules.

plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}
