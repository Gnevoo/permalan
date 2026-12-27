// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.handoff

import com.mojang.blaze3d.platform.NativeImage
import dev.hopline.compat.MessageScreen
import dev.hopline.compat.currentScreen
import dev.permalan.PermaLan
import net.minecraft.client.Minecraft
import net.minecraft.client.Screenshot
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.screens.ConnectScreen
import net.minecraft.client.gui.screens.LevelLoadingScreen
import net.minecraft.client.gui.screens.Overlay
import net.minecraft.client.gui.screens.ProgressScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.network.chat.Component

/**
 * The last picture of the game stays on screen while the player goes from one host to the next, until the world is
 * drawn again: a short standstill in place of the loading screens. They are still there below. When something needs
 * the player, or it takes long, the picture goes and they are seen as always.
 */
object Curtain {
    /** Without a picture by then it goes on without one. */
    private const val PICTURE_MILLIS = 500L
    private const val LONGEST_MILLIS = 20_000L
    /** In the new world, when the game goes on having something left to draw. */
    private const val DRAWING_MILLIS = 1_200L
    private const val DRAWN_TICKS = 2

    /** The game itself shows a world as soon as it has drawn what is around the player; a little more is there by then. */
    private const val NEAR_MILLIS = 100L
    private const val NOTICE_MILLIS = 700L
    private const val SETTLE_MILLIS = 15_000L
    private const val TEXT = 0xFFFFFFFF.toInt()
    private const val PANEL = 0xB0101010.toInt()

    /** Without [go] until somebody says when. */
    private class Waiting(val since: Long, val go: (() -> Unit)?)

    private var waiting: Waiting? = null
    @Volatile private var picture: Picture? = null

    /** The one the picture that is on its way is for. */
    private var wanted: Waiting? = null

    /** Of the old world, for when it can no longer be drawn. */
    private var kept: Picture? = null
    private var keptFor: Any? = null

    /** The picture is all there is of the old world, until the player leaves it. */
    private var held = false
    private var notice: Component = Component.empty()
    private var since = 0L
    private var joined: ClientLevel? = null
    private var joinedAt = 0L
    private var arrivedAt = 0L
    private var drawnTicks = 0
    private var nearAt = 0L
    private var groundAt = 0L

    /** While the game waits for its own world it does not go on as long as something covers the screen. */
    private var opening = false

    @JvmStatic
    val isUp: Boolean get() = picture != null

    @Volatile private var droppedAt = 0L

    /** What there is to do for the new world is done a little in every frame, for as long as mods may have something of it left. */
    @JvmStatic
    val isSettling: Boolean get() = picture != null || droppedAt != 0L && millisSince(droppedAt) < SETTLE_MILLIS

    /** Client thread, in the world the player is about to leave. [go] leaves it, now or a few frames later. */
    fun before(mc: Minecraft, notice: Component, go: () -> Unit) {
        drop()
        this.notice = notice
        val w = Waiting(System.nanoTime(), go)
        if (mc.level == null) return go()
        waiting = w
        if (!take(mc, w) || picture != null) leave()
    }

    /** The game goes on in the old world, which mods may not be able to draw any more: see [hold]. */
    fun keep(mc: Minecraft) {
        forget()
        val purpose = Any()
        keptFor = purpose
        photograph(mc, "handoff_kept", { keptFor === purpose }) { kept = it }
    }

    fun forget() {
        if (held) drop()
        keptFor = null
        kept?.close()
        kept = null
    }

    /** From now on the old world is a picture. False if there is none. */
    fun hold(notice: Component): Boolean {
        val instead = kept ?: return false
        kept = null
        drop()
        this.notice = notice
        picture = instead
        held = true
        again()
        return true
    }

    /** The game is about to need a picture at a moment when it can no longer wait for one. */
    fun prepare(mc: Minecraft, notice: Component) {
        //? if >=1.21.5 {
        /*if (held) return
        drop()
        this.notice = notice
        waiting = Waiting(System.nanoTime(), null).also { take(mc, it) }
        *///?}
    }

