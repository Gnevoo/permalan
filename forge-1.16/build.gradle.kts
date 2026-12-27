import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import java.util.jar.JarFile
import net.fabricmc.loom.task.RemapJarTask
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.architectury.loom)
    alias(libs.plugins.kotlin.jvm)
    // Only its ShadowJar task class is used
    alias(libs.plugins.shadow) apply false
}

apply(from = "../gradle/spanish.gradle.kts")

// Everything version-specific comes from the main build (build.forge16.gradle.kts).
fun fromMain(name: String): String = providers.gradleProperty("permalan.$name").get()
val generated = file(fromMain("sources"))

val minecraft = fromMain("minecraft")

version = fromMain("mod_version")
base.archivesName = "permalan-forge-$minecraft"
layout.buildDirectory = file(fromMain("build"))

repositories {
    mavenCentral()
    maven("https://maven.minecraftforge.net/") { name = "MinecraftForge" }
    // Hopline: see build.forge.gradle.kts
    fromMain("repo").takeIf { it.isNotEmpty() }?.let { maven(uri(it)) { name = "hopline" } }
    mavenLocal {
        content { includeGroup("dev.hopline") }
    }
}

sourceSets {
    main {
        java.setSrcDirs(listOf(generated.resolve("main/java")))
        java.exclude("dev/permalan/fabric/**", "dev/permalan/neoforge/**")
        resources.setSrcDirs(listOf(generated.resolve("main/resources")))
    }
    test {
        java.setSrcDirs(emptyList<File>())
        resources.setSrcDirs(listOf(generated.resolve("test/resources")))
    }
}
kotlin.sourceSets {
    main { kotlin.setSrcDirs(listOf(generated.resolve("main/kotlin"), generated.resolve("main/java"))) }
    test { kotlin.setSrcDirs(listOf(generated.resolve("test/kotlin"))) }
}

// Mojang has no names for 1.13.2: they are worked out here (see DECISIONS.md)
if (minecraft == "1.13.2") {
    apply(from = "mappings-1.13.2.gradle.kts")
    // Loom looks here before it asks Mojang
    val known = dev.architectury.loom.forge.dependency.SrgProvider::class.java.getDeclaredField("mojmapTsrg2Map")
    known.isAccessible = true
    @Suppress("UNCHECKED_CAST")
    (known.get(null) as MutableMap<String, java.nio.file.Path>)[minecraft] = (extra["names1132ForLoom"] as File).toPath()
}

dependencies {
    minecraft("com.mojang:minecraft:$minecraft")
    if (minecraft == "1.13.2") mappings(project.extra["names1132"] as String) else mappings(loom.officialMojangMappings())
    "forge"("net.minecraftforge:forge:${fromMain("forge")}")

    // Forge has carried Mixin since 1.15.2; on 1.14.4 it comes from the mod Hopline asks for, on 1.13.2 from Hopline
    if (minecraft in listOf("1.13.2", "1.14.4")) compileOnly("org.spongepowered:mixin:0.8.2")

    // Hopline is a separate required mod, with the Kotlin both use inside (see build.forge.gradle.kts).
    val hopline = "dev.hopline:hopline-forge-$minecraft:${fromMain("res.hopline_version")}"
    "modImplementation"(hopline)
    testImplementation(libs.bouncycastle)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
    testImplementation(libs.kotlin.test.junit5)
}

loom {
    if (minecraft == "1.13.2") noIntermediateMappings()
    mixin {
        useLegacyMixinAp = true
        defaultRefmapName = "permalan.refmap.json"
    }
    forge {
        mixinConfig("permalan.mixins.json")
    }
}

java { toolchain { languageVersion = JavaLanguageVersion.of(8) } }

kotlin {
    jvmToolchain(8)
    compilerOptions { jvmTarget = JvmTarget.JVM_1_8 }
}

val mixinConfigs = "permalan.mixins.json"

tasks {
    test {
        useJUnitPlatform()
        systemProperty("hopline.relays", "off")
    }

    processResources {
        val props = listOf(
            "mod_id", "mod_name", "version", "description", "mod_author", "license", "credits",
            "forge_range", "kotlin_dependency", "minecraft_version_range", "mixin_java", "pack_fields", "hopline_version",
        ).associateWith { providers.gradleProperty("permalan.res.$it").getOrElse("") }
        inputs.properties(props)
        filesMatching(listOf("META-INF/mods.toml", "*.mixins.json", "pack.mcmeta")) { expand(props) }
        filesMatching("*.mixins.json") {
            filter { it.replace("\"required\": true,", "\"required\": true, \"refmap\": \"permalan.refmap.json\",") }
        }
        exclude("fabric.mod.json", "permalan.fabric.mixins.json", "META-INF/neoforge.mods.toml", "permalan.neoforge.mixins.json")
    }

    withType<Jar> {
        from("../LICENSE") { rename { "${it}_PermaLAN" } }
        from("../NOTICE.md") { rename { "NOTICE_PermaLAN.md" } }
        from("../licenses/GPL-3.0.txt") { rename { "GPL-3.0_PermaLAN.txt" } }
        from("../THIRD_PARTY_NOTICES.md") { rename { "THIRD_PARTY_NOTICES_PermaLAN.md" } }
    }

    val relocatedJar = register<ShadowJar>("relocatedJar") {
        archiveClassifier = "relocated"
        destinationDirectory = layout.buildDirectory.dir("devlibs")
        configurations = emptyList()
        addMultiReleaseAttribute = false
        manifest.attributes("MixinConfigs" to mixinConfigs)
        from(sourceSets.main.map { it.output })
        // The Kotlin inside Hopline
        relocate("kotlin", "dev.hopline.shadow.kotlin")
        exclude("META-INF/*.kotlin_module")
    }

    named<RemapJarTask>("remapJar") {
        inputFile = relocatedJar.flatMap { it.archiveFile }
        doLast {
            // Without these Forge loads the mod but none of its mixins, and says nothing, or cannot apply them
            JarFile(archiveFile.get().asFile).use { jar ->
                check(jar.manifest.mainAttributes.getValue("MixinConfigs") == mixinConfigs) { "MixinConfigs is missing from the manifest" }
                for (config in mixinConfigs.split(",") + "permalan.refmap.json") {
                    val text = jar.getInputStream(checkNotNull(jar.getEntry(config)) { "$config is missing" }).bufferedReader().readText()
                    check(!config.endsWith(".mixins.json") || "permalan.refmap.json" in text) { "$config does not name the refmap" }
                }
            }
        }
    }
}
