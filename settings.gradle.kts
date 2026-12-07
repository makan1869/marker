rootProject.name = "marker"

pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        google()
    }
}

plugins {
    // Lets Gradle download the JDK 21 toolchain (jvmToolchain(21)) when it is not installed locally.
    // The version is here and not in gradle/libs.versions.toml: the catalog is not available to the settings plugins.
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        google()
    }
}

include(":composeApp")
