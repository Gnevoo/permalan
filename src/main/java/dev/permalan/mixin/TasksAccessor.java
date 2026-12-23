package dev.permalan.mixin;

import net.minecraft.util.thread.BlockableEventLoop;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(BlockableEventLoop.class)
public interface TasksAccessor {
    @Invoker("pollTask")
    boolean permalan$pollTask();
}
