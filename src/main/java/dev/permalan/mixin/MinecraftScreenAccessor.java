// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** For {@link dev.permalan.handoff.Seamless}: the field alone, nothing is opened or closed. */
//? if >=26.2 {
/*@Mixin(net.minecraft.client.gui.Gui.class)
*///?} else
@Mixin(net.minecraft.client.Minecraft.class)
public interface MinecraftScreenAccessor {
    @Accessor("screen")
    void permalan$screen(Screen screen);
}
