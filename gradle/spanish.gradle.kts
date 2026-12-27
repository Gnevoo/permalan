// Minecraft falls back to English, not to es_es, when a mod lacks the player's variant of Spanish.
// The jar gets a copy of es_es for each of them, so only es_es is edited. Every loader's build applies this file.
tasks.named<ProcessResources>("processResources") {
    // Argentina, Chile, Ecuador, Mexico, Uruguay, Venezuela and Andalusian: all the ones Minecraft has
    val variants = listOf("es_ar", "es_cl", "es_ec", "es_mx", "es_uy", "es_ve", "esan")
    inputs.property("spanishVariants", variants)
    doLast {
        val spanish = destinationDir.resolve("assets").walkTopDown()
            .filter { it.parentFile.name == "lang" && it.nameWithoutExtension == "es_es" }.toList()
        check(spanish.isNotEmpty()) { "There is no es_es to copy" }
        for (file in spanish) for (variant in variants) {
            file.copyTo(file.resolveSibling("$variant.${file.extension}"), overwrite = true)
        }
    }
}
