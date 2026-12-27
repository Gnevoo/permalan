plugins {
    id("dev.kikugie.stonecutter")
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.moddev) apply false
    // Legacy Forge (MC 1.17-1.20.1): same ModDevGradle line, adds SRG reobfuscation + mixin refmaps
    alias(libs.plugins.moddev.legacyforge) apply false
    alias(libs.plugins.mod.publish) apply false
    // Only its ShadowJar task class is used, by the Forge variants that share the Kotlin inside Hopline
    alias(libs.plugins.shadow) apply false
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
        // These two versions have no renderOutline
        if (current.parsed >= "1.21.9" && current.parsed < "1.21.11") string(true) {
            replace("guiGraphics.renderOutline(", "dev.permalan.compat.outline(guiGraphics, ")
            replace(" g.renderOutline(", " dev.permalan.compat.outline(g, ")
        }
        // Stand-ins for GUI and text classes older versions do not have (dev.hopline.compat.legacy, dev.permalan.compat.legacy)
        // An `if`, not a condition: even when inactive this one would hide the import from the 26.1 rename above
        if (current.parsed < "1.20") string(true) {
            replace("import net.minecraft.client.gui.GuiGraphics\n", "import dev.hopline.compat.legacy.GuiGraphics\nimport dev.permalan.compat.legacy.*\n")
            val box = if (current.parsed >= "1.13" && current.parsed < "1.14") "dev.permalan.compat.legacy.EditBox" else "net.minecraft.client.gui.components.EditBox"
            replace("import net.minecraft.client.gui.components.EditBox\n", "import $box\nimport dev.permalan.compat.legacy.setHint\n")
            replace("import net.minecraft.client.gui.components.AbstractButton\n", "import dev.permalan.compat.legacy.AbstractButton\n")
            replace("import net.minecraft.client.gui.components.ContainerObjectSelectionList\n", "import dev.permalan.compat.legacy.ContainerObjectSelectionList\n")
            replace("import net.minecraft.client.gui.components.MultiLineTextWidget\n", "import dev.permalan.compat.legacy.MultiLineTextWidget\n")
            replace("import net.minecraft.client.gui.components.tabs.", "import dev.permalan.compat.legacy.")
            replace("import net.minecraft.client.gui.navigation.ScreenRectangle\n", "import dev.permalan.compat.legacy.ScreenRectangle\n")
            replace("import net.minecraft.client.gui.screens.FaviconTexture\n", "import dev.permalan.compat.legacy.FaviconTexture\n")
            replace("import dev.hopline.compat.buildTabBar\n", "import dev.permalan.compat.legacy.buildTabBar\n")
        }
        string(current.parsed < "1.19.4") {
            replace("import net.minecraft.client.gui.components.Button\n", "import dev.hopline.compat.legacy.Button\n")
            replace("import net.minecraft.client.gui.components.Tooltip\n", "import dev.permalan.compat.legacy.Tooltip\n")
        }
        string(current.parsed < "1.19") {
            replace("mc.user.profileId", "dev.permalan.compat.profileId(mc)")
            replace("Component.literal(", "dev.hopline.compat.legacy.Texts.literal(")
            replace("Component.translatable(", "dev.hopline.compat.legacy.Texts.translatable(")
            replace("Component.empty(", "dev.hopline.compat.legacy.Texts.empty(")
        }
        // Forge's network package was in a temporary place in 1.17
        if (current.parsed >= "1.17" && current.parsed < "1.18") string(true) {
            replace("net.minecraftforge.network.", "net.minecraftforge.fmllegacy.network.")
        }
        // Minecraft 1.16 runs on Java 8: no java.net.http there
        // An `if` here too: when inactive, the imports above of 1.17 to 1.19 would be renamed the other way
        if (current.parsed < "1.17") string(true) {
            replace("import java.net.http.", "import dev.hopline.compat.java8.")
            replace("import net.minecraft.client.multiplayer.resolver.ServerAddress", "import net.minecraft.client.multiplayer.ServerAddress")
            replace("import dev.hopline.compat.cycleBuilder\n", "import dev.permalan.compat.legacy.cycleBuilder\n")
            replace("import net.minecraft.client.gui.components.CycleButton\n", "import dev.permalan.compat.legacy.CycleButton\n")
            replace("import net.minecraft.client.gui.narration.", "import dev.permalan.compat.legacy.")
            replace("net.minecraftforge.network.", "net.minecraftforge.fml.network.")
            // Java mixins only; Kotlin screens get addRenderableWidget from HoplineScreen and PlainScreen
            // On 1.14 they do not extend Screen: Forge would load it too early (see Hopline's DECISIONS.md)
            val outside = current.parsed >= "1.13" && current.parsed < "1.15"
            replace("this.addRenderableWidget(", if (outside) "dev.hopline.compat.legacy.ScreenButtons.add(this, " else "this.addButton(")
        }
        // Before 1.16 screens draw without a PoseStack and take plain strings: Hopline's stand-ins (Before116.kt there)
        // An `if`, not a condition: when inactive these would be applied the other way round
        if (current.parsed >= "1.13" && current.parsed < "1.16") string(true) {
            for (name in listOf("access", "backup", "client", "client.setup", "client.ui", "compat", "compat.legacy", "join", "mods", "world")) replace("package dev.permalan.$name\n", "package dev.permalan.$name\n\nimport dev.hopline.compat.legacy.*\n")
            for (name in listOf(
                "client.gui.components.MultiLineLabel", "util.FormattedCharSequence",
                "network.chat.MutableComponent", "network.chat.TextColor", "world.level.storage.LevelResource",
            )) replace("import net.minecraft.$name\n", "import dev.hopline.compat.legacy.${name.substringAfterLast('.')}\n")
            replace("net.minecraft.util.FormattedCharSequence?", "String?")
            replace("net.minecraft.util.FormattedCharSequence.", "dev.hopline.compat.legacy.FormattedCharSequence.")
            replace("Style.EMPTY", "Style()")
            replace("SystemToast.add(\n", "SystemToast.addOrUpdate(\n")
            replace("server.setDefaultGameType(", "server.setDefaultGameMode(")
        }
        string(current.parsed >= "1.21.9") {
            replace("import net.minecraft.client.gui.screens.EditServerScreen;", "import net.minecraft.client.gui.screens.ManageServerScreen;")
            replace("@Mixin(EditServerScreen.class)", "@Mixin(ManageServerScreen.class)")
        }
    }
}
