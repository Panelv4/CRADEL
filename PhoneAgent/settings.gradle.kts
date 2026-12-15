pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "PhoneAgent"
include(":app")
// Phase 9 (G9): first of the :core:* library modules — pure Kotlin, no Android
// dependencies, packages unchanged so every existing import keeps resolving.
include(":core:geometry")
// Tri-platform Phase A: the portable agent brain (policy, llm, loop, parser,
// observation, audit retention) extracted as a pure JVM module so the future
// desktop shell can depend on the exact code the Android app runs.
include(":core:agent")
// Tri-platform Phase B: the PC shell — headless CLI first, Compose UI in Phase D.
include(":desktop")
