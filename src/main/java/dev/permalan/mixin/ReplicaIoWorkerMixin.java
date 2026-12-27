// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.replica.RegionHooks;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.IOWorker;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** @see RegionHooks */
@Mixin(IOWorker.class)
public abstract class ReplicaIoWorkerMixin implements RegionHooks.Folder {
    @Shadow
    @Final
    private AtomicBoolean shutdownRequested;

    @Unique
    private Path permalan$folder;

    @Unique
    private volatile boolean permalan$closed;

    @Override
    public Path permalan$folder() {
        return permalan$folder;
    }

    /** C2ME's own worker has no such flag: it says so by itself when it is closed. */
    @Override
    public boolean permalan$isClosed() {
        AtomicBoolean asked = shutdownRequested;
        return permalan$closed || asked != null && asked.get();
    }

    @Override
    public void permalan$closed() {
        permalan$closed = true;
    }

    //? if >=1.20.5 {
    @Inject(method = "<init>", at = @At("RETURN"))
    private void permalan$created(net.minecraft.world.level.chunk.storage.RegionStorageInfo info, Path folder, boolean sync, CallbackInfo ci) {
    //?} else {
    /*@Inject(method = "<init>", at = @At("RETURN"))
    private void permalan$created(Path folder, boolean sync, String name, CallbackInfo ci) {
    *///?}
        permalan$folder = RegionHooks.normal(folder);
        RegionHooks.created((IOWorker) (Object) this);
    }

    //? if >=1.21.2 {
    /*@Inject(method = "store(Lnet/minecraft/world/level/ChunkPos;Ljava/util/function/Supplier;)Ljava/util/concurrent/CompletableFuture;", at = @At("HEAD"), cancellable = true)
    private void permalan$refuse(ChunkPos pos, Supplier<CompoundTag> data, CallbackInfoReturnable<CompletableFuture<Void>> cir) {
    *///?} else {
    @Inject(method = "store", at = @At("HEAD"), cancellable = true)
    private void permalan$refuse(ChunkPos pos, CompoundTag data, CallbackInfoReturnable<CompletableFuture<Void>> cir) {
    //?}
        //? if >=1.21.2 {
        /*boolean recorded = RegionHooks.recorded(permalan$folder, permalan$x(pos), permalan$z(pos), data);
        *///?} else
        boolean recorded = RegionHooks.recorded(permalan$folder, permalan$x(pos), permalan$z(pos), () -> data);
        if (recorded) {
            cir.setReturnValue(CompletableFuture.completedFuture(null));
            return;
        }
        if (!RegionHooks.active()) return;
        RegionHooks.Sink sink = RegionHooks.sink(permalan$folder);
        if (sink != null && !sink.accepts(RegionHooks.name(permalan$folder))) cir.setReturnValue(CompletableFuture.completedFuture(null));
    }

    //? if >=1.21.2 {
    /*@ModifyVariable(method = "store(Lnet/minecraft/world/level/ChunkPos;Ljava/util/function/Supplier;)Ljava/util/concurrent/CompletableFuture;", at = @At("HEAD"), argsOnly = true)
    private Supplier<CompoundTag> permalan$store(Supplier<CompoundTag> data, ChunkPos pos) {
        if (!RegionHooks.active()) return data;
        RegionHooks.Sink sink = RegionHooks.sink(permalan$folder);
        if (sink == null) return data;
        String folder = RegionHooks.name(permalan$folder);
        long moment = sink.moment();
        return () -> sink.store(folder, permalan$x(pos), permalan$z(pos), data.get(), moment);
    }
    *///?} else {
    @ModifyVariable(method = "store", at = @At("HEAD"), argsOnly = true)
    private CompoundTag permalan$store(CompoundTag tag, ChunkPos pos) {
        if (!RegionHooks.active()) return tag;
        RegionHooks.Sink sink = RegionHooks.sink(permalan$folder);
        return sink == null ? tag : sink.store(RegionHooks.name(permalan$folder), permalan$x(pos), permalan$z(pos), tag, sink.moment());
    }
    //?}

    @Inject(method = "loadAsync", at = @At("RETURN"), cancellable = true)
    private void permalan$load(ChunkPos pos, CallbackInfoReturnable<CompletableFuture<Optional<CompoundTag>>> cir) {
        if (!RegionHooks.active()) return;
        RegionHooks.Sink sink = RegionHooks.sink(permalan$folder);
        if (sink == null) return;
        String folder = RegionHooks.name(permalan$folder);
        cir.setReturnValue(cir.getReturnValue().thenApply(o -> o.map(t -> sink.load(folder, permalan$x(pos), permalan$z(pos), t))));
    }

    @Unique
    private static int permalan$x(ChunkPos pos) {
        return pos.getMinBlockX() >> 4;
    }

    @Unique
    private static int permalan$z(ChunkPos pos) {
        return pos.getMinBlockZ() >> 4;
    }
}
