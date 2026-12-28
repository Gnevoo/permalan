import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import dev.kikugie.stonecutter.controller.task.StonecutterTaskMutexService
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

plugins {
    // Legacy Forge (MC 1.17-1.20.1): develops against Mojang mappings and reobfuscates the jar to SRG
    id("net.neoforged.moddev.legacyforge")
    kotlin("jvm")
    id("me.modmuss50.mod-publish-plugin")
}

apply(from = rootProject.file("gradle/spanish.gradle.kts"))

version = sc.properties["mod.version"]
base.archivesName = "${sc.properties["mod.id"]}-forge-${sc.current.version}"

// Forge 1.17.1 runs on Java 16, and 1.18-1.20.1 on Java 17.
val requiredJava: JavaVersion = if (sc.current.parsed >= "1.18") JavaVersion.VERSION_17 else JavaVersion.VERSION_16
// Java 16 is no longer maintained: JDK 17 compiles for it.
val toolchainJava: Int = if (requiredJava == JavaVersion.VERSION_16) 17 else requiredJava.majorVersion.toInt()

// Kotlin for Forge stops at Kotlin 1.8 before Minecraft 1.20.1. Hopline carries its own relocated copy
// of the standard library there, and hands its types to PermaLAN: use that same copy.
val usesHoplineKotlin: Boolean = sc.current.parsed < "1.20.1"

// Forge can load a mod from inside another one's jar since 1.18.2; before, Hopline is a separate required mod.
val carriesHopline: Boolean = sc.current.parsed >= "1.18.2"

// The other loader's entrypoints don't compile here.
sourceSets.main {
    java.exclude("dev/permalan/fabric/**")
    java.exclude("dev/permalan/neoforge/**")
}

// Stand-ins for what Minecraft has from 1.20 on.
if (sc.current.parsed >= "1.20") kotlin.sourceSets.main { kotlin.exclude("dev/permalan/compat/legacy/**") }
if (sc.current.parsed >= "1.19.4") kotlin.sourceSets.main { kotlin.exclude("dev/permalan/compat/legacy/Tooltip.kt") }

repositories {
    providers.gradleProperty("hopline.repo").orNull?.let { maven(uri(it)) { name = "hopline" } }
    mavenLocal {
        content { includeGroup("dev.hopline") }
    }
    maven("https://thedarkcolour.github.io/KotlinForForge/") { name = "KotlinForForge" }
}

// Hopline comes from Maven: `./gradlew publishToMavenLocal` in the hopline repo, or a Maven
// repository given with -Phopline.repo=<url or path> (e.g. ../hopline/build/repo).
val hoplineVersion: String = libs.versions.hopline.get()
val hoplineArtifact = "dev.hopline:hopline-forge-${sc.current.version}:$hoplineVersion"

// The tests use Hopline's helpers too: put the same remapped (SRG -> official) artifact on the
// test classpath via a remapping configuration of its own.
obfuscation {
    createRemappingConfiguration(configurations.getByName("testImplementation"))
}

dependencies {
    // KFF provides the Kotlin runtime at runtime (4.13.0 bundles exactly the Kotlin this project compiles with).
    if (usesHoplineKotlin) {
        compileOnly("org.jetbrains.kotlin:kotlin-stdlib:${libs.versions.kotlin.get()}")
        testImplementation("org.jetbrains.kotlin:kotlin-stdlib:${libs.versions.kotlin.get()}")
    } else {
        modImplementation("thedarkcolour:kotlinforforge:${sc.properties["deps.kff"]}")
    }
    // Hopline's Forge jar is SRG-named: modImplementation remaps it to official mappings for the
    // dev classpath.
    modImplementation(hoplineArtifact)
    // Hopline also travels inside PermaLAN's. If the player also has it on its own, Forge loads that one, even if older.
    // Where Hopline brings its own Kotlin, the Maven jar lacks it: carry the one players download, which
    // .github/gradle/hopline.sh leaves next to it with the classifier "players".
    if (carriesHopline) jarJar(if (usesHoplineKotlin) "$hoplineArtifact:players" else hoplineArtifact) { isTransitive = false }
    add("modTestImplementation", hoplineArtifact)

    // Forge 1.20.1 runs mixins on SRG names: the annotation processor writes the refmap (mojmap -> SRG)
    // that the `mixin` extension below wires into compilation and the jar.
    annotationProcessor("org.spongepowered:mixin:0.8.5:processor")

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
    testImplementation(libs.kotlin.test.junit5)
}

