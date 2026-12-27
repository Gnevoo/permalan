// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import com.mojang.blaze3d.systems.RenderSystem
import dev.permalan.PermaLan
//? if <1.21.5
import net.minecraft.client.Minecraft

/** What a frame leaves open when a mod breaks it off in the middle, and the next ones would go wrong with. Client thread. */
internal object Unfinished {
    /** Where the next frame has to start: see [close]. */
    fun before(): Any? =
        //? if >=1.20.5 {
        null
        //?} else
        //RenderSystem.getModelViewStack().last()

    fun close(before: Any?) {
        //? if >=1.20.5 {
        put { RenderSystem.getModelViewStack().clear() }
        //?} else {
        /*put {
            val stack = RenderSystem.getModelViewStack()
            while (stack.last() !== before && !stack.clear()) stack.popPose()
            if (stack.clear()) stack.setIdentity()
        }
        *///?}
        //? if <1.21.5 {
        put { RenderSystem.applyModelViewMatrix() }
        put {
            //? if >=1.21 {
            com.mojang.blaze3d.vertex.Tesselator.getInstance().clear()
            //?} else {
            /*val builder = com.mojang.blaze3d.vertex.Tesselator.getInstance().builder
            if (builder.building()) builder.endOrDiscardIfEmpty()?.release()
            *///?}
        }
        val mc = Minecraft.getInstance()
        put { mc.renderBuffers().bufferSource().endBatch() }
        put {
            mc.mainRenderTarget.bindWrite(true)
            RenderSystem.activeTexture(org.lwjgl.opengl.GL13.GL_TEXTURE0)
            RenderSystem.colorMask(true, true, true, true)
            RenderSystem.depthMask(true)
            RenderSystem.enableDepthTest()
            RenderSystem.depthFunc(org.lwjgl.opengl.GL11.GL_LEQUAL)
            RenderSystem.disableScissor()
            RenderSystem.disablePolygonOffset()
            RenderSystem.enableCull()
            RenderSystem.disableBlend()
            RenderSystem.defaultBlendFunc()
            RenderSystem.setShaderColor(1f, 1f, 1f, 1f)
        }
        //?}
    }

    private inline fun put(back: () -> Unit) {
        try {
            back()
        } catch (e: Exception) {
            PermaLan.LOG.debug("Handoff: left open: {}", e.toString())
        }
    }
}
