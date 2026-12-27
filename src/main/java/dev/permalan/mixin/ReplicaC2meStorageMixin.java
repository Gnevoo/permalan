// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import dev.permalan.replica.ChunkNbt;
import dev.permalan.replica.RegionHooks;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.IOWorker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * C2ME stores columns with an IOWorker of its own that replaces the methods {@link ReplicaIoWorkerMixin} listens to.
 * Names are given for each kind of runtime, as nothing translates them for a class that may not be there.
 */
@Pseudo
@Mixin(targets = "com.ishland.c2me.rewrites.chunkio.common.C2MEStorageVanillaInterface", remap = false)
public abstract class ReplicaC2meStorageMixin {
    @Inject(method = {
        "store(Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/nbt/CompoundTag;)Ljava/util/concurrent/CompletableFuture;",
        "method_23703(Lnet/minecraft/class_1923;Lnet/minecraft/class_2487;)Ljava/util/concurrent/CompletableFuture;"
    }, at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void permalan$store(ChunkPos pos, CompoundTag tag, CallbackInfoReturnable<CompletableFuture<Void>> cir) {
        if (RegionHooks.recorded(((RegionHooks.Folder) (Object) this).permalan$folder(), permalan$x(pos), permalan$z(pos), () -> tag)) {
            cir.setReturnValue(CompletableFuture.completedFuture(null));
            return;
        }
        String folder = permalan$folderName();
        if (folder == null) return;
        RegionHooks.Sink sink = permalan$sink();
        if (!sink.accepts(folder)) {
            cir.setReturnValue(CompletableFuture.completedFuture(null));
            return;
        }
        CompoundTag out = sink.store(folder, permalan$x(pos), permalan$z(pos), tag, sink.moment());
        if (out != tag) cir.setReturnValue(RegionHooks.direct(() -> permalan$worker().store(pos, out)));
    }

    //? if >=1.21.2 {
    /*@Inject(method = {
        "store(Lnet/minecraft/world/level/ChunkPos;Ljava/util/function/Supplier;)Ljava/util/concurrent/CompletableFuture;",
        "method_61773(Lnet/minecraft/class_1923;Ljava/util/function/Supplier;)Ljava/util/concurrent/CompletableFuture;"
    }, at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void permalan$storeLater(ChunkPos pos, Supplier<CompoundTag> data, CallbackInfoReturnable<CompletableFuture<Void>> cir) {
        if (RegionHooks.recorded(((RegionHooks.Folder) (Object) this).permalan$folder(), permalan$x(pos), permalan$z(pos), data)) {
            cir.setReturnValue(CompletableFuture.completedFuture(null));
            return;
        }
        String folder = permalan$folderName();
        if (folder == null) return;
        RegionHooks.Sink sink = permalan$sink();
        if (!sink.accepts(folder)) {
            cir.setReturnValue(CompletableFuture.completedFuture(null));
            return;
        }
        long moment = sink.moment();
        Supplier<CompoundTag> seen = () -> sink.store(folder, permalan$x(pos), permalan$z(pos), data.get(), moment);
        cir.setReturnValue(RegionHooks.direct(() -> permalan$worker().store(pos, seen)));
    }
    *///?}

    /** A chunk that C2ME has already turned into bytes. */
    @Inject(method = {
        "setRawChunkData(Lnet/minecraft/world/level/ChunkPos;[B)Ljava/util/concurrent/CompletableFuture;",
        "setRawChunkData(Lnet/minecraft/class_1923;[B)Ljava/util/concurrent/CompletableFuture;"
    }, at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void permalan$storeBytes(ChunkPos pos, byte[] data, CallbackInfoReturnable<CompletableFuture<Void>> cir) {
        String folder = permalan$folderName();
        if (folder == null) return;
        RegionHooks.Sink sink = permalan$sink();
        if (!sink.accepts(folder)) {
            cir.setReturnValue(CompletableFuture.completedFuture(null));
            return;
        }
        CompoundTag tag = ChunkNbt.INSTANCE.fromBytes(data);
        CompoundTag out = sink.store(folder, permalan$x(pos), permalan$z(pos), tag, sink.moment());
        if (out != tag) cir.setReturnValue(RegionHooks.direct(() -> permalan$worker().store(pos, out)));
    }

    @Inject(method = {
        "setRawChunkData(Lnet/minecraft/world/level/ChunkPos;Ljava/util/concurrent/CompletableFuture;)Ljava/util/concurrent/CompletableFuture;",
        "setRawChunkData(Lnet/minecraft/class_1923;Ljava/util/concurrent/CompletableFuture;)Ljava/util/concurrent/CompletableFuture;"
    }, at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void permalan$storeBytesLater(ChunkPos pos, CompletableFuture<byte[]> data, CallbackInfoReturnable<CompletableFuture<Void>> cir) {
        if (permalan$folderName() == null) return;
        // Kept in order with the other columns: the bytes are waited for.
        CompoundTag tag = ChunkNbt.INSTANCE.fromBytes(data.join());
        cir.setReturnValue(permalan$worker().store(pos, tag));
    }

    @Inject(method = {
        "loadAsync(Lnet/minecraft/world/level/ChunkPos;)Ljava/util/concurrent/CompletableFuture;",
        "method_31738(Lnet/minecraft/class_1923;)Ljava/util/concurrent/CompletableFuture;"
    }, at = @At("RETURN"), cancellable = true, require = 0, remap = false)
    private void permalan$load(ChunkPos pos, CallbackInfoReturnable<CompletableFuture<Optional<CompoundTag>>> cir) {
        String folder = permalan$folderName();
        if (folder == null) return;
        RegionHooks.Sink sink = permalan$sink();
        cir.setReturnValue(cir.getReturnValue().thenApply(o -> o.map(t -> sink.load(folder, permalan$x(pos), permalan$z(pos), t))));
    }

    @Inject(method = "close()V", at = @At("HEAD"), require = 0, remap = false)
    private void permalan$close(CallbackInfo ci) {
        ((RegionHooks.Folder) (Object) this).permalan$closed();
    }

    @Unique
    private IOWorker permalan$worker() {
        return (IOWorker) (Object) this;
    }

    /** Null when nobody listens to this world. */
    @Unique
    private String permalan$folderName() {
        if (!RegionHooks.active() || permalan$sink() == null) return null;
        return RegionHooks.name(((RegionHooks.Folder) (Object) this).permalan$folder());
    }

    @Unique
    private RegionHooks.Sink permalan$sink() {
        java.nio.file.Path folder = ((RegionHooks.Folder) (Object) this).permalan$folder();
        return folder == null ? null : RegionHooks.sink(folder);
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
