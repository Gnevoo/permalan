// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.client.Backups;
import dev.permalan.client.BackupsButtonLayout;
//? if >=1.19.4 {
import net.minecraft.client.gui.components.Button;
//?} else
/*import dev.hopline.compat.legacy.Button;*/
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Singleplayer: a "PermaLAN backups" button (top right) when there are backups to manage. */
@Mixin(SelectWorldScreen.class)
public abstract class SelectWorldScreenMixin extends Screen {
    @Shadow
    protected EditBox searchBox;

    @Unique
    private Button permalan$backups;

    protected SelectWorldScreenMixin(Component title) {
        super(title);
    }

    @Inject(method = "init", at = @At("TAIL"))
    private void permalan$backupsButton(CallbackInfo ci) {
        permalan$backups = null;
        if (!Backups.any()) return;
        BackupsButtonLayout.Box box = permalan$place();
        permalan$backups = addRenderableWidget(
            Button.builder(Component.translatable("permalan.backups.open"), b -> Backups.open(this))
                .bounds(box.getX(), box.getY(), box.getWidth(), box.getHeight()).build()
        );
    }

    //? if >=1.21.9 {
    /*// These versions only move their widgets when the window changes size: init does not run again.
    @Inject(method = "repositionElements", at = @At("TAIL"), require = 0)
    private void permalan$moveBackupsButton(CallbackInfo ci) {
        if (permalan$backups == null) return;
        BackupsButtonLayout.Box box = permalan$place();
        permalan$backups.setRectangle(box.getWidth(), box.getHeight(), box.getX(), box.getY());
    }
    *///?}

    /** The free space at the top right, between the title, the search box and the edge. */
    @Unique
    private BackupsButtonLayout.Box permalan$place() {
        //? if >=1.19.4 {
        return BackupsButtonLayout.place(this.width, this.font.width(this.title), searchBox.getX() + searchBox.getWidth(), searchBox.getY());
        //?} else
        /*return BackupsButtonLayout.place(this.width, this.font.width(this.title), searchBox.x + searchBox.getWidth(), searchBox.y);*/
    }
}
