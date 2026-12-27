import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import com.gtnewhorizons.retrofuturagradle.mcp.ReobfuscatedJar
import com.gtnewhorizons.retrofuturagradle.modutils.ModUtils
import groovy.json.JsonSlurper
import java.util.jar.JarFile
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.gtnewhorizons.retrofuturagradle") version "2.0.10"
    alias(libs.plugins.kotlin.jvm)
    // Only its ShadowJar task class is used
    alias(libs.plugins.shadow) apply false
}

apply(from = "../gradle/spanish.gradle.kts")

// Everything version-specific comes from the main build (build.forge12.gradle.kts).
fun fromMain(name: String): String = providers.gradleProperty("permalan.$name").get()
val generated = file(fromMain("sources"))

version = fromMain("mod_version")
base.archivesName = "permalan-forge-1.12.2"

val mapped = layout.buildDirectory.dir("mapped")

minecraft {
    mcVersion = "1.12.2"
    mcpMappingChannel = "stable"
    mcpMappingVersion = "39"
}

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
            includeModule("com.mojang", "brigadier")
            includeModule("lzma", "lzma")
        }
    }
    // Hopline: see build.forge.gradle.kts
    fromMain("repo").takeIf { it.isNotEmpty() }?.let { maven(uri(it)) { name = "hopline" } }
    mavenLocal {
        content { includeGroup("dev.hopline") }
    }
    mavenCentral()
}

dependencies {
    val mixin = modUtils.enableMixins("zone.rong:mixinbooter:${fromMain("mixinbooter")}", "permalan.refmap.json").toString()
    implementation(mixin) { isTransitive = false }
    annotationProcessor(mixin)

    // Hopline is a separate required mod, with the Kotlin both use inside (see build.forge.gradle.kts).
    val hopline = configurations.detachedConfiguration(project.dependencies.create("dev.hopline:hopline-forge-1.12.2:${fromMain("res.hopline_version")}"))
        .apply { isTransitive = false }
    // As files: RetroFuturaGradle only finds modules in Gradle's own cache, not in Maven Local or the CI's folder
    implementation(rfg.deobf(files(hopline.files)))
    implementation("org.jetbrains.kotlin:kotlin-stdlib:${libs.versions.kotlin.get()}")
    // Commands: at run time, the copy inside Hopline
    compileOnly(libs.brigadier)
    testImplementation(libs.bouncycastle)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
    testImplementation(libs.kotlin.test.junit5)
}

// Hopline's jar has the names players' games have: the tests need it remapped too
configurations.testRuntimeClasspath { attributes.attribute(ModUtils.DEOBFUSCATOR_TRANSFORMED, true) }

/**
 * The shared sources with the names 1.12.2 has (names.txt). Files that exist in src/ replace the shared ones;
 * what only makes sense on newer versions is left out.
 */
val mapNames = tasks.register("mapNames") {
    val names = file("names.txt")
    val own = fileTree("src") { include("**/*.kt", "**/*.java") }
    val from = files(generated.resolve("main"), generated.resolve("test"))
    val out = mapped
    val ownRoot = file("src")
    val sources = generated
    inputs.file(names)
    inputs.files(own)
    inputs.files(from)
    outputs.dir(out)
    doLast {
        val table = names.readLines().filter { it.isNotBlank() && !it.startsWith("#") }
            .map { line -> line.split('\t').let { it[0] to it[1] } }
            .sortedByDescending { it.first.length }
            .map { (modern, old) -> Regex(Regex.escape(modern) + "(?![A-Za-z0-9_])") to Regex.escapeReplacement(old) }
        val skipped = Regex("""dev/permalan/(mixin|fabric|forge|neoforge)/.*""")
        val replaced = own.files.map { it.relativeTo(ownRoot).invariantSeparatorsPath }.toSet()
        val target = out.get().asFile
        target.deleteRecursively()
        for (set in listOf("main", "test")) for (language in listOf("java", "kotlin")) {
            val root = sources.resolve("$set/$language")
            root.walkTopDown().filter { it.isFile }.forEach { source ->
                val path = source.relativeTo(root).invariantSeparatorsPath
                if (skipped.matches(path) || "$set/$language/$path" in replaced) return@forEach
                var text = source.readText()
                for ((modern, old) in table) text = text.replace(modern, old)
                text = text.replace("Minecraft.getInstance()", "Minecraft.getMinecraft()")
                if (language == "kotlin") {
                    text = text.replaceFirst(Regex("(?m)^(package .*)$"), "$1\n\nimport dev.hopline.mc.*\nimport dev.permalan.mc.*")
                }
                target.resolve("$set/$language/$path").apply { parentFile.mkdirs() }.writeText(text)
            }
        }
    }
}

