// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.client.Backups;
import dev.permalan.client.BackupsButtonLayout;
import dev.permalan.forge.MixinCalls;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiWorldSelection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Singleplayer: a "PermaLAN backups" button (top right) when there are backups to manage. */
@Mixin(GuiWorldSelection.class)
public abstract class SelectWorldScreenMixin extends GuiScreen {
    @Shadow protected String title;

    @Inject(method = "initGui", at = @At("TAIL"))
    private void permalan$backupsButton(CallbackInfo ci) {
        if (!Backups.any()) return;
        // No search box on 1.12.2: the title is what is in the way, and the list starts at 32
        int titleWidth = fontRenderer.getStringWidth(title);
        BackupsButtonLayout.Box box = BackupsButtonLayout.place(width, titleWidth, (width + titleWidth) / 2, 32);
        buttonList.add(MixinCalls.backupsButton(this, box));
    }
}
