import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import dev.permalan.build.OldMinecraft
import groovy.json.JsonSlurper
import java.util.jar.JarFile
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    java
    alias(libs.plugins.kotlin.jvm)
    // Only its ShadowJar task class is used
    alias(libs.plugins.shadow) apply false
}

apply(from = "../gradle/spanish.gradle.kts")

// Everything version-specific comes from the main build (build.forge8.gradle.kts).
fun fromMain(name: String): String = providers.gradleProperty("permalan.$name").get()
val generated = file(fromMain("sources"))
val minecraft = fromMain("minecraft")

/** From the newest to the oldest: what one version needs also serves for the ones before it. */
val versions = listOf("1.11.2", "1.10.2", "1.9.4", "1.8.9").let { it.take(it.indexOf(minecraft) + 1) }

version = fromMain("mod_version")
base.archivesName = "permalan-forge-$minecraft"
layout.buildDirectory = file(fromMain("build"))

val mapped = layout.buildDirectory.dir("mapped")
val mixinFiles = layout.buildDirectory.dir("mixin")

val client: Configuration by configurations.creating { isTransitive = false }
val forge: Configuration by configurations.creating { isTransitive = false }
val srg: Configuration by configurations.creating { isTransitive = false }
val csv: Configuration by configurations.creating { isTransitive = false }
val newerCsv: Configuration by configurations.creating { isTransitive = false }
val hopline: Configuration by configurations.creating { isTransitive = false }

repositories {
    exclusiveContent {
        forRepository { maven("https://maven.cleanroommc.com") { name = "CleanroomMC" } }
        filter {
            includeGroup("zone.rong")
            includeGroup("com.cleanroommc")
        }
    }
    exclusiveContent {
        forRepository { maven("https://libraries.minecraft.net") { name = "Mojang" } }
        filter {
            includeGroup("com.mojang")
            includeGroup("com.paulscode")
            includeGroup("net.minecraft")
            includeGroup("lzma")
            includeGroup("org.lwjgl.lwjgl")
            includeModule("com.ibm.icu", "icu4j-core-mojang")
        }
    }
    // The game itself: its address is its SHA-1
    exclusiveContent {
        forRepository {
            ivy("https://piston-data.mojang.com/v1/objects") {
                name = "Minecraft"
                patternLayout { artifact("[revision]/[module].jar") }
                metadataSources { artifact() }
            }
        }
        filter { includeGroup("minecraft") }
    }
    // Old files without the metadata Gradle looks for
    exclusiveContent {
        forRepository {
            maven("https://maven.minecraftforge.net") {
                name = "Forge"
                metadataSources { artifact() }
            }
        }
        filter {
            includeGroup("net.minecraftforge")
            includeGroup("de.oceanlabs.mcp")
        }
    }
    // Hopline: see build.forge.gradle.kts
    fromMain("repo").takeIf { it.isNotEmpty() }?.let { maven(uri(it)) { name = "hopline" } }
    mavenLocal {
        content { includeGroup("dev.hopline") }
    }
    mavenCentral()
}

/**
 * The game with Forge and readable names, and the table to go back from them to the names of the running game.
 * The readable names are the ones of 1.12.2 wherever the thing already existed: the sources are shared with it.
 */
val minecraftJar = layout.buildDirectory.file("minecraft/minecraft-$minecraft.jar")
val minecraftNames = layout.buildDirectory.file("minecraft/minecraft-$minecraft.srg")
val makeMinecraft = tasks.register("makeMinecraft") {
    val inputs = listOf(client, forge, srg, csv, newerCsv)
    this.inputs.files(inputs)
    outputs.files(minecraftJar, minecraftNames)
    outputs.cacheIf { true }
    val (jar, names) = minecraftJar to minecraftNames
    doLast {
        val (client, forge, srg, csv, newerCsv) = inputs.map { it.singleFile }
        OldMinecraft.prepare(client, forge, srg, listOf(csv, newerCsv), jar.get().asFile, names.get().asFile)
    }
}