/** 1.12.2 reads its texts from key=value files. */
/** Texts that newer versions of the game bring and this one does not. */
val newerTexts = mapOf(
    "en_us" to mapOf("options.generic_value" to "%s: %s", "menu.savingLevel" to "Saving world"),
    "es_es" to mapOf("options.generic_value" to "%s: %s", "menu.savingLevel" to "Guardando mundo"),
)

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
        java.setSrcDirs(listOf("src/main/java", mapped.map { it.dir("main/java") }))
        resources.srcDir(oldLanguages)
    }
    test {
        java.setSrcDirs(emptyList<File>())
        resources.setSrcDirs(listOf(generated.resolve("test/resources")))
    }
}
kotlin.sourceSets {
    main { kotlin.setSrcDirs(listOf("src/main/kotlin", "src/main/java", mapped.map { it.dir("main/kotlin") }, mapped.map { it.dir("main/java") })) }
    test { kotlin.setSrcDirs(listOf("src/test/kotlin", mapped.map { it.dir("test/kotlin") })) }
}

java { toolchain { languageVersion = JavaLanguageVersion.of(8) } }

kotlin {
    jvmToolchain(8)
    compilerOptions { jvmTarget = JvmTarget.JVM_1_8 }
}

tasks {
    // RetroFuturaGradle does not know that the Kotlin plugin also adds tasks to its source sets
    named("compileInjectedTagsKotlin") { dependsOn("injectTags") }
    named("compilePatchedMcKotlin") { dependsOn("decompressDecompiledSources") }
    named("compileMcLauncherKotlin") { dependsOn("createMcLauncherFiles") }
    compileKotlin { dependsOn(mapNames) }
    compileJava { dependsOn(mapNames) }
    compileTestKotlin { dependsOn(mapNames) }

    test {
        useJUnitPlatform()
        systemProperty("hopline.relays", "off")
    }

    processResources {
        val props = listOf("mod_id", "mod_name", "version", "description", "mod_author")
            .associateWith { providers.gradleProperty("permalan.res.$it").getOrElse("") }
        inputs.properties(props)
        filesMatching("mcmod.info") { expand(props) }
        from(generated.resolve("main/resources")) { include("assets/permalan/**"); exclude("assets/permalan/lang/**") }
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
        // The Kotlin and the Brigadier inside Hopline
        relocate("kotlin", "dev.hopline.shadow.kotlin")
        relocate("com.mojang.brigadier", "dev.hopline.shadow.brigadier")
        exclude("META-INF/*.kotlin_module")
    }

    named<ReobfuscatedJar>("reobfJar") {
        inputJar = relocatedJar.flatMap { it.archiveFile }
        doLast {
            // Without these the mod loads but none of its mixins do, and nobody says so
            JarFile(archiveFile.get().asFile).use { jar ->
                check(jar.manifest.mainAttributes.getValue("MixinConfigs") == "permalan.mixins.json") { "MixinConfigs is missing from the manifest" }
                checkNotNull(jar.manifest.mainAttributes.getValue("TweakClass")) { "TweakClass is missing from the manifest" }
                checkNotNull(jar.getEntry("permalan.refmap.json")) { "The refmap is missing" }
            }
        }
    }
}
