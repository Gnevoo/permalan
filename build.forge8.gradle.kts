plugins {
    // Only for the source sets Stonecutter generates; the compiling happens in the forge-1.12 build
    java
    kotlin("jvm")
    id("me.modmuss50.mod-publish-plugin")
}

// Forge 1.8.9 to 1.11.2: this project generates the sources and hands them to the separate build in forge-1.8, which
// adapts them, with the ones of 1.12.2 (forge-1.12), to what each version has (see DECISIONS.md).
version = sc.properties["mod.version"]
val minecraft = sc.current.version

// One at a time: every nested build starts by building forge-1.8/buildSrc, and two at once write the same files.
abstract class OneAtATime : BuildService<BuildServiceParameters.None>
val oneAtATime = gradle.sharedServices.registerIfAbsent("forge-1.8", OneAtATime::class) { maxParallelUsages = 1 }

fun nested(name: String, vararg nestedTasks: String) = tasks.register<GradleBuild>(name) {
    // Both: the nested build reads the generated main and test sources from disk.
    dependsOn("stonecutterGenerate", "stonecutterGenerateTest")
    usesService(oneAtATime)
    setDir(rootProject.file("forge-1.8"))
    buildName = "forge-$minecraft-$name" // two builds of one folder need different names
    setTasks(nestedTasks.toList())
    // The versions share the folder: with one build history, each would delete the classes of the previous one
    startParameter.projectCacheDir = layout.buildDirectory.dir("forge-gradle").get().asFile
    startParameter.projectProperties = mapOf(
        "permalan.sources" to layout.buildDirectory.dir("generated/stonecutter").get().asFile.path,
        "permalan.mod_version" to sc.properties["mod.version"].toString(),
        "permalan.build" to layout.buildDirectory.dir("forge").get().asFile.path,
        "permalan.minecraft" to minecraft,
        "permalan.forge" to sc.properties["deps.forge"].toString(),
        "permalan.client" to sc.properties["deps.client"].toString(),
        "permalan.mcp" to sc.properties["deps.mcp"].toString(),
        "permalan.mixinbooter" to sc.properties["deps.mixinbooter"].toString(),
        "permalan.res.mod_id" to sc.properties["mod.id"].toString(),
        "permalan.res.mod_name" to sc.properties["mod.name"].toString(),
        "permalan.res.version" to sc.properties["mod.version"].toString(),
        "permalan.res.description" to sc.properties["mod.description"].toString(),
        "permalan.res.mod_author" to sc.properties["mod.author"].toString(),
        "permalan.res.license" to sc.properties["mod.license"].toString(),
        "permalan.res.hopline_version" to libs.versions.old.forge.hopline.get(),
        "permalan.repo" to providers.gradleProperty("hopline.repo").getOrElse(""),
    )
}

val forgeJar = nested("forgeJar", "reobfJar")
val forgeTest = nested("forgeTest", "test")
forgeTest {
    mustRunAfter(forgeJar)
    val sources = layout.buildDirectory.dir("generated/stonecutter/test/kotlin")
    // Without sources the nested test task is skipped, which looks like a pass
    doFirst { check(!sources.get().asFileTree.isEmpty) { "The test sources were not generated" } }
}

tasks {
    // Nothing is compiled here.
    listOf(compileJava, compileTestJava, compileKotlin, compileTestKotlin, processResources, processTestResources, jar, test).forEach { it { enabled = false } }

    val copyJar = register<Copy>("copyJar") {
        dependsOn(forgeJar)
        from(layout.buildDirectory.file("forge/libs/permalan-forge-$minecraft-${sc.properties["mod.version"]}.jar"))
        into(layout.buildDirectory.dir("libs"))
        doLast { check(!outputs.files.asFileTree.isEmpty) { "The nested build left no jar" } }
    }
    assemble { dependsOn(copyJar) }
    check { dependsOn(forgeTest) }

    register<Copy>("buildAndCollect") {
        group = "build"
        description = "Builds the mod jar and copies it to build/libs/{mod version}/"
        dependsOn(copyJar)
        from(layout.buildDirectory.dir("libs")) { include("*.jar") }
        into(rootProject.layout.buildDirectory.dir("libs/${sc.properties["mod.version"]}"))
    }
}

// Publishing to Modrinth and CurseForge: `./gradlew publishMods` (tokens come from the environment).
publishMods {
    file = layout.file(tasks.named<Copy>("copyJar").map { it.outputs.files.singleFile.resolve("permalan-forge-$minecraft-${sc.properties["mod.version"]}.jar") })
    displayName = "PermaLAN ${sc.properties["mod.version"]} (Forge $minecraft)"
    version = "${sc.properties["mod.version"]}+$minecraft-forge"
    changelog = providers.environmentVariable("CHANGELOG").orElse("See https://github.com/Gnevoo/permalan/releases")
    type = STABLE
    modLoaders.add("forge")
    dryRun = providers.environmentVariable("MODRINTH_TOKEN").orNull == null ||
        sc.properties["publish.modrinth"].isBlank()

    val mcReleases = sc.properties.rawOrNull("mod", "mc_releases")?.asList().orEmpty().map { it.toString() }

    modrinth {
        accessToken = providers.environmentVariable("MODRINTH_TOKEN")
        projectId = sc.properties["publish.modrinth"]
        minecraftVersions.addAll(mcReleases)
        requires("hopline")
    }
    curseforge {
        accessToken = providers.environmentVariable("CURSEFORGE_TOKEN")
        projectId = sc.properties["publish.curseforge"]
        minecraftVersions.addAll(mcReleases)
        javaVersions.add(JavaVersion.VERSION_1_8)
        clientRequired = true
        serverRequired = false
        requires("hopline")
    }
}

apply(from = rootProject.file("gradle/release-files.gradle"))
