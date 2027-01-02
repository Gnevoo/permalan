// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.build;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarInputStream;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.zip.Adler32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.apache.commons.compress.compressors.pack200.Pack200CompressorInputStream;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
import org.tukaani.xz.LZMAInputStream;

/**
 * Makes what the mod is compiled against, for the versions no maintained Gradle plugin knows (1.8.9 to 1.11.2): the
 * client with Forge's own binary patches and access changes, under MCP names. Nothing is decompiled. PermaLAN runs in
 * the client only, which also has the integrated server.
 */
public final class OldMinecraft {
    private OldMinecraft() {
    }

    /**
     * @param client the game's jar, as Mojang serves it
     * @param forge Forge's universal jar
     * @param srg MCP's zip with joined.srg
     * @param csv MCP's zips with fields.csv and methods.csv; the names of the last ones win
     * @param jar where the classes go
     * @param names where the .srg file from MCP names to the ones of the running game goes
     */
    public static void prepare(File client, File forge, File srg, List<File> csv, File jar, File names) throws IOException {
        Map<String, byte[]> classes = new TreeMap<>();
        readClasses(client, classes);
        patch(forge, classes);
        readClasses(forge, classes);

        List<String> joined = lines(srg, "joined.srg");
        Names toSrg = new Names().read(joined);
        for (byte[] bytes : classes.values()) toSrg.learn(bytes);
        Access access = new Access(lines(forge, "forge_at.cfg"));
        Map<String, String> mcp = readableNames(csv);
        Remapper toMcp = toReadable(mcp);

        Files.createDirectories(jar.toPath().getParent());
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar.toPath()))) {
            for (byte[] bytes : classes.values()) {
                byte[] opened = ServerOnly.remove(access.apply(toSrg.apply(bytes)));
                ClassWriter writer = new ClassWriter(0);
                ClassReader reader = new ClassReader(opened);
                reader.accept(new ClassRemapper(writer, toMcp), 0);
                put(out, reader.getClassName() + ".class", writer.toByteArray());
            }
        }

        List<String> back = new ArrayList<>();
        for (String name : Collections.unmodifiableCollection(new TreeMap<>(toSrg.classes).values())) back.add("CL: " + name + " " + name);
        for (String line : joined) {
            String[] part = line.trim().split(" ");
            if (part[0].equals("FD:")) {
                back.add("FD: " + inMcp(part[2], mcp) + " " + part[2]);
            } else if (part[0].equals("MD:")) {
                back.add("MD: " + inMcp(part[3], mcp) + " " + part[4] + " " + part[3] + " " + part[4]);
            }
        }
        Files.write(names.toPath(), back);
    }

    /**
     * The readable names for a mod's jar that has the ones of the running game (Hopline), to compile against it.
     *
     * @param csv the same as in {@link #prepare}
     */
    public static void readable(File mod, List<File> csv, File result) throws IOException {
        Remapper toMcp = toReadable(readableNames(csv));
        Files.createDirectories(result.toPath().getParent());
        try (JarFile in = new JarFile(mod); JarOutputStream out = new JarOutputStream(Files.newOutputStream(result.toPath()))) {
            for (JarEntry entry : Collections.list(in.entries())) {
                if (entry.isDirectory() || entry.getName().equals(JarFile.MANIFEST_NAME)) continue;
                byte[] bytes = read(in, entry);
                if (entry.getName().endsWith(".class")) {
                    ClassWriter writer = new ClassWriter(0);
                    new ClassReader(bytes).accept(new ClassRemapper(writer, toMcp), 0);
                    bytes = writer.toByteArray();
                }
                put(out, entry.getName(), bytes);
            }
        }
    }

    private static Map<String, String> readableNames(List<File> csv) throws IOException {
        Map<String, String> mcp = new HashMap<>();
        for (File zip : csv) {
            for (String file : List.of("fields.csv", "methods.csv")) {
                for (String line : lines(zip, file)) {
                    String[] part = line.split(",", 3);
                    mcp.put(part[0], part[1]);
                }
            }
        }
        return mcp;
    }

    /** MCP gives every member its own number, so no class is needed to know which one it is. */
    private static Remapper toReadable(Map<String, String> mcp) {
        return new Remapper() {
            @Override
            public String mapFieldName(String owner, String name, String desc) {
                return mcp.getOrDefault(name, name);
            }

            @Override
            public String mapMethodName(String owner, String name, String desc) {
                return mcp.getOrDefault(name, name);
            }

            @Override
            public String mapInvokeDynamicMethodName(String name, String desc) {
                return mcp.getOrDefault(name, name);
            }
        };
    }

    private static String inMcp(String member, Map<String, String> mcp) {
        String name = Names.last(member);
        return member.substring(0, member.length() - name.length()) + mcp.getOrDefault(name, name);
    }

    /**
     * Gives a finished mod jar the names of the running game.
     *
     * @param names from {@link #prepare}
     * @param mixins what Mixin's annotation processor found out about shadowed members
     * @param classes what the mod was compiled against
     */
    public static void rename(File mod, File names, File mixins, List<File> classes, File result) throws IOException {
        Names table = new Names().read(Files.readAllLines(names.toPath()));
        if (mixins.isFile()) table.read(Files.readAllLines(mixins.toPath()));
        Map<String, byte[]> known = new TreeMap<>();
        for (File jar : classes) readClasses(jar, known);
        readClasses(mod, known);
        for (byte[] bytes : known.values()) table.learn(bytes);

        Files.createDirectories(result.toPath().getParent());
        try (JarFile in = new JarFile(mod); JarOutputStream out = new JarOutputStream(Files.newOutputStream(result.toPath()))) {
            Manifest manifest = in.getManifest();
            if (manifest != null) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                manifest.write(bytes);
                put(out, JarFile.MANIFEST_NAME, bytes.toByteArray());
            }
            for (JarEntry entry : Collections.list(in.entries())) {
                if (entry.isDirectory() || entry.getName().equals(JarFile.MANIFEST_NAME)) continue;
                byte[] bytes = read(in, entry);
                put(out, entry.getName(), entry.getName().endsWith(".class") ? table.apply(bytes) : bytes);
            }
        }
    }

    /** As Forge does when the game starts: each patch has the class it changes, its checksum and the differences. */
    private static void patch(File forge, Map<String, byte[]> classes) throws IOException {
        byte[] packed;
        try (ZipFile zip = new ZipFile(forge)) {
            packed = new LZMAInputStream(new ByteArrayInputStream(read(zip, zip.getEntry("binpatches.pack.lzma")))).readAllBytes();
        }
        int applied = 0;
        try (URLClassLoader loader = new URLClassLoader(new URL[] {forge.toURI().toURL()}, null);
             JarInputStream patches = new JarInputStream(new Pack200CompressorInputStream(new ByteArrayInputStream(packed)))) {
            Class<?> type = loader.loadClass("net.minecraftforge.fml.repackage.com.nothome.delta.GDiffPatcher");
            Object patcher = type.getConstructor().newInstance();
            Method apply = type.getMethod("patch", byte[].class, InputStream.class, OutputStream.class);
            for (JarEntry entry; (entry = patches.getNextJarEntry()) != null; ) {
                if (!entry.getName().startsWith("binpatch/client/") || !entry.getName().endsWith(".binpatch")) continue;
                DataInputStream in = new DataInputStream(new ByteArrayInputStream(patches.readAllBytes()));
                in.readUTF();
                String source = in.readUTF().replace('.', '/');
                in.readUTF();
                byte[] before = new byte[0];
                if (in.readBoolean()) {
                    before = classes.get(source);
                    int checksum = in.readInt();
                    if (before == null) throw new IOException("The game has no class " + source);
                    Adler32 found = new Adler32();
                    found.update(before);
                    if ((int) found.getValue() != checksum) throw new IOException("Another version of the class " + source);
                }
                byte[] difference = new byte[in.readInt()];
                in.readFully(difference);
                ByteArrayOutputStream after = new ByteArrayOutputStream();
                apply.invoke(patcher, before, new ByteArrayInputStream(difference), after);
                classes.put(source, after.toByteArray());
                applied++;
            }
        } catch (ReflectiveOperationException e) {
            throw new IOException("Forge's patches could not be applied", e);
        }
        if (applied == 0) throw new IOException("Forge's jar has no patches");
    }

    private static void readClasses(File jar, Map<String, byte[]> classes) throws IOException {
        try (ZipFile zip = new ZipFile(jar)) {
            for (ZipEntry entry : Collections.list(zip.entries())) {
                String name = entry.getName();
                if (!name.endsWith(".class") || name.startsWith("META-INF/")) continue;
                classes.put(name.substring(0, name.length() - 6), read(zip, entry));
            }
        }
    }

    private static List<String> lines(File zip, String name) throws IOException {
        try (ZipFile in = new ZipFile(zip)) {
            return new String(read(in, in.getEntry(name)), StandardCharsets.UTF_8).lines().toList();
        }
    }

    private static byte[] read(ZipFile zip, ZipEntry entry) throws IOException {
        try (InputStream in = zip.getInputStream(entry)) {
            return in.readAllBytes();
        }
    }

    /** Always the same date: the same input gives the same jar. */
    private static void put(JarOutputStream out, String name, byte[] bytes) throws IOException {
        JarEntry entry = new JarEntry(name);
        entry.setTimeLocal(java.time.LocalDateTime.of(1980, 2, 1, 0, 0));
        out.putNextEntry(entry);
        out.write(bytes);
        out.closeEntry();
    }
}
