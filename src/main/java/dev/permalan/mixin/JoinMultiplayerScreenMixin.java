// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.permalan.client.ServerListBridge;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.gui.screens.multiplayer.ServerSelectionList;
import net.minecraft.client.multiplayer.ServerList;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** "Delete" only takes an entry off the list. Players who press it on a world of their own may want the world gone. */
@Mixin(JoinMultiplayerScreen.class)
public abstract class JoinMultiplayerScreenMixin {
    @Shadow
    protected ServerSelectionList serverSelectionList;

    @Shadow
    private ServerList servers;

    @Shadow
    private void deleteCallback(boolean delete) {
        throw new AssertionError();
    }

    @WrapOperation(
        method = "init",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/components/Button;builder(Lnet/minecraft/network/chat/Component;Lnet/minecraft/client/gui/components/Button$OnPress;)Lnet/minecraft/client/gui/components/Button$Builder;"),
        require = 0
    )
    private Button.Builder permalan$askWhatToDelete(Component label, Button.OnPress press, Operation<Button.Builder> builder) {
        if (!(label.getContents() instanceof TranslatableContents text) || !text.getKey().equals("selectServer.delete")) return builder.call(label, press);
        Button.OnPress ask = button -> {
            if (serverSelectionList.getSelected() instanceof ServerSelectionList.OnlineServerEntry entry
                && ServerListBridge.asksDelete((Screen) (Object) this, entry.getServerData(), () -> deleteCallback(true))) return;
            press.onPress(button);
        };
        return builder.call(label, ask);
    }

    // Coming back to this screen does not read the list again: it would still show a world that has been deleted meanwhile.
    //? if >=1.21.9 {
    /*@Inject(method = "repositionElements", at = @At("TAIL"), require = 0)
    *///?} else
    @Inject(method = "init", at = @At("TAIL"), require = 0)
    private void permalan$showWhatIsThere(CallbackInfo ci) {
        if (servers == null || serverSelectionList == null || !ServerListBridge.changedWhileAway(servers)) return;
        serverSelectionList.setSelected((ServerSelectionList.Entry) null);
        serverSelectionList.updateOnlineServers(servers);
    }
}
