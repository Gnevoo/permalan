package dev.permalan.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** For {@link dev.permalan.handoff.Seamless}. */
@Mixin(Minecraft.class)
public interface MinecraftLoopAccessor {
    @Invoker("runTick")
    void permalan$runTick(boolean advanceGameTime);

    @Accessor("singleplayerServer")
    IntegratedServer permalan$server();

    @Accessor("singleplayerServer")
    void permalan$server(IntegratedServer server);

    @Accessor("isLocalServer")
    void permalan$local(boolean local);
}
