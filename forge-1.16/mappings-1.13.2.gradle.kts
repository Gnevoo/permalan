// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.Opcodes

// Mojang published the names of its code from 1.14.4 on. This works out the ones of 1.13.2: MCP's own names (func_123_a)
// stay the same from one version to the next, so whatever has the same one in both versions is the same thing. What
// 1.14 rewrote (most of the GUI) is named by hand in names-1.13.2.txt. See DECISIONS.md.

buildscript {
    repositories { maven("https://maven.fabricmc.net/") }
    dependencies { classpath("org.ow2.asm:asm:9.8") }
}

/** MCP's names: obfuscated class -> name, and (class, obfuscated member, method descriptor or "") -> name. */
class Mcp(zip: File) {
    val classes = LinkedHashMap<String, String>()
    val members = LinkedHashMap<Member, String>()

    init {
        val lines = ZipFile(zip).use { z -> z.getInputStream(z.getEntry("config/joined.tsrg")).bufferedReader().readLines() }
        var owner = ""
        for (line in lines) {
            val parts = line.trim().split(' ')
            if (!line.startsWith("\t")) {
                owner = parts[0]
                classes[owner] = parts[1]
            } else {
                members[Member(owner, parts[0], if (parts.size == 3) parts[1] else "")] = parts.last()
            }
        }
    }
}

data class Member(val owner: String, val name: String, val descriptor: String)

/** Mojang's own list for 1.14.4 (ProGuard's format): name -> obfuscated name. */
class Mojang(list: File) {
    val classes = LinkedHashMap<String, String>()
    val members = LinkedHashMap<Member, String>()

    init {
        val lines = list.readLines().filter { !it.startsWith("#") }
        for (line in lines) if (!line.startsWith(" ")) {
            val (name, obfuscated) = line.removeSuffix(":").split(" -> ")
            classes[name.replace('.', '/')] = obfuscated.replace('.', '/')
        }
        var owner = ""
        for (line in lines) {
            if (!line.startsWith(" ")) {
                owner = line.removeSuffix(":").substringAfter(" -> ").replace('.', '/')
                continue
            }
            val (declaration, obfuscated) = line.trim().split(" -> ")
            val (type, name) = declaration.replace(Regex("^\\d+:\\d+:"), "").split(' ', limit = 2)
            val descriptor = if ('(' !in name) "" else name.substringAfter('(').removeSuffix(")").split(',')
                .filter { it.isNotEmpty() }.joinToString("", "(", ")") { descriptor(it) } + descriptor(type)
            members[Member(owner, obfuscated, descriptor)] = name.substringBefore('(')
        }
    }

    private fun descriptor(type: String): String {
        val element = type.replace("[]", "")
        val name = element.replace('.', '/')
        return "[".repeat((type.length - element.length) / 2) + (PRIMITIVES[element] ?: "L${classes[name] ?: name};")
    }

    private companion object {
        val PRIMITIVES = mapOf(
            "void" to "V", "int" to "I", "boolean" to "Z", "byte" to "B", "char" to "C", "short" to "S", "long" to "J",
            "float" to "F", "double" to "D",
        )
    }
}

// Not as dependencies: Loom needs the repositories untouched when it starts
fun mcpConfig(sha1: String, version: String): File =
    download("https://maven.minecraftforge.net/de/oceanlabs/mcp/mcp_config/$version/mcp_config-$version.zip", sha1)

fun mojangFile(sha1: String, name: String): File = download("https://piston-data.mojang.com/v1/objects/$sha1/$name", sha1)

fun download(url: String, sha1: String): File {
    val name = url.substringAfterLast('/')
    val file = gradle.gradleUserHomeDir.resolve("caches/hopline/$sha1/$name")
    if (file.exists()) return file
    val bytes = URI(url).toURL().openStream().use { it.readBytes() }
    val actual = MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }
    check(actual == sha1) { "$name is damaged: $actual instead of $sha1" }
    file.parentFile.mkdirs()
    val part = File.createTempFile(name, ".part", file.parentFile)
    part.writeBytes(bytes)
    part.renameTo(file)
    return file
}

