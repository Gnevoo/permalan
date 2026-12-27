// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.hooks

import dev.permalan.handoff.Reach
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.objectweb.asm.Handle
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.AnnotationNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InsnNode
import org.objectweb.asm.tree.InvokeDynamicInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode

class HooksTest {
    private val inject = "Lorg/spongepowered/asm/mixin/injection/Inject;"
    private val wrap = "Lcom/llamalad7/mixinextras/injector/wrapoperation/WrapOperation;"

    private fun type(name: String) = ClassNode().also { it.name = name }

    private fun ClassNode.method(name: String, annotation: AnnotationNode? = null, fill: MethodNode.() -> Unit = {}) {
        methods.add(MethodNode(Opcodes.ACC_PUBLIC, name, "()V", null, null).also {
            if (annotation != null) it.visibleAnnotations = mutableListOf(annotation)
            it.fill()
            it.instructions.add(InsnNode(Opcodes.RETURN))
        })
    }

    private fun MethodNode.call(owner: String, name: String) = instructions.add(MethodInsnNode(Opcodes.INVOKEVIRTUAL, owner, name, "()V", false))

    @Test
    fun `only what has to be reached is asked for`() {
        val mixin = type("M")
        mixin.method("needed", AnnotationNode(inject))
        mixin.method("wrapped", AnnotationNode(wrap))
        mixin.method("optional", AnnotationNode(inject).also { it.values = mutableListOf<Any>("require", 0) })
        mixin.method("helper")
        mixin.method("shadowed", AnnotationNode("Lorg/spongepowered/asm/mixin/Shadow;"))
        assertEquals(listOf("needed", "wrapped"), Hooks.handlers(mixin))
    }

    @Test
    fun `a handler that nothing calls has not been reached`() {
        val target = type("T")
        target.method("tick") {
            call("T", "handler\$zza000\$permalan\$first")
            call("Other", "handler\$zza000\$permalan\$third")
            instructions.add(InvokeDynamicInsnNode("call", "()V", Handle(Opcodes.H_INVOKESTATIC, "X", "x", "()V", false), Handle(Opcodes.H_INVOKEVIRTUAL, "T", "wrapOperation\$zza000\$permalan\$second", "()V", false)))
        }
        target.method("handler\$zza000\$permalan\$third")
        assertEquals(listOf("permalan\$third"), Hooks.unreached(target, listOf("permalan\$first", "permalan\$second", "permalan\$third")))
    }

    @Test
    fun `what is left out depends on the place that is missing`() {
        assertEquals(Reach.Need.COPY, Reach.need("dev.permalan.mixin.ReplicaChunkSaveMixin"))
        assertEquals(Reach.Need.STAY, Reach.need("dev.permalan.mixin.SeamlessJoinMixin"))
        assertEquals(Reach.Need.NOTHING, Reach.need("dev.permalan.mixin.XaeroRegionMixin"))
        assertEquals(Reach.Need.NOTHING, Reach.need("dev.permalan.mixin.SeamlessForgivingMixin"))
        assertEquals(Reach.Need.COPY, Reach.need("dev.permalan.mixin.SomethingNew"))
    }

    /** Or a mixin of today's name would quietly count as something else. */
    @Test
    fun `every mixin is in one list, and only the old ones keep the game from starting`() {
        fun names(file: String) = Regex("\"(\\w+(?:Mixin|Accessor))\"").findAll(javaClass.getResource("/$file")!!.readText()).map { it.groupValues[1] }.toList()
        val always = names("permalan.mixins.json")
        val handoff = names("permalan.handoff.mixins.json")
        assertEquals(20, always.size)
        assertEquals(emptySet(), always intersect handoff.toSet())
        assertEquals(handoff.size, handoff.toSet().size)
        for (need in Reach.Need.entries) assertTrue(handoff.any { Reach.need(it) == need })
        assertEquals(emptyList(), Reach.named.filter { it !in handoff })
    }
}
