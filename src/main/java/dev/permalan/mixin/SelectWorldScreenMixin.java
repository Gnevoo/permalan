// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.client.Backups;
import dev.permalan.client.BackupsButtonLayout;
import dev.permalan.client.ui.MenuButtons;
import net.minecraft.client.gui.components.AbstractWidget;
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
//? if >=1.15 {
public abstract class SelectWorldScreenMixin extends Screen {
    protected SelectWorldScreenMixin(Component title) {
        super(title);
    }
//?} else {
/*// Forge 1.14 loads whatever a mixin extends, too early for the mixins of Screen: this one does not extend it.
public abstract class SelectWorldScreenMixin {
*///?}

    @Shadow
    protected EditBox searchBox;

    @Unique
    private AbstractWidget permalan$backups;

    @Inject(method = "init", at = @At("TAIL"))
    private void permalan$backupsButton(CallbackInfo ci) {
        permalan$backups = null;
        if (!Backups.any()) return;
        permalan$backups = this.addRenderableWidget(MenuButtons.backups((Screen) (Object) this, permalan$place()));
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
        //?} else if >=1.15 {
        /*return BackupsButtonLayout.place(this.width, this.font.width(this.title/^? if <1.16 {^//^.getColoredString()^//^?}^/), searchBox.x + searchBox.getWidth(), searchBox.y);
        *///?} else {
        /*Screen screen = (Screen) (Object) this;
        String name = /^? if >=1.14 {^/screen.getTitle().getColoredString()/^?} else {^//^net.minecraft.client.resources.language.I18n.get("selectWorld.title")^//^?}^/;
        int title = net.minecraft.client.Minecraft.getInstance().font.width(name);
        return BackupsButtonLayout.place(screen.width, title, searchBox.x + searchBox./^? if >=1.14 {^/getWidth()/^?} else {^//^width^//^?}^/, searchBox.y);
        *///?}
    }
}
