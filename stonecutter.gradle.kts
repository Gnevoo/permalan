plugins {
    id("dev.kikugie.stonecutter")
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.moddev) apply false
    // Legacy Forge (MC 1.17-1.20.1): same ModDevGradle line, adds SRG reobfuscation + mixin refmaps
    alias(libs.plugins.moddev.legacyforge) apply false
    alias(libs.plugins.mod.publish) apply false
}

stonecutter active "1.21.1-fabric"

// See https://stonecutter.kikugie.dev/wiki/config/params
stonecutter parameters {
    val (version, loader) = current.project.split('-', limit = 2)
    properties {
        tags(version, loader)
    }
    // Lets sources use `//? if fabric {` and `//? if neoforge {`
    constants {
        match(loader, "fabric", "neoforge", "forge")
    }
    replacements {
        // 26.4 render methods get only the graphics: the mouse position is read from compat instead.
        // Targets carry a /*pl-...*/ marker so the reverse mapping (older versions) stays unique.
        string(current.parsed >= "26.4") {
            replace(
                "mouseX: Int, mouseY: Int, partialTick: Float) {",
                ") { val mouseX = dev.hopline.compat.guiMouseX(); val mouseY = dev.hopline.compat.guiMouseY(); val partialTick = 1f; /*pl-render*/",
            )
            replace(
                "mouseX: Int, mouseY: Int, hovering: Boolean, partialTick: Float) {",
                "hovering: Boolean) { val mouseX = dev.hopline.compat.guiMouseX(); val mouseY = dev.hopline.compat.guiMouseY(); val partialTick = 1f; /*pl-entry*/",
            )
            // 26.4 server commands only accept Minecraft's own argument wrappers
            replace(
                "import com.mojang.brigadier.arguments.StringArgumentType\n",
                "import net.minecraft.commands.arguments.StringArgument as StringArgumentType\n",
            )
            replace("mouseX, mouseY, partialTick)", "/*pl-call*/)")
            replace("mouseX, mouseY - TITLE_BAND, partialTick)", "/*pl-call-band*/)")
        }
        // 26.3 renamed KeyEvent.scancode() to keycode()
        string(current.parsed >= "26.3") {
            replace("event.scancode()", "event.keycode()")
        }
        string(current.parsed >= "1.21.11") {
            replace("ResourceLocation", "Identifier")
            replace("import net.minecraft.Util\n", "import net.minecraft.util.Util\n")
        }
        // 26.1 renamed the GUI rendering API ("extract render state")
        string(current.parsed >= "26.1") {
            replace("GuiGraphics", "GuiGraphicsExtractor")
            replace("guiGraphics.drawCenteredString(", "guiGraphics.centeredText(")
            replace("guiGraphics.drawString(", "guiGraphics.text(")
            replace("g.drawString(", "g.text(")
            replace("guiGraphics.renderOutline(", "guiGraphics.outline(")
            replace("g.renderOutline(", "g.outline(")
            replace("override fun render(", "override fun extractRenderState(")
            replace(".render(guiGraphics", ".extractRenderState(guiGraphics")
            replace("override fun renderBackground(", "override fun extractBackground(")
            replace("renderBackground(guiGraphics", "extractBackground(guiGraphics")
            replace("import net.minecraft.client.GuiMessageTag;", "import net.minecraft.client.multiplayer.chat.GuiMessageTag;")
            replace("v2.ClientCommandManager;", "v2.ClientCommands;")
            replace("ClientCommandManager.literal(", "ClientCommands.literal(")
            replace("context.networkHandler()", "context.packetListener()")
            replace("PayloadTypeRegistry.playS2C()", "PayloadTypeRegistry.clientboundPlay()")
            replace("PayloadTypeRegistry.playC2S()", "PayloadTypeRegistry.serverboundPlay()")
            replace("PayloadTypeRegistry.configurationS2C()", "PayloadTypeRegistry.clientboundConfiguration()")
            replace("PayloadTypeRegistry.configurationC2S()", "PayloadTypeRegistry.serverboundConfiguration()")
            replace("override fun renderWidget(", "override fun extractWidgetRenderState(")
            replace("override fun renderContents(", "override fun extractContents(")
            replace("override fun renderContent(", "override fun extractContent(")
        }
        string(current.parsed >= "1.21.9") {
            replace("import net.minecraft.client.gui.screens.EditServerScreen;", "import net.minecraft.client.gui.screens.ManageServerScreen;")
            replace("@Mixin(EditServerScreen.class)", "@Mixin(ManageServerScreen.class)")
        }
    }
}
