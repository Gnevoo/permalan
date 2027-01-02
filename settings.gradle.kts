pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
        maven("https://maven.fabricmc.net/") { name = "FabricMC" }
        maven("https://maven.neoforged.net/releases/") { name = "NeoForged" }
        maven("https://maven.kikugie.dev/releases") { name = "KikuGie Releases" }
        maven("https://maven.kikugie.dev/snapshots") { name = "KikuGie Snapshots" }
    }
}

plugins {
    // One source tree, one jar per Minecraft version and loader (https://stonecutter.kikugie.dev)
    id("dev.kikugie.stonecutter") version "0.10.1"
    // Picks the right Fabric Loom variant: remapping for obfuscated versions, plain for 26.1+
    id("dev.kikugie.loom-back-compat") version "0.4.3"
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

stonecutter {
    create(rootProject) {
        // Local development: -Ppermalan.variants=1.19.2,1.18.2-forge configures only the variants starting
        // with those names (plus the active one), which is much faster than configuring all of them.
        val only = providers.gradleProperty("permalan.variants").orNull.orEmpty().split(',').filter { it.isNotBlank() }

        // Creates versions/{project}-{loader}, built with build.{loader}.gradle.kts.
        fun match(project: String, vararg loaders: String, version: String = project) {
            for (loader in loaders) {
                val name = "$project-$loader"
                if (name != "1.21.1-fabric" && only.isNotEmpty() && only.none { name.startsWith(it) }) continue
                val script = when (name) {
                    "1.8.9-forge", "1.9.4-forge", "1.10.2-forge", "1.11.2-forge" -> "forge8"
                    "1.12.2-forge" -> "forge12"
                    "1.13.2-forge", "1.14.4-forge", "1.15.2-forge", "1.16.5-forge" -> "forge16"
                    else -> loader
                }
                version(name, version).buildscript("build.$script.gradle.kts")
            }
        }

        match("1.8.9", "forge")
        match("1.9.4", "forge")
        match("1.10.2", "forge")
        match("1.11.2", "forge")
        match("1.12.2", "forge")
        match("1.13.2", "forge")
        match("1.14.4", "fabric", "forge")
        match("1.15.2", "fabric", "forge")
        match("1.16.5", "fabric", "forge")
        match("1.17.1", "fabric", "forge")
        match("1.18.2", "fabric", "forge")
        match("1.19.2", "fabric", "forge")
        match("1.19.4", "fabric", "forge")
        match("1.20.1", "fabric", "forge")
        match("1.20.4", "fabric")
        match("1.20.6", "fabric", "neoforge")
        match("1.21.1", "fabric", "neoforge")
        match("1.21.4", "fabric", "neoforge")
        match("1.21.5", "fabric", "neoforge")
        match("1.21.8", "fabric", "neoforge")
        match("1.21.10", "fabric", "neoforge")
        match("1.21.11", "fabric", "neoforge")
        match("26.1.2", "fabric", "neoforge")
        match("26.2", "fabric", "neoforge")
        match("26.3", "fabric", "neoforge")
        match("26.4.1", "fabric", "neoforge")
        vcsVersion = "1.21.1-fabric"
    }
}

rootProject.name = "permalan"