legacyForge {
    enable {
        forgeVersion = sc.properties["deps.forge"]
        // On CI the plugin skips recompiling Minecraft by default. For 1.18.2 that leaves Forge's original
        // signature on remapped classes, and the tests can't load them (SHA-256 digest error).
        if (sc.current.parsed < "1.19") isDisableRecompilation = false
    }

    mods {
        register(sc.properties["mod.id"]) {
            sourceSet(sourceSets.main.get())
        }
    }

    runs {
        register("client") {
            gameDirectory = rootProject.file("run")
            client()
        }
    }
}

// The tests use Minecraft/Netty classes (e.g. payload codecs).
legacyForge.addModdingDependenciesTo(sourceSets.test.get())

// Forge 1.20.1: the shared mixin config has no refmap (Fabric and NeoForge need none); here the
// annotation processor writes permalan.refmap.json and the jar carries it (see processResources,
// which points the config at it).
mixin {
    add(sourceSets.main.get(), "${sc.properties["mod.id"]}.refmap.json")
    config("${sc.properties["mod.id"]}.mixins.json")
}

java {
    withSourcesJar()
    targetCompatibility = requiredJava
    sourceCompatibility = requiredJava
    toolchain {
        languageVersion = JavaLanguageVersion.of(toolchainJava)
    }
}

kotlin {
    jvmToolchain(toolchainJava)
    compilerOptions.jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.fromTarget(requiredJava.toString())
}

tasks {
    test {
        useJUnitPlatform()
        // Unit tests never reach the public relays; live relay tests run only with HOPLINE_LIVE_RELAY=1.
        systemProperty("hopline.relays", "off")
    }

    processResources {
        // Minecraft's pack format differs per version; pack.mcmeta gets this JSON fragment (see stonecutter.properties.toml).
        fun packTuple(value: String): List<Int> = value.split('.').map(String::toInt)
        fun packCompare(a: List<Int>, b: List<Int>): Int {
            for (i in 0 until maxOf(a.size, b.size)) {
                val diff = a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }
                if (diff != 0) return diff
            }
            return 0
        }
        val packResource = sc.properties["mod.pack_resource"].toString()
        val packResourceTuple = packTuple(packResource)
        val packDataTuple = packTuple(sc.properties["mod.pack_data"].toString())
        val (packLower, packUpper) = if (packCompare(packResourceTuple, packDataTuple) <= 0) packResourceTuple to packDataTuple
            else packDataTuple to packResourceTuple
        val packFields = if (sc.current.parsed >= "1.21.9") {
            "\"min_format\": [${packLower.joinToString(", ")}], \"max_format\": [${packUpper.joinToString(", ")}]"
        } else {
            "\"pack_format\": $packResource, \"supported_formats\": [${packLower.joinToString(", ")}, ${packUpper.joinToString(", ")}]"
        }
        val props = mapOf(
            "mod_id" to sc.properties["mod.id"],
            "mod_name" to sc.properties["mod.name"],
            "version" to sc.properties["mod.version"],
            "description" to sc.properties["mod.description"],
            "mod_author" to sc.properties["mod.author"],
            "license" to sc.properties["mod.license"],
            "credits" to "",
            "forge_range" to sc.properties["mod.forge_range"],
            "kotlin_dependency" to if (usesHoplineKotlin) "" else """
                |[[dependencies.${sc.properties["mod.id"]}]]
                |modId = "kotlinforforge"
                |mandatory = true
                |versionRange = "[4.13,)"
                |ordering = "NONE"
                |side = "BOTH"
            """.trimMargin(),
            "hopline_version" to hoplineVersion,
            "minecraft_version_range" to sc.properties["mod.mc_compat"],
            "mixin_java" to "JAVA_${requiredJava.majorVersion}",
            "pack_fields" to packFields,
        )
        inputs.properties(props)
        filesMatching(listOf("META-INF/mods.toml", "*.mixins.json", "pack.mcmeta")) { expand(props) }
        // SRG at runtime: point the shared mixin config at the refmap the annotation processor writes.
        filesMatching("permalan.mixins.json") {
            filter { line ->
                line.replace(
                    "\"required\": true,",
                    "\"required\": true,\n  \"refmap\": \"${sc.properties["mod.id"]}.refmap.json\",",
                )
            }
        }
        exclude("fabric.mod.json", "permalan.fabric.mixins.json", "META-INF/neoforge.mods.toml", "permalan.neoforge.mixins.json")
    }

    // Forge discovers the mixin config through the jar manifest; the reobfuscated jar copies it.
    jar {
        manifest.attributes["MixinConfigs"] = "${sc.properties["mod.id"]}.mixins.json"
    }

    named("createMinecraftArtifacts") {
        dependsOn("stonecutterGenerate")
        usesService(StonecutterTaskMutexService.create(gradle, name))
    }
    if (requiredJava == JavaVersion.VERSION_16) {
        named<net.neoforged.nfrtgradle.CreateMinecraftArtifacts>("createMinecraftArtifacts") {
            toolsJavaExecutable = project.javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(toolchainJava) }
                .map { it.executablePath.asFile.absolutePath }
        }
    }

    withType<Jar> {
        from(rootProject.file("LICENSE")) { rename { "${it}_PermaLAN" } }
        from(rootProject.file("NOTICE.md")) { rename { "NOTICE_PermaLAN.md" } }
        from(rootProject.file("licenses/GPL-3.0.txt")) { rename { "GPL-3.0_PermaLAN.txt" } }
        from(rootProject.file("THIRD_PARTY_NOTICES.md")) { rename { "THIRD_PARTY_NOTICES_PermaLAN.md" } }
    }

    // The `jar` task produces the dev (mojmap) jar into build/devlibs; `reobfJar` produces the
    // final SRG jar into build/libs. Ship the reobfuscated one.
    val reobfJar = named("reobfJar", Jar::class)

    val relocatedJar = register<ShadowJar>("relocatedJar") {
        group = "build"
        description = "Makes the reobfuscated jar use the Kotlin standard library inside Hopline"
        configurations = emptyList()
        addMultiReleaseAttribute = false
        from(reobfJar.map { zipTree(it.archiveFile) })
        manifest.attributes["MixinConfigs"] = "${sc.properties["mod.id"]}.mixins.json"
        relocate("kotlin", "dev.hopline.shadow.kotlin")
        exclude("META-INF/*.kotlin_module", "META-INF/MANIFEST.MF")
        val carries = carriesHopline
        doLast {
            // Without Kotlin in the Hopline inside, neither mod starts
            if (carries) ZipFile(archiveFile.get().asFile).use { jar ->
                val hopline = jar.entries().asSequence().single { it.name.startsWith("META-INF/jarjar/hopline-") }
                val names = ZipInputStream(jar.getInputStream(hopline)).use { zip -> generateSequence { zip.nextEntry?.name }.toSet() }
                check("dev/hopline/shadow/kotlin/Unit.class" in names) { "The Hopline inside lacks its Kotlin" }
            }
        }
    }
    if (usesHoplineKotlin) {
        assemble { dependsOn(relocatedJar) }
        // This one does not find Kotlin: keep it away from the jar to ship.
        reobfJar { destinationDirectory = layout.buildDirectory.dir("reobf") }
    }

    register<Copy>("buildAndCollect") {
        group = "build"
        description = "Builds the mod jar and copies it to build/libs/{mod version}/"
        from((if (usesHoplineKotlin) relocatedJar else reobfJar).flatMap { it.archiveFile })
        into(rootProject.layout.buildDirectory.dir("libs/${sc.properties["mod.version"]}"))
    }
}