/** Hopline's jar has the names of the running game. */
val hoplineJar = layout.buildDirectory.file("minecraft/hopline-$minecraft.jar")
val makeHopline = tasks.register("makeHopline") {
    val (mod, old, newer) = Triple(hopline, csv, newerCsv)
    inputs.files(mod, old, newer)
    outputs.file(hoplineJar)
    val jar = hoplineJar
    doLast { OldMinecraft.readable(mod.singleFile, listOf(old.singleFile, newer.singleFile), jar.get().asFile) }
}

dependencies {
    client("minecraft:client:${fromMain("client")}")
    forge("net.minecraftforge:forge:${fromMain("forge")}:universal@jar")
    srg("de.oceanlabs.mcp:mcp:$minecraft:srg@zip")
    csv("de.oceanlabs.mcp:mcp_stable:${fromMain("mcp")}@zip")
    newerCsv("de.oceanlabs.mcp:mcp_stable:39-1.12@zip")
    implementation(files(minecraftJar).builtBy(makeMinecraft))
    // Hopline is a separate required mod, with the Kotlin and the Brigadier both use inside (see build.forge.gradle.kts)
    hopline("dev.hopline:hopline-forge-$minecraft:${fromMain("res.hopline_version")}")
    implementation(files(hoplineJar).builtBy(makeHopline))

    // What the game and Forge bring: compiled against, never carried
    for (library in listOf(
        "com.google.code.gson:gson:2.2.4", "com.google.guava:guava:17.0",
        "com.mojang:authlib:" + mapOf("1.8.9" to "1.5.21", "1.9.4" to "1.5.22", "1.10.2" to "1.5.22", "1.11.2" to "1.5.24").getValue(minecraft),
        "io.netty:netty-all:4.0.23.Final", "commons-io:commons-io:2.4", "commons-codec:commons-codec:1.9",
        "org.apache.commons:commons-lang3:3.3.2", "org.apache.logging.log4j:log4j-api:2.0-beta9", "org.apache.logging.log4j:log4j-core:2.0-beta9",
        "org.lwjgl.lwjgl:lwjgl:2.9.4-nightly-20150209", "com.google.code.findbugs:jsr305:1.3.9", "net.sf.trove4j:trove4j:3.0.3",
        "net.minecraft:launchwrapper:1.12", "org.apache.httpcomponents:httpclient:4.3.3", "org.apache.httpcomponents:httpcore:4.3.2",
        "commons-logging:commons-logging:1.1.3", "com.ibm.icu:icu4j-core-mojang:51.2", "com.paulscode:soundsystem:20120107",
        "net.sf.jopt-simple:jopt-simple:4.6",
    )) implementation(library) { isTransitive = false }

    val mixin = "zone.rong:mixinbooter:${fromMain("mixinbooter")}"
    implementation(mixin) { isTransitive = false }
    annotationProcessor(mixin)

    implementation("org.jetbrains.kotlin:kotlin-stdlib:${libs.versions.kotlin.get()}")
    implementation(libs.brigadier)
    testImplementation(libs.bouncycastle)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
    testImplementation(libs.kotlin.test.junit5)
}

/**
 * All the sources, as this version needs them, from the nearest to the farthest: src-<version>, the ones of the newer
 * versions, forge-1.12/src and the shared ones. Of each file the first one found is used. What only has another name
 * is not repeated: names-<version>.txt says what the names of the next version are called from that one on.
 */
