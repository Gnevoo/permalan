// Forge 1.8.9 to 1.11.2: no maintained Gradle plugin knows these versions, so buildSrc makes what they compile against.
// The main build runs this one through :<version>-forge (build.forge8.gradle.kts).
pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    versionCatalogs { create("libs") { from(files("../gradle/libs.versions.toml")) } }
}

rootProject.name = "permalan-forge-1.8"
