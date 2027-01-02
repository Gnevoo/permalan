plugins {
    java
}

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.ow2.asm:asm-commons:9.8")
    implementation("org.tukaani:xz:1.10") // the .lzma format of Forge's patches
    implementation("org.apache.commons:commons-compress:1.27.1") // pack200, which Java no longer has
}

// Gradle itself may run on any newer Java
java { toolchain { languageVersion = JavaLanguageVersion.of(21) } }
