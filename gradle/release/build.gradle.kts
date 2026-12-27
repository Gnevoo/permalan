import groovy.json.JsonSlurper
import me.modmuss50.mpp.PlatformDependency.DependencyType
import me.modmuss50.mpp.PublishModTask
import me.modmuss50.mpp.ReleaseType

// Uploads what gradle/release-files.gradle left for each variant in -Pfiles=<folder>:
//   bash gradlew -p gradle/release publishModrinth publishCurseforge -Pfiles=build/release -Pupload
// Without -Pupload it is only a dry run. With it, a missing token is an error.
plugins {
    alias(libs.plugins.mod.publish)
}

val files = rootDir.resolve("../..").resolve(providers.gradleProperty("files").get()).canonicalFile
val variants = files.listFiles { file -> file.extension == "json" }.orEmpty().sortedBy { it.name }
check(variants.isNotEmpty()) { "Nothing to upload in $files" }

@Suppress("UNCHECKED_CAST")
fun Map<String, Any?>.strings(key: String) = getValue(key) as List<String>

val modrinthToken = providers.environmentVariable("MODRINTH_TOKEN").filter { it.isNotBlank() }
val curseforgeToken = providers.environmentVariable("CURSEFORGE_TOKEN").filter { it.isNotBlank() }

publishMods {
    changelog = providers.environmentVariable("CHANGELOG")
    dryRun = !providers.gradleProperty("upload").isPresent
}

for (json in variants) {
    @Suppress("UNCHECKED_CAST")
    val info = JsonSlurper().parse(json) as Map<String, Any?>
    val variant = info.getValue("variant") as String
    val jar = files.resolve(info.getValue("file") as String)

    @Suppress("UNCHECKED_CAST")
    for (options in info.getValue("platforms") as List<Map<String, Any?>>) {
        fun me.modmuss50.mpp.PlatformOptions.common() {
            file = jar
            displayName = options.getValue("displayName") as String
            version = options.getValue("version") as String
            type = ReleaseType.valueOf(options.getValue("releaseType") as String)
            modLoaders = options.strings("modLoaders")
        }

        @Suppress("UNCHECKED_CAST")
        val dependencies = (options.getValue("dependencies") as List<Map<String, String>>)
            .map { it.getValue("slug") to DependencyType.valueOf(it.getValue("type")) }

        when (val store = options.getValue("type") as String) {
            "modrinth" -> publishMods.modrinth("modrinth-$variant") {
                common()
                accessToken = modrinthToken
                projectId = options.getValue("projectId") as String
                minecraftVersions = options.strings("minecraftVersions")
                for ((slug, type) in dependencies) addInternal(type, arrayOf(slug))
                // Only to try the uploads against a server of one's own
                providers.gradleProperty("modrinthApi").orNull?.let { apiEndpoint = it }
            }
            "curseforge" -> publishMods.curseforge("curseforge-$variant") {
                common()
                accessToken = curseforgeToken
                projectId = options.getValue("projectId") as String
                minecraftVersions = options.strings("minecraftVersions")
                javaVersions = options.strings("javaVersions").map(JavaVersion::valueOf)
                client = options.getValue("client") as Boolean
                server = options.getValue("server") as Boolean
                for ((slug, type) in dependencies) addInternal(type, arrayOf(slug))
                providers.gradleProperty("curseforgeApi").orNull?.let { apiEndpoint = it }
            }
            else -> error("Unknown store: $store")
        }
    }
}

for (store in listOf("Modrinth", "Curseforge")) {
    tasks.register("publish$store") {
        group = "publishing"
        dependsOn(tasks.withType<PublishModTask>().matching { it.name.startsWith("publish$store-") })
    }
}