/** The types of the fields, which MCP's list does not have. */
fun fieldTypes(jars: List<File>, classes: Set<String>): Map<Member, String> {
    val types = HashMap<Member, String>()
    for (jar in jars) ZipFile(jar).use { zip ->
        for (entry in zip.entries()) {
            val owner = entry.name.removeSuffix(".class")
            if (owner == entry.name || owner !in classes) continue
            ClassReader(zip.getInputStream(entry).use { it.readBytes() }).accept(object : ClassVisitor(Opcodes.ASM9) {
                override fun visitField(access: Int, name: String, descriptor: String, signature: String?, value: Any?): FieldVisitor? {
                    types[Member(owner, name, "")] = descriptor
                    return null
                }
            }, ClassReader.SKIP_CODE)
        }
    }
    return types
}

/** 0 to 1: how many words two class names share. */
fun likeness(one: String, other: String): Double {
    val a = Regex("[A-Z][a-z]*").findAll(one.substringAfterLast('/')).map { it.value }.toList()
    val b = Regex("[A-Z][a-z]*").findAll(other.substringAfterLast('/')).map { it.value }.toList()
    return if (a.isEmpty() && b.isEmpty()) 0.0 else 2.0 * a.count { it in b } / (a.size + b.size)
}

fun generate(byHand: File, folder: File) {
    val old = Mcp(mcpConfig("b2e3d59e19521e1040e11d97db22d41bb9065a38", "1.13.2-20190213.203750"))
    val new = Mcp(mcpConfig("1646ace86633cd91206fdba2e460a12a19e32505", "1.14.4-20190829.143755"))
    val mojang = Mojang(mojangFile("6073e4ba6949217eb708c4512be2ccc1850a603f", "client.txt"))

    // What each of MCP's stable names is called by Mojang, and in which classes of 1.14.4 it is
    val memberNames = HashMap<String, String>()
    val ownersInNew = HashMap<String, LinkedHashSet<String>>()
    for ((member, mcpName) in new.members) {
        mojang.members[member]?.let { memberNames[mcpName] = it }
        ownersInNew.getOrPut(mcpName) { LinkedHashSet() }.add(member.owner)
    }
    val mojangClass = mojang.classes.entries.associate { (name, obfuscated) -> obfuscated to name }
    val sameMcpClass = new.classes.entries.mapNotNull { (obfuscated, mcp) -> mojangClass[obfuscated]?.let { mcp to it } }.toMap()
    // Two methods of 1.13.2 whose new names another one in the same family already has
    for (member in listOf(Member("dfa", "a", ""), Member("aph", "p", ""))) {
        for ((other, mcpName) in old.members) {
            if (other.owner == member.owner && other.name == member.name && memberNames[mcpName] in listOf("rotate", "getMaxSpeed")) memberNames -= mcpName
        }
    }
    val classByHand = HashMap<String, String>()
    for (line in byHand.readLines()) {
        if (line.startsWith("#") || line.isBlank()) continue
        val (mcp, name) = line.split(' ')
        if ('/' in mcp) classByHand[mcp] = name else memberNames[mcp] = name
    }

    // A class is the one of 1.14.4 it shares the most members with
    class Match(val score: Double, val obfuscated: String, val name: String)
    val matches = ArrayList<Match>()
    val shared = HashMap<String, LinkedHashMap<String, Double>>()
    for ((member, mcpName) in old.members) {
        if (!mcpName.startsWith("func_") && !mcpName.startsWith("field_")) continue
        val owners = ownersInNew[mcpName] ?: continue
        for (owner in owners) shared.getOrPut(member.owner) { LinkedHashMap() }.merge(owner, 1.0 / owners.size, Double::plus)
    }
    for ((obfuscated, mcp) in old.classes) {
        classByHand[mcp]?.let { matches += Match(2e9, obfuscated, it) }
        sameMcpClass[mcp]?.let { matches += Match(1e9, obfuscated, it) }
        for ((candidate, score) in shared[obfuscated].orEmpty()) {
            // Equally good ones (an item and the item that extends it): the one with the most similar name
            if (score >= 0.4) mojangClass[candidate]?.let { matches += Match(score + likeness(mcp, it) / 100, obfuscated, it) }
        }
    }
    val matched = HashMap<String, String>()
    val taken = HashSet<String>()
    for (match in matches.sortedByDescending { it.score }) {
        if (match.obfuscated in matched || match.name in taken) continue
        matched[match.obfuscated] = match.name
        taken += match.name
    }
    // An inner class goes with its outer one
    val classNames = HashMap<String, String>()
    taken.clear()
    for ((obfuscated, mcp) in old.classes.entries.sortedBy { (_, mcp) -> mcp.count { it == '$' } }) {
        var name = matched[obfuscated] ?: mcp
        val outer = classNames[obfuscated.substringBeforeLast('$', "")]
        if ('$' in mcp && outer != null && mcp !in classByHand) name = outer + '$' + (if ('$' in name) name else mcp).substringAfterLast('$')
        val wanted = name
        var number = 2
        while (!taken.add(name)) name = wanted + number++
        classNames[obfuscated] = name
    }

    val fieldTypes = fieldTypes(
        listOf(mojangFile("30bfe37a8db404db11c7edf02cb5165817afb4d9", "client.jar"), mojangFile("3737db93722a9e39eeada7c27e7aca28b144ffa7", "server.jar")), old.classes.keys,
    )
    val membersOf = old.members.entries.groupBy { it.key.owner }

    // Loom also wants Fabric's in-between names, which start at 1.14: any unique ones will do
    val numbers = old.classes.keys.withIndex().associate { (number, name) -> name to "net/minecraft/class_$number" }
    ZipOutputStream(folder.resolve("names.jar").outputStream()).use { zip ->
        zip.putNextEntry(ZipEntry("mappings/mappings.tiny"))
        val out = zip.bufferedWriter()
        out.write("tiny\t2\t0\tofficial\tintermediary\tnamed\n")
        for (owner in old.classes.keys) {
            val outermost = owner.substringBefore('$')
            out.write("c\t$owner\t${owner.replaceFirst(outermost, numbers.getValue(outermost))}\t${classNames[owner]}\n")
            for ((member, mcpName) in membersOf[owner].orEmpty()) {
                val field = member.descriptor.isEmpty()
                val type = if (field) fieldTypes[member] ?: continue else member.descriptor
                val between = mcpName.replace("func_", "method_")
                out.write("\t${if (field) "f" else "m"}\t$type\t${member.name}\t$between\t${memberNames[mcpName] ?: mcpName}\n")
            }
        }
        out.flush()
    }
    // The same again, for the part of Loom that asks Mojang
    folder.resolve("mojmap.tsrg2").bufferedWriter().use { out ->
        out.write("tsrg2 official named\n")
        for (owner in old.classes.keys) {
            out.write("$owner ${classNames[owner]}\n")
            for ((member, mcpName) in membersOf[owner].orEmpty()) {
                val type = member.descriptor.ifEmpty { fieldTypes[member] ?: continue }
                out.write("\t${member.name} $type ${memberNames[mcpName] ?: mcpName}\n")
            }
        }
    }
}

val names = file("names-1.13.2.txt")
val script = file("mappings-1.13.2.gradle.kts")
val key = MessageDigest.getInstance("SHA-1").digest(names.readBytes() + script.readBytes()).joinToString("") { "%02x".format(it) }.take(12)
val folder = gradle.gradleUserHomeDir.resolve("caches/hopline/names/1.13.2-$key")
if (!folder.resolve("done").exists()) {
    folder.mkdirs()
    generate(names, folder)
    folder.resolve("done").createNewFile()
}
// As a dependency with a version of its own: Loom keeps what it makes for each one
repositories {
    exclusiveContent {
        forRepository {
            ivy(folder.parentFile) {
                patternLayout { artifact("[revision]/[artifact].[ext]") }
                metadataSources { artifact() }
            }
        }
        filter { includeModule("dev.hopline", "names") }
    }
}
extra["names1132"] = "dev.hopline:names:${folder.name}"
extra["names1132ForLoom"] = folder.resolve("mojmap.tsrg2")
