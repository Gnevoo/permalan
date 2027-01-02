// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.build;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.MethodRemapper;
import org.objectweb.asm.commons.Remapper;

/** Renames classes, fields and methods as an .srg file says, also where a class only inherits them. */
final class Names extends Remapper {
    final Map<String, String> classes = new HashMap<>();
    final Map<String, String> fields = new HashMap<>(); // owner/name
    final Map<String, String> methods = new HashMap<>(); // owner/name desc
    private final Map<String, List<String>> parents = new HashMap<>();
    /** What a class keeps to itself: the classes below it may have another thing with the same name. */
    private final Map<String, Boolean> privates = new HashMap<>();

    /** Lines "CL: old new", "FD: owner/old owner/new" and "MD: owner/old desc owner/new desc". */
    Names read(Iterable<String> srg) {
        for (String line : srg) {
            String[] part = line.trim().split(" ");
            switch (part[0]) {
                case "CL:" -> classes.put(part[1], part[2]);
                case "FD:" -> fields.put(part[1], last(part[2]));
                case "MD:" -> methods.put(part[1] + " " + part[2], last(part[3]));
                default -> { }
            }
        }
        return this;
    }

    static String last(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    /** Has to see every class that takes part, with the names it has before the change. */
    void learn(byte[] bytes) {
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            private String owner;

            @Override
            public void visit(int version, int access, String name, String signature, String parent, String[] interfaces) {
                owner = name;
                List<String> all = new ArrayList<>();
                if (parent != null) all.add(parent);
                all.addAll(List.of(interfaces));
                parents.put(name, all);
            }

            @Override
            public FieldVisitor visitField(int access, String name, String desc, String signature, Object value) {
                if ((access & Opcodes.ACC_PRIVATE) != 0) privates.put(owner + "/" + name, true);
                return null;
            }

            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
                if ((access & Opcodes.ACC_PRIVATE) != 0) privates.put(owner + "/" + name + " " + desc, true);
                return null;
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
    }

    private String find(Map<String, String> table, String owner, String member, boolean own) {
        String key = owner + "/" + member;
        String found = table.get(key);
        if (found != null && (own || !privates.containsKey(key))) return found;
        for (String parent : parents.getOrDefault(owner, List.of())) {
            found = find(table, parent, member, false);
            if (found != null) return found;
        }
        return null;
    }

    @Override
    public String map(String name) {
        String found = classes.get(name);
        if (found != null) return found;
        int inner = name.lastIndexOf('$');
        if (inner <= 0) return name;
        String outer = map(name.substring(0, inner));
        return outer + name.substring(inner);
    }

    @Override
    public String mapFieldName(String owner, String name, String desc) {
        String found = find(fields, owner, name, true);
        return found != null ? found : name;
    }

    @Override
    public String mapMethodName(String owner, String name, String desc) {
        if (name.startsWith("<") || owner.startsWith("[")) return name;
        String found = find(methods, owner, name + " " + desc, true);
        return found != null ? found : name;
    }

    byte[] apply(byte[] bytes) {
        ClassWriter out = new ClassWriter(0);
        new ClassReader(bytes).accept(new ClassRemapper(Opcodes.ASM9, out, this) {
            @Override
            protected MethodVisitor createMethodRemapper(MethodVisitor visitor) {
                return new MethodRemapper(Opcodes.ASM9, visitor, remapper) {
                    /** A lambda's name is the one of the interface's method, which needs the interface and the full description. */
                    @Override
                    public void visitInvokeDynamicInsn(String name, String desc, Handle bootstrap, Object... args) {
                        String mapped = name;
                        if (bootstrap.getOwner().equals("java/lang/invoke/LambdaMetafactory") && args[0] instanceof Type type) {
                            mapped = mapMethodName(Type.getReturnType(desc).getInternalName(), name, type.getDescriptor());
                        }
                        Object[] changed = new Object[args.length];
                        for (int i = 0; i < args.length; i++) changed[i] = remapper.mapValue(args[i]);
                        mv.visitInvokeDynamicInsn(mapped, remapper.mapMethodDesc(desc), (Handle) remapper.mapValue(bootstrap), changed);
                    }
                };
            }
        }, 0);
        return out.toByteArray();
    }
}