val mapNames = tasks.register("mapNames") {
    fun table(file: File) = file.readLines().filter { it.isNotBlank() && !it.startsWith("#") }
        .map { line -> line.split('\t').let { it[0] to it[1] } }
        .sortedByDescending { it.first.length }
        .map { (newer, older) -> Regex((if (newer[0].isLetter()) "(?<![A-Za-z0-9_$])" else "") + Regex.escape(newer) + "(?![A-Za-z0-9_])") to Regex.escapeReplacement(older) }
    val shared = generated
    val modern = file("../forge-1.12/names.txt")
    val tables = versions.map { file("names-$it.txt") }
    /** Folders with their own changes: each one only gets the names that changed after it. */
    val folders = versions.mapIndexed { i, it -> file("src-$it") to i + 1 }.reversed() + (file("../forge-1.12/src") to 0)
    val out = mapped
    inputs.files(tables + modern)
    inputs.files(folders.map { it.first })
    inputs.files(shared.resolve("main"), shared.resolve("test"))
    outputs.dir(out)
    doLast {
        val changes = tables.map(::table)
        val names = table(modern)
        val skipped = Regex("""dev/permalan/(mixin|fabric|forge|neoforge)/.*""")
        val done = HashSet<String>()
        val target = out.get().asFile
        target.deleteRecursively()
        fun write(path: String, text: String, from: Int) {
            var result = text
            for (change in changes.drop(from)) for ((newer, older) in change) result = result.replace(newer, older)
            target.resolve(path).apply { parentFile.mkdirs() }.writeText(result)
        }
        for ((folder, from) in folders) folder.walkTopDown().filter { it.isFile }.forEach { source ->
            val path = source.relativeTo(folder).invariantSeparatorsPath
            // Chunks of more than 1 MB are something of Forge 1.12 and newer
            if (!done.add(path) || path.endsWith("/LongChunksTest.kt")) return@forEach
            when {
                source.extension in listOf("kt", "java", "json", "info", "mcmeta") -> write(path, source.readText(), from)
                else -> source.copyTo(target.resolve(path))
            }
        }
        for (set in listOf("main", "test")) for (language in listOf("java", "kotlin")) {
            val root = shared.resolve("$set/$language")
            root.walkTopDown().filter { it.isFile }.forEach { source ->
                val path = source.relativeTo(root).invariantSeparatorsPath
                if (skipped.matches(path) || !done.add("$set/$language/$path")) return@forEach
                var text = source.readText()
                for ((newer, older) in names) text = text.replace(newer, older)
                text = text.replace("Minecraft.getInstance()", "Minecraft.getMinecraft()")
                if (language == "kotlin") {
                    text = text.replaceFirst(Regex("(?m)^(package .*)$"), "$1\n\nimport dev.hopline.mc.*\nimport dev.permalan.mc.*")
                }
                write("$set/$language/$path", text, 0)
            }
        }
    }
}

/** Texts that newer versions of the game bring and this one does not. */
val newerTexts = mapOf(
    "en_us" to mapOf("options.generic_value" to "%s: %s", "menu.savingLevel" to "Saving world"),
    "es_es" to mapOf("options.generic_value" to "%s: %s", "menu.savingLevel" to "Guardando mundo"),
)

/** These versions read their texts from key=value files. */
val oldLanguages = tasks.register("oldLanguages") {
    val from = generated.resolve("main/resources/assets/permalan/lang")
    val out = layout.buildDirectory.dir("languages")
    val added = newerTexts
    inputs.dir(from)
    inputs.property("added", added.toString())
    outputs.dir(out)
    doLast {
        for (file in from.listFiles().orEmpty().filter { it.extension == "json" }) {
            val texts = JsonSlurper().parse(file, "UTF-8") as Map<*, *>
            out.get().file("assets/permalan/lang/${file.nameWithoutExtension}.lang").asFile.apply { parentFile.mkdirs() }
                .writeText(
                    // Forge reads the file as Java properties then, which can have line breaks
                    (added[file.nameWithoutExtension].orEmpty() + texts).entries.joinToString("\n", "#PARSE_ESCAPES\n", "\n") { (key, text) ->
                        "$key=" + text.toString().replace("\\", "\\\\").replace("\n", "\\n")
                    },
                )
        }
    }
}

sourceSets {
    main {
        java.setSrcDirs(listOf(mapped.map { it.dir("main/java") }))
        resources.setSrcDirs(listOf(mapped.map { it.dir("main/resources") }, oldLanguages))
    }
    test {
        java.setSrcDirs(emptyList<File>())
        resources.setSrcDirs(listOf(generated.resolve("test/resources")))
    }
}
kotlin.sourceSets {
    main { kotlin.setSrcDirs(listOf(mapped.map { it.dir("main/kotlin") }, mapped.map { it.dir("main/java") })) }
    test { kotlin.setSrcDirs(listOf(mapped.map { it.dir("test/kotlin") })) }
}

java { toolchain { languageVersion = JavaLanguageVersion.of(8) } }