// Publishing to Modrinth and CurseForge: `./gradlew publishMods` (tokens come from the environment).
publishMods {
    file = tasks.named(if (usesHoplineKotlin) "relocatedJar" else "reobfJar", Jar::class).flatMap { it.archiveFile }
    displayName = "PermaLAN ${sc.properties["mod.version"]} (Forge ${sc.current.version})"
    version = "${sc.properties["mod.version"]}+${sc.current.version}-forge"
    changelog = providers.environmentVariable("CHANGELOG").orElse("See https://github.com/Gnevoo/permalan/releases")
    type = STABLE
    modLoaders.add("forge")
    dryRun = providers.environmentVariable("MODRINTH_TOKEN").orNull == null

    val mcReleases = sc.properties.rawOrNull("mod", "mc_releases")?.asList().orEmpty().map { it.toString() }

    modrinth {
        accessToken = providers.environmentVariable("MODRINTH_TOKEN")
        projectId = sc.properties["publish.modrinth"]
        minecraftVersions.addAll(mcReleases)
        if (!usesHoplineKotlin) requires("kotlin-for-forge")
        if (carriesHopline) embeds("hopline") else requires("hopline")
    }
    curseforge {
        accessToken = providers.environmentVariable("CURSEFORGE_TOKEN")
        projectId = sc.properties["publish.curseforge"]
        minecraftVersions.addAll(mcReleases)
        javaVersions.add(requiredJava)
        clientRequired = true
        serverRequired = false
        if (!usesHoplineKotlin) requires("kotlin-for-forge")
        if (carriesHopline) embeds("hopline") else requires("hopline")
    }
}

apply(from = rootProject.file("gradle/release-files.gradle"))
