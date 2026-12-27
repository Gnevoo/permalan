package dev.permalan.mixin;

import dev.permalan.client.ActiveJoin;
import net.minecraft.client.gui.GuiPlayerTabOverlay;
import net.minecraft.network.NetworkManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Player heads in the Tab list also without encryption: PermaLAN syncs everyone's skin. */
@Mixin(GuiPlayerTabOverlay.class)
public abstract class PlayerTabOverlayMixin {
    @Redirect(method = "renderPlayerlist", at = @At(value = "INVOKE", target = "Lnet/minecraft/network/NetworkManager;isEncrypted()Z"))
    private boolean permalan$showHeads(NetworkManager connection) {
        return connection.isEncrypted() || ActiveJoin.current() != null;
    }
}