kotlin {
    jvmToolchain(8)
    compilerOptions { jvmTarget = JvmTarget.JVM_1_8 }
}

tasks {
    compileKotlin { dependsOn(mapNames) }
    compileJava {
        dependsOn(mapNames, makeMinecraft)
        val folder = mixinFiles
        outputs.dir(folder)
        // Mixin writes here which names the running game has for what the mixins mention
        options.compilerArgumentProviders.add(CommandLineArgumentProvider {
            val to = folder.get().asFile.apply { mkdirs() }
            listOf(
                "-AreobfSrgFile=${minecraftNames.get().asFile}", "-AoutSrgFile=$to/mixins.srg",
                "-AoutRefMapFile=$to/permalan.refmap.json", "-AdefaultObfuscationEnv=searge",
            )
        })
    }
    compileTestKotlin { dependsOn(mapNames) }

    test {
        useJUnitPlatform()
        systemProperty("hopline.relays", "off")
    }

    processResources {
        dependsOn(mapNames)
        val props = listOf("mod_id", "mod_name", "version", "description", "mod_author")
            .associateWith { providers.gradleProperty("permalan.res.$it").getOrElse("") }
        inputs.properties(props)
        filesMatching("mcmod.info") { expand(props) }
        filesMatching("mcmod.info") { filter { it.replace("1.12.2", minecraft) } }
        from(generated.resolve("main/resources")) { include("assets/permalan/**"); exclude("assets/permalan/lang/**") }
        // Before 1.11 the names of the languages end in capitals (es_ES); after the copies of spanish.gradle.kts.
        val capitals = minecraft != "1.11.2"
        inputs.property("capitals", capitals)
        doFirst { destinationDir.resolve("assets/permalan/lang").deleteRecursively() }
        if (capitals) doLast {
            for (file in destinationDir.resolve("assets/permalan/lang").listFiles().orEmpty()) {
                val (code, country) = (file.nameWithoutExtension + "_").split("_")
                if (country.isNotEmpty()) file.renameTo(file.resolveSibling("${code}_${country.uppercase()}.lang"))
            }
        }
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
        // The tweak class makes every MixinBooter read the config (before 12 it did not look for it by itself)
        manifest.attributes(
            "MixinConfigs" to "permalan.mixins.json",
            "TweakClass" to "org.spongepowered.asm.launch.MixinTweaker",
            "TweakOrder" to "0",
            "FMLCorePluginContainsFMLMod" to "true",
            "ForceLoadAsMod" to "true",
        )
        from(sourceSets.main.map { it.output })
        from(mixinFiles) { include("permalan.refmap.json") }
        dependsOn(compileJava)
        // The Kotlin and the Brigadier inside Hopline
        relocate("kotlin", "dev.hopline.shadow.kotlin")
        relocate("com.mojang.brigadier", "dev.hopline.shadow.brigadier")
        exclude("META-INF/*.kotlin_module")
    }

    val reobfJar = register("reobfJar") {
        val from = relocatedJar.flatMap { it.archiveFile }
        val mixins = mixinFiles.map { it.file("mixins.srg") }
        val (jar, names) = minecraftJar to minecraftNames
        val result = layout.buildDirectory.file("libs/permalan-forge-$minecraft-${project.version}.jar")
        val known = hoplineJar
        dependsOn(relocatedJar, compileJava)
        inputs.files(from, jar, names, mixins, known)
        outputs.file(result)
        doLast {
            OldMinecraft.rename(from.get().asFile, names.get().asFile, mixins.get().asFile, listOf(jar.get().asFile, known.get().asFile), result.get().asFile)
            JarFile(result.get().asFile).use { jar ->
                // Without these the mod loads but none of its mixins do, and nobody says so
                check(jar.manifest.mainAttributes.getValue("MixinConfigs") == "permalan.mixins.json") { "MixinConfigs is missing from the manifest" }
                checkNotNull(jar.manifest.mainAttributes.getValue("TweakClass")) { "TweakClass is missing from the manifest" }
                checkNotNull(jar.getEntry("permalan.refmap.json")) { "The refmap is missing" }
            }
        }
    }
    assemble { dependsOn(reobfJar) }
}
