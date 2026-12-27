// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.hooks;

import org.objectweb.asm.Handle;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;

/**
 * Which places in the game the mixins of the fast change of host have really reached. Another mod may have replaced one
 * of them: the game starts anyway, and what depends on it stays off. Knows nothing of the game, it is there before it.
 */
public final class Hooks {
    private static final String MERGED = "Lorg/spongepowered/asm/mixin/transformer/meta/MixinMerged;";
    private static final String INJECTION = "Lorg/spongepowered/asm/mixin/injection/";
    private static final String EXTRAS = "Lcom/llamalad7/mixinextras/injector/";

    /** One mixin in one class. The class may still change until its thread goes on with another one. */
    private record Applied(String mixin, ClassNode target, List<String> handlers, Thread by) {}

    private static final List<Applied> waiting = new ArrayList<>();
    private static final Map<String, Set<String>> expected = new TreeMap<>();
    private static final Set<String> applied = new HashSet<>();
    private static final Map<String, Set<String>> missing = new TreeMap<>();

    private Hooks() {}

    static synchronized void expect(String mixin, String target) {
        expected.computeIfAbsent(mixin, m -> new LinkedHashSet<>()).add(target);
    }

    static synchronized void applied(String mixin, ClassNode mixinNode, ClassNode target) {
        applied.add(mixin + " " + target.name.replace('/', '.'));
        Thread here = Thread.currentThread();
        for (Iterator<Applied> all = waiting.iterator(); all.hasNext(); ) {
            Applied a = all.next();
            if (a.by == here && a.target != target) {
                look(a);
                all.remove();
            }
        }
        List<String> handlers = handlers(mixinNode);
        if (!handlers.isEmpty()) waiting.add(new Applied(mixin, target, handlers, here));
    }

    /**
     * What each of the {@code wanted} mixins should have reached and has not. It can only be told for classes that are there,
     * so those they change are loaded, if they are not yet.
     */
    public static Map<String, Set<String>> missing(ClassLoader loader, Predicate<String> wanted) {
        Map<String, Set<String>> all;
        synchronized (Hooks.class) {
            all = new TreeMap<>(expected);
        }
        all.keySet().removeIf(wanted.negate());
        Set<String> there = new HashSet<>();
        for (Collection<String> targets : all.values()) {
            for (String target : targets) {
                try {
                    Class.forName(target, false, loader);
                    there.add(target);
                } catch (ClassNotFoundException | LinkageError e) {
                    // Of a mod that is not here, or of another version of the game.
                }
            }
        }
        synchronized (Hooks.class) {
            for (Applied a : waiting) if (there.contains(a.target.name.replace('/', '.'))) look(a);
            waiting.clear();
            all.forEach((mixin, targets) -> {
                for (String target : targets) {
                    if (there.contains(target) && !applied.contains(mixin + " " + target)) add(mixin, target + " (not changed at all)");
                }
            });
            Map<String, Set<String>> out = new TreeMap<>(missing);
            out.keySet().removeIf(wanted.negate());
            return out;
        }
    }

    private static void add(String mixin, String what) {
        missing.computeIfAbsent(mixin, m -> new TreeSet<>()).add(what);
    }

    private static void look(Applied a) {
        List<String> lost = unreached(a.target, a.handlers);
        if (lost.isEmpty()) return;
        Set<String> others = others(a.target);
        String by = others.isEmpty() ? " (changed by a mod that leaves no name)" : " (also changed by " + String.join(", ", others) + ")";
        add(a.mixin, a.target.name.replace('/', '.') + ": " + String.join(", ", lost) + by);
    }

    /** The methods of a mixin that have to be called from somewhere in the class it changes. */
    static List<String> handlers(ClassNode mixin) {
        List<String> out = new ArrayList<>();
        for (MethodNode m : mixin.methods) {
            for (AnnotationNode a : annotations(m)) {
                if ((a.desc.startsWith(INJECTION) || a.desc.startsWith(EXTRAS)) && !Integer.valueOf(0).equals(value(a, "require"))) {
                    out.add(m.name);
                    break;
                }
            }
        }
        return out;
    }

    static List<String> unreached(ClassNode target, List<String> handlers) {
        Set<String> called = new HashSet<>();
        for (MethodNode m : target.methods) {
            for (AbstractInsnNode i = m.instructions.getFirst(); i != null; i = i.getNext()) {
                if (i instanceof MethodInsnNode call && call.owner.equals(target.name)) called.add(call.name);
                if (i instanceof InvokeDynamicInsnNode dynamic) {
                    for (Object arg : dynamic.bsmArgs) if (arg instanceof Handle h && h.getOwner().equals(target.name)) called.add(h.getName());
                }
            }
        }
        List<String> out = new ArrayList<>();
        // In the class they have a number in front of the name.
        for (String h : handlers) if (called.stream().noneMatch(c -> c.equals(h) || c.endsWith("$" + h))) out.add(h);
        return out;
    }

    private static Set<String> others(ClassNode target) {
        Set<String> out = new TreeSet<>();
        for (MethodNode m : target.methods) {
            for (AnnotationNode a : annotations(m)) {
                if (a.desc.equals(MERGED) && value(a, "mixin") instanceof String mixin && !mixin.startsWith("dev.permalan.")) out.add(mixin);
            }
        }
        return out;
    }

    private static List<AnnotationNode> annotations(MethodNode m) {
        List<AnnotationNode> out = new ArrayList<>();
        if (m.visibleAnnotations != null) out.addAll(m.visibleAnnotations);
        if (m.invisibleAnnotations != null) out.addAll(m.invisibleAnnotations);
        return out;
    }

    private static Object value(AnnotationNode a, String name) {
        if (a.values != null) for (int i = 0; i + 1 < a.values.size(); i += 2) if (name.equals(a.values.get(i))) return a.values.get(i + 1);
        return null;
    }
}
