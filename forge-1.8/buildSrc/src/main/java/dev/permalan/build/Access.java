// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.build;

import java.util.HashMap;
import java.util.Map;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Forge's access transformer: what it makes public while the game runs has to be public here too. */
final class Access {
    private final Map<String, String> rules = new HashMap<>();

    Access(Iterable<String> lines) {
        for (String line : lines) {
            String text = line.replaceAll("#.*", "").trim();
            if (text.isEmpty()) continue;
            String[] part = text.split("\\s+", 3);
            String owner = part[1].replace('.', '/');
            rules.put(part.length == 2 ? owner : owner + " " + part[2].replace('.', '/').replace(" ", ""), part[0]);
        }
    }

    private int change(int access, String key, String any) {
        String rule = rules.getOrDefault(key, any == null ? null : rules.get(any));
        if (rule == null) return access;
        int out = access;
        if (rule.startsWith("public")) {
            out = out & ~(Opcodes.ACC_PRIVATE | Opcodes.ACC_PROTECTED) | Opcodes.ACC_PUBLIC;
        } else if (rule.startsWith("protected") && (access & Opcodes.ACC_PUBLIC) == 0) {
            out = out & ~Opcodes.ACC_PRIVATE | Opcodes.ACC_PROTECTED;
        }
        return rule.endsWith("-f") ? out & ~Opcodes.ACC_FINAL : out;
    }

    byte[] apply(byte[] bytes) {
        ClassWriter out = new ClassWriter(0);
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9, out) {
            private String owner;

            @Override
            public void visit(int version, int access, String name, String signature, String parent, String[] interfaces) {
                owner = name;
                super.visit(version, change(access, name, null), name, signature, parent, interfaces);
            }

            @Override
            public void visitInnerClass(String name, String outer, String inner, int access) {
                super.visitInnerClass(name, outer, inner, change(access, name, null));
            }

            @Override
            public FieldVisitor visitField(int access, String name, String desc, String signature, Object value) {
                return super.visitField(change(access, owner + " " + name, owner + " *"), name, desc, signature, value);
            }

            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
                return super.visitMethod(change(access, owner + " " + name + desc, owner + " *()"), name, desc, signature, exceptions);
            }
        }, 0);
        return out.toByteArray();
    }
}
