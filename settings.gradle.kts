pluginManagement {
    repositories {
        google()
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

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "narutama-android-devkit"

include(":app")

// Core architecture modules (architecture.md §5.2)
include(":core:model")
include(":core:common")
include(":core:security")
include(":core:database")
include(":core:preferences")
include(":core:runtime-api")
include(":core:runtime-termux")
include(":core:filesystem")
include(":core:editor")
include(":core:terminal")
include(":core:designsystem")

// Feature modules (architecture.md §5.2)
include(":feature:onboarding")
include(":feature:home")
include(":feature:projects")
include(":feature:workspace")
include(":feature:environment")
include(":feature:build")
include(":feature:agents")
include(":feature:terminal")
include(":feature:git")
include(":feature:settings")