    /** Now, whether there is a picture or it still has to come. */
    fun raise(mc: Minecraft, notice: Component) {
        if (held) {
            held = false
        } else if (waiting == null) {
            drop()
            this.notice = notice
            if (mc.level != null) take(mc, Waiting(System.nanoTime(), null))
        }
        waiting = null
        again()
    }

    private fun take(mc: Minecraft, w: Waiting): Boolean {
        wanted = w
        return photograph(mc, "handoff", { wanted === w }) { picture = it }
    }

    /** [use] gets the picture, now or a few frames later, unless the game has gone on without it. */
    private fun photograph(mc: Minecraft, name: String, isWanted: () -> Boolean, use: (Picture) -> Unit): Boolean {
        try {
            //? if >=1.21.5 {
            /*Screenshot.takeScreenshot(screenOf(mc)) { image -> if (isWanted()) use(Picture(mc, image, name)) else image.close() }
            *///?} else
            use(Picture(mc, Screenshot.takeScreenshot(screenOf(mc)), name))
            return true
        } catch (t: Throwable) {
            PermaLan.LOG.warn("Handoff: no picture of the game: {}", t.toString())
            return false
        }
    }

    //? if >=26.2 {
    /*private fun screenOf(mc: Minecraft) = mc.gameRenderer.mainRenderTarget()
    *///?} else
    private fun screenOf(mc: Minecraft) = mc.mainRenderTarget

    private fun leave() {
        val w = waiting ?: return
        waiting = null
        again()
        w.go?.invoke()
    }

    private fun again() {
        since = System.nanoTime()
        joined = null
        arrivedAt = 0
        drawnTicks = 0
        nearAt = 0
        groundAt = 0
    }

    /** Client thread, every tick. */
    fun tick(mc: Minecraft) {
        val w = waiting
        if (w != null) {
            if (w.go == null) return
            if (picture != null || millisSince(w.since) > PICTURE_MILLIS) leave()
            return
        }
        if (picture == null) return
        val screen = mc.currentScreen
        if (millisSince(since) > LONGEST_MILLIS || !held && !hides(screen)) {
            PermaLan.LOG.info("Handoff: the picture of the game went after {} ms, before the world was there: {}", millisSince(since), screen?.javaClass?.name)
            return drop()
        }
        if (held || mc.level == null || mc.player == null) return
        if (mc.level !== joined) {
            joined = mc.level
            joinedAt = System.nanoTime()
            groundAt = 0
            nearAt = 0
        }
        if (groundAt == 0L && ground(mc)) groundAt = System.nanoTime()
        if (nearAt == 0L && groundAt != 0L && nearDrawn(mc)) nearAt = System.nanoTime()
        if (screen != null) return
        if (arrivedAt == 0L) arrivedAt = System.nanoTime()
        drawnTicks = if (drawn(mc)) drawnTicks + 1 else 0
        val enough = nearAt != 0L && millisSince(nearAt) > NEAR_MILLIS
        if (enough || drawnTicks >= DRAWN_TICKS || millisSince(arrivedAt) > DRAWING_MILLIS) {
            PermaLan.LOG.info(
                "Handoff: the game was at a standstill for {} ms: joined after {}, its chunk there after {}, drawn after {}, in the world after {}, everything drawn {}",
                millisSince(since), after(joinedAt), after(groundAt), after(nearAt), after(arrivedAt), drawnTicks > 0,
            )
            drop()
        }
    }

    /** Opens a world of this computer: see [opening]. */
    fun <T> whileOpening(open: () -> T): T {
        opening = true
        try {
            return open()
        } finally {
            opening = false
        }
    }

    /** What the game takes for being on top of everything, or null. */
    @JvmStatic
    fun cover(): Overlay? = if (picture != null && waiting == null) Cover else null

    @JvmStatic
    fun coverUnlessOpening(): Overlay? = if (opening) null else cover()

    private fun drop() {
        waiting = null
        wanted = null
        joined = null
        held = false
        if (picture != null) droppedAt = System.nanoTime()
        picture?.close()
        picture = null
    }

    /** Only what passes by on its own. */
    private fun hides(screen: Screen?): Boolean = when (screen) {
        null, is FastRejoinScreen, is MessageScreen, is ConnectScreen, is LevelLoadingScreen, is ProgressScreen -> true
        //? if <1.21.9
        is net.minecraft.client.gui.screens.ReceivingLevelScreen -> true
        else -> false
    }

