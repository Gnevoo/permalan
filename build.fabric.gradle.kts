plugins {
    // Applies the right Loom variant for the Minecraft version
    id("dev.kikugie.loom-back-compat")
    kotlin("jvm")
    id("me.modmuss50.mod-publish-plugin")
}

apply(from = rootProject.file("gradle/spanish.gradle.kts"))

// DO NOT set group = ...!
version = sc.properties["mod.version"]
base.archivesName = "${sc.properties["mod.id"]}-fabric-${sc.current.version}"

val requiredJava: JavaVersion = when {
    sc.current.parsed >= "26.1" -> JavaVersion.VERSION_25
    sc.current.parsed >= "1.20.5" -> JavaVersion.VERSION_21
    sc.current.parsed >= "1.18" -> JavaVersion.VERSION_17
    sc.current.parsed >= "1.17" -> JavaVersion.VERSION_16
    else -> JavaVersion.VERSION_1_8
}
// Java 16 is no longer maintained: JDK 17 compiles for it.
val toolchainJava: Int = if (requiredJava == JavaVersion.VERSION_16) 17 else requiredJava.majorVersion.toInt()

// The other loader's entrypoints don't compile here.
sourceSets.main {
    java.exclude("dev/permalan/neoforge/**")
    java.exclude("dev/permalan/forge/**")
}

// Stand-ins for what Minecraft has from 1.20 on.
if (sc.current.parsed >= "1.20") kotlin.sourceSets.main { kotlin.exclude("dev/permalan/compat/legacy/**") }
if (sc.current.parsed >= "1.19.4") kotlin.sourceSets.main { kotlin.exclude("dev/permalan/compat/legacy/Tooltip.kt") }

// Hopline comes from Maven: `./gradlew publishToMavenLocal` in the hopline repo, or a Maven
// repository given with -Phopline.repo=<url or path> (e.g. ../hopline/build/repo).
repositories {
    // dev.hopline comes only from these (never Maven Central etc.: CI got 429s asking there).
    val hoplineRepos = listOfNotNull(
        providers.gradleProperty("hopline.repo").orNull?.let { maven(uri(it)) { name = "hopline" } },
        mavenLocal(),
    )
    exclusiveContent {
        forRepositories(*hoplineRepos.toTypedArray())
        filter { includeGroup("dev.hopline") }
    }
}
val hoplineVersion: String = libs.versions.hopline.get()
val hoplineArtifact = "dev.hopline:hopline-fabric-${sc.current.version}:$hoplineVersion"

dependencies {
    minecraft("com.mojang:minecraft:${sc.current.version}")
    // Applies Mojang Mappings on obfuscated versions
    loomx.applyMojangMappings()

    // Use `mod{dependency type}` even on 26.1+: loom-back-compat converts them
    modImplementation("net.fabricmc:fabric-loader:${sc.properties["deps.fabric_loader"]}")
    modImplementation("net.fabricmc.fabric-api:fabric-api:${sc.properties["deps.fabric_api"]}")
    modImplementation("net.fabricmc:fabric-language-kotlin:${sc.properties["deps.flk"]}")
    modImplementation(hoplineArtifact)
    // Hopline travels inside the jar. If the player also has it on its own, Fabric loads only the newest one.
    include(hoplineArtifact) { isTransitive = false }
    if (sc.current.parsed < "1.17") testRuntimeOnly(libs.bouncycastle)


    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
    testImplementation(libs.kotlin.test.junit5)
}

loom {
    fabricModJsonPath = rootProject.file("src/main/resources/fabric.mod.json")
    mixin {
        defaultRefmapName = "${sc.properties["mod.id"]}.refmap.json"
    }
    runConfigs.all {
        preferGradleTask = true
        runDirectory = rootProject.file("run")
    }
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
            "minecraft_version" to sc.properties["mod.mc_compat"],
            "java_version" to requiredJava.majorVersion,
            // Its id was "fabric" until 2022; the newer ones still answer to that name
            "fabric_api_id" to if (sc.current.parsed < "1.20") "fabric" else "fabric-api",
            "hopline_version" to hoplineVersion,
            "mixin_java" to "JAVA_${requiredJava.majorVersion}",
            "pack_fields" to packFields,
        )
        inputs.properties(props)
        filesMatching(listOf("fabric.mod.json", "*.mixins.json", "pack.mcmeta")) { expand(props) }
        exclude("META-INF/neoforge.mods.toml", "permalan.neoforge.mixins.json", "META-INF/mods.toml")
    }

    withType<Jar> {
        from(rootProject.file("LICENSE")) { rename { "${it}_PermaLAN" } }
        from(rootProject.file("NOTICE.md")) { rename { "NOTICE_PermaLAN.md" } }
        from(rootProject.file("licenses/GPL-3.0.txt")) { rename { "GPL-3.0_PermaLAN.txt" } }
        from(rootProject.file("THIRD_PARTY_NOTICES.md")) { rename { "THIRD_PARTY_NOTICES_PermaLAN.md" } }
    }

    register<Copy>("buildAndCollect") {
        group = "build"
        description = "Builds the mod jar and copies it to build/libs/{mod version}/"
        from(loomx.modJar.flatMap { it.archiveFile })
        into(rootProject.layout.buildDirectory.dir("libs/${sc.properties["mod.version"]}"))
    }
}

// Publishing to Modrinth and CurseForge: `./gradlew publishMods` (tokens come from the environment).
publishMods {
    file = loomx.modJar.flatMap { it.archiveFile }
    displayName = "PermaLAN ${sc.properties["mod.version"]} (Fabric ${sc.current.version})"
    version = "${sc.properties["mod.version"]}+${sc.current.version}-fabric"
    changelog = providers.environmentVariable("CHANGELOG").orElse("See https://github.com/Gnevoo/permalan/releases")
    type = STABLE
    modLoaders.add("fabric")
    dryRun = providers.environmentVariable("MODRINTH_TOKEN").orNull == null

    val mcReleases = sc.properties.rawOrNull("mod", "mc_releases")?.asList().orEmpty().map { it.toString() }

    modrinth {
        accessToken = providers.environmentVariable("MODRINTH_TOKEN")
        projectId = sc.properties["publish.modrinth"]
        minecraftVersions.addAll(mcReleases)
        requires("fabric-api", "fabric-language-kotlin")
        embeds("hopline")
    }
    curseforge {
        accessToken = providers.environmentVariable("CURSEFORGE_TOKEN")
        projectId = sc.properties["publish.curseforge"]
        minecraftVersions.addAll(mcReleases)
        javaVersions.add(requiredJava)
        clientRequired = true
        serverRequired = false
        requires("fabric-api", "fabric-language-kotlin")
        embeds("hopline")
    }
}

apply(from = rootProject.file("gradle/release-files.gradle"))
