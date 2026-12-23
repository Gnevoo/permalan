package dev.permalan.replica

import dev.permalan.util.FileTimes
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * The files of a world outside its region folders: level.dat, players, statistics, data of mods. Compressed files
 * travel uncompressed, or a small change in them would look like a completely new file.
 */
class WorldFiles(private val root: Path, private val regionFolders: () -> Set<String>) {
    /** [sure]: whatever is written from now on gets another time. */
    private data class Stamp(val size: Long, val modified: Long, val sure: Boolean = true)

    private var known: Map<String, Stamp> = emptyMap()

    /** Of the contents that have been sent. */
    private val sent = HashMap<String, Int>()

    /** Takes the files as they are now for already sent. */
    fun baseline() {
        known = list()
        for ((path, stamp) in known) if (!stamp.sure) {
            runCatching { pack(Files.readAllBytes(root.resolve(path))).contentHashCode() }.onSuccess { sent[path] = it }
        }
    }

    /** The files that have changed since the last call; null for those that are gone. Only in [folders], if given. */
    fun changes(folders: List<String>? = null): Map<String, ByteArray?> {
        val inside = { path: String -> folders == null || folders.any { path.startsWith("$it/") } }
        val now = if (folders == null) list() else known.filterKeys { !inside(it) } + folders.fold(emptyMap()) { all, f -> all + list(root.resolve(f)) }
        val out = LinkedHashMap<String, ByteArray?>()
        val seen = HashMap(now)
        for ((path, stamp) in now) {
            val before = known[path]
            if (before == stamp && (stamp.sure || !inside(path))) continue
            val content = try {
                val written = Files.readAllBytes(root.resolve(path))
                pack(written).takeUnless { isCut(path, written, it) && System.currentTimeMillis() - stamp.modified < WRITING_MILLIS }
            } catch (_: IOException) {
                null // locked, or gone in the meantime
            }
            if (content == null) { // next time
                if (before == null) seen.remove(path) else seen[path] = before
                continue
            }
            val hash = content.contentHashCode()
            // Only read again to be sure.
            if (before != null && !before.sure && sent[path] == hash) continue
            out[path] = content
            sent[path] = hash
        }
        for (path in known.keys) if (path !in now) out[path] = null
        known = seen
        return out
    }

    /** The files that have other contents than at the last [changes]. */
    fun writtenSince(): List<String> = list().filter { (path, stamp) ->
        val before = known[path]
        if (before == stamp && stamp.sure) return@filter false
        val hash = sent[path] ?: return@filter before?.size != stamp.size
        runCatching { pack(Files.readAllBytes(root.resolve(path))).contentHashCode() }.getOrNull() != hash
    }.keys.toList()

    private fun list(from: Path = root): Map<String, Stamp> {
        val skip = regionFolders().mapTo(HashSet()) { root.resolve(it).normalize() }
        val out = LinkedHashMap<String, Stamp>()
        if (!Files.isDirectory(from)) return out
        Files.walkFileTree(from, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult =
                if (dir.normalize() in skip) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                val name = file.fileName.toString()
                // Leftovers of Minecraft's own write-then-rename.
                val temporary = name == "session.lock" || name.endsWith(".tmp") || TEMPORARY.matches(name)
                if (!temporary) out[root.relativize(file).toString().replace('\\', '/')] = Stamp(attrs.size(), attrs.lastModifiedTime().toMillis(), FileTimes.isSure(attrs.lastModifiedTime()))
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, e: IOException) = FileVisitResult.CONTINUE
        })
        return out
    }

    companion object {
        /** A file without its end that nobody has touched for longer is simply like that. */
        private const val WRITING_MILLIS = 5_000L

        /** Somebody is writing it: the next host must not get half of a file. */
        private fun isCut(path: String, written: ByteArray, packed: ByteArray): Boolean = when {
            written.isEmpty() -> true
            isGzip(written) -> packed[0].toInt() == 0
            path.endsWith(".json") -> written.lastOrNull { it !in WHITE }?.toInt()?.toChar() !in listOf('}', ']', '"')
            else -> false
        }

        private val WHITE = " \t\r\n".encodeToByteArray().toSet()

        private fun isGzip(content: ByteArray) = content.size > 2 && content[0] == 0x1f.toByte() && content[1] == 0x8b.toByte()

        private val TEMPORARY = Regex("level\\d+\\.dat|[0-9a-f-]{36}-\\d+\\.dat")

        fun pack(content: ByteArray): ByteArray {
            val plain = if (isGzip(content)) runCatching { GZIPInputStream(ByteArrayInputStream(content)).use { it.readBytes() } }.getOrNull() else null
            return if (plain == null) byteArrayOf(0) + content else byteArrayOf(1) + plain
        }

        /** The same for a file that would be compressed on the disk. */
        fun plain(content: ByteArray): ByteArray = byteArrayOf(1) + content

        fun unpack(value: ByteArray): ByteArray {
            if (value.isEmpty()) throw WireException("Empty file message")
            val plain = value.copyOfRange(1, value.size)
            if (value[0].toInt() == 0) return plain
            return ByteArrayOutputStream(plain.size / 3 + 64).also { o -> GZIPOutputStream(o).use { it.write(plain) } }.toByteArray()
        }

        /** Time and weather as they were last, in level.dat. */
        fun putTime(root: Path, value: ByteArray) {
            val file = root.resolve("level.dat")
            val level = dev.hopline.compat.readNbtFile(file)
            val data = level.get("Data") as? net.minecraft.nbt.CompoundTag ?: return
            val time = ChunkNbt.fromBytes(value.copyOfRange(1, value.size))
            for (key in ChunkNbt.keys(time)) if (data.contains(key)) data.put(key, time.get(key)!!)
            dev.hopline.compat.writeNbtFile(level, file)
        }

        /** Writes or deletes a file sent by the host. Never outside [root]. */
        fun apply(root: Path, path: String, value: ByteArray?) {
            val base = root.toAbsolutePath().normalize()
            val target = base.resolve(path).normalize()
            if (!target.startsWith(base) || target == base || path.contains(':')) throw WireException("Path outside the world")
            if (value == null) {
                Files.deleteIfExists(target)
                return
            }
            Files.createDirectories(target.parent)
            val temp = target.resolveSibling(target.fileName.toString() + ".tmp")
            Files.write(temp, unpack(value))
            dev.permalan.util.AtomicFiles.replace(temp, target)
        }
    }
}