    private fun drawn(mc: Minecraft): Boolean =
        //? if >=1.20.5 {
        mc.levelRenderer.hasRenderedAllSections()
        //?} else
        //mc.levelRenderer.hasRenderedAllChunks()

    private fun after(at: Long): String = if (at == 0L) "-" else ((at - since) / 1_000_000).toString()

    private fun ground(mc: Minecraft): Boolean {
        val at = mc.player!!.blockPosition()
        return mc.level!!.chunkSource.hasChunk(at.x shr 4, at.z shr 4)
    }

    private fun nearDrawn(mc: Minecraft): Boolean {
        val eyes = net.minecraft.core.BlockPos.containing(mc.player!!.eyePosition)
        //? if >=26.3 {
        /*return mc.levelRenderer.isSectionCompiledAndVisible(eyes, 0L)
        *///?} else if >=1.21.11 {
        /*return mc.levelRenderer.isSectionCompiledAndVisible(eyes)
        *///?} else if >=1.20.5 {
        return mc.levelRenderer.isSectionCompiled(eyes)
        //?} else
        //return mc.levelRenderer.isChunkCompiled(eyes)
    }

    private fun millisSince(t: Long) = (System.nanoTime() - t) / 1_000_000

    private fun draw(guiGraphics: GuiGraphics) {
        val picture = picture ?: return
        val width = guiGraphics.guiWidth()
        val height = guiGraphics.guiHeight()
        //? if >=1.21.6 {
        /*guiGraphics.nextStratum()
        *///?} else {
        guiGraphics.pose().pushPose()
        guiGraphics.pose().translate(0f, 0f, 700f) // in front of the items of the hotbar
        //?}
        picture.draw(guiGraphics, width, height)
        val shown = millisSince(since) - NOTICE_MILLIS
        if (shown > 0) {
            val font = Minecraft.getInstance().font
            val half = font.width(notice) / 2 + 8
            val y = ((shown / 12).toInt() - 16).coerceIn(-16, 8)
            guiGraphics.fill(width / 2 - half, y, width / 2 + half, y + 16, PANEL)
            guiGraphics.drawCenteredString(font, notice, width / 2, y + 4, TEXT)
        }
        //? if <1.21.6
        guiGraphics.pose().popPose()
    }

    private object Cover : Overlay() {
        override fun render(guiGraphics: GuiGraphics, mouseX: Int, mouseY: Int, partialTick: Float) {
            draw(guiGraphics)
        }

        //? if >=26.2 {
        /*override fun isPausing(): Boolean = false
        *///?} else
        override fun isPauseScreen(): Boolean = false
    }

    /** Client thread. */
    private class Picture(private val mc: Minecraft, image: NativeImage, name: String) {
        //? if >=26.4 {
        /*private val texture = image.use { net.minecraft.client.renderer.texture.TextureResources.from2dImage({ "PermaLAN $name" }, it) }

        fun draw(guiGraphics: GuiGraphics, width: Int, height: Int) =
            guiGraphics.blit(texture.textureView(), texture.sampler(), 0, 0, width, height, 0f, 1f, 0f, 1f)

        fun close() = texture.close()
        *///?} else {
        private val id = dev.hopline.compat.resourceId("permalan", name)

        init {
            //? if >=1.21.5 {
            /*val texture = net.minecraft.client.renderer.texture.DynamicTexture({ "PermaLAN $name" }, image)
            *///?} else
            val texture = net.minecraft.client.renderer.texture.DynamicTexture(image)
            mc.textureManager.register(id, texture)
        }

        fun draw(guiGraphics: GuiGraphics, width: Int, height: Int) {
            //? if >=1.21.6 {
            /*guiGraphics.blit(id, 0, 0, width, height, 0f, 1f, 0f, 1f)
            *///?} else
            guiGraphics.blit(id, 0, 0, width, height, 0f, 0f, 1, 1, 1, 1)
        }

        fun close() = mc.textureManager.release(id)
        //?}
    }
}
