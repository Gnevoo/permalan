// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

//? if fabric {
import dev.permalan.fabric.SilentEvents;
import dev.permalan.replica.ShadowThread;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Other mods hear nothing about the chunks of a shadow world, see {@link ShadowThread}. Modern Industrialization, for
 * one, fails at the first of them. Newer versions of Fabric API call the listeners from classes no mixin can reach, so
 * it is the listeners that are wrapped.
 */
@Mixin(targets = "net.fabricmc.fabric.impl.base.event.ArrayBackedEvent", remap = false)
public abstract class ShadowEventsMixin {
    @Shadow(remap = false)
    private Object[] handlers;

    @ModifyVariable(method = "register*", at = @At("HEAD"), argsOnly = true, remap = false)
    private Object permalan$silent(Object listener) {
        return SilentEvents.around(handlers.getClass().getComponentType(), listener);
    }
}
//?}

//? if neoforge {
/*import dev.permalan.replica.ShadowThread;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.world.level.chunk.status.ChunkStatusTasks;
import net.neoforged.bus.api.Event;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.level.ChunkEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/^*
 * Other mods hear nothing about the chunks of a shadow world, see {@link ShadowThread}. Modern Industrialization, for
 * one, fails at the first of them.
 ^/
@Mixin({ChunkMap.class, ChunkStatusTasks.class})
public abstract class ShadowEventsMixin {
    @Redirect(method = "*", at = @At(value = "INVOKE", target = "Lnet/neoforged/bus/api/IEventBus;post(Lnet/neoforged/bus/api/Event;)Lnet/neoforged/bus/api/Event;", remap = false), require = 0, remap = false)
    private static Event permalan$silent(IEventBus bus, Event event) {
        return permalan$isSilent(event) ? event : bus.post(event);
    }

    @Unique
    private static boolean permalan$isSilent(Event event) {
        return ShadowThread.here() && (event instanceof ChunkEvent.Load || event instanceof ChunkEvent.Unload);
    }
}
*///?}

//? if forge {
/*import dev.permalan.replica.ShadowThread;
import net.minecraft.server.level.ChunkMap;
import net.minecraftforge.event.level.ChunkEvent;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.IEventBus;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/^*
 * Other mods hear nothing about the chunks of a shadow world, see {@link ShadowThread}. Modern Industrialization, for
 * one, fails at the first of them.
 ^/
@Mixin(ChunkMap.class)
public abstract class ShadowEventsMixin {
    @Redirect(method = "*", at = @At(value = "INVOKE", target = "Lnet/minecraftforge/eventbus/api/IEventBus;post(Lnet/minecraftforge/eventbus/api/Event;)Z", remap = false), require = 0, remap = false)
    private boolean permalan$silent(IEventBus bus, Event event) {
        return !permalan$isSilent(event) && bus.post(event);
    }

    @Unique
    private static boolean permalan$isSilent(Event event) {
        return ShadowThread.here() && (event instanceof ChunkEvent.Load || event instanceof ChunkEvent.Unload);
    }
}
*///?}
