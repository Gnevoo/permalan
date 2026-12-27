// Uploads the jars of a release that are already built (see build.gradle.kts). Apart from the mod's own build
// because that one prepares every Minecraft version just to start.
pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    versionCatalogs { create("libs") { from(files("../libs.versions.toml")) } }
}

rootProject.name = "release"
