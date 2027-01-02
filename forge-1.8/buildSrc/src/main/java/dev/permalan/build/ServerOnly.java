// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.build;

import java.util.HashSet;
import java.util.Set;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Forge removes the members marked {@code @SideOnly(Side.SERVER)} when the game with a window loads a class. They go
 * here too: code that uses one compiles and then stops the game with NoSuchMethodError.
 */
final class ServerOnly {
    private static final String MARK = "Lnet/minecraftforge/fml/relauncher/SideOnly;";

    private ServerOnly() {}

    static byte[] remove(byte[] bytes) {
        ClassReader reader = new ClassReader(bytes);
        Set<String> gone = new HashSet<>();
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            private AnnotationVisitor side(String member, String annotation) {
                if (!annotation.equals(MARK)) return null;
                return new AnnotationVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitEnum(String name, String desc, String value) {
                        if (value.equals("SERVER")) gone.add(member);
                    }
                };
            }

            @Override
            public FieldVisitor visitField(int access, String name, String desc, String signature, Object value) {
                return new FieldVisitor(Opcodes.ASM9) {
                    @Override
                    public AnnotationVisitor visitAnnotation(String annotation, boolean visible) {
                        return side(name + desc, annotation);
                    }
                };
            }

            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public AnnotationVisitor visitAnnotation(String annotation, boolean visible) {
                        return side(name + desc, annotation);
                    }
                };
            }
        }, ClassReader.SKIP_CODE);
        if (gone.isEmpty()) return bytes;

        ClassWriter out = new ClassWriter(0);
        reader.accept(new ClassVisitor(Opcodes.ASM9, out) {
            @Override
            public FieldVisitor visitField(int access, String name, String desc, String signature, Object value) {
                return gone.contains(name + desc) ? null : super.visitField(access, name, desc, signature, value);
            }

            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
                return gone.contains(name + desc) ? null : super.visitMethod(access, name, desc, signature, exceptions);
            }
        }, 0);
        return out.toByteArray();
    }
}
