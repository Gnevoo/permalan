package dev.permalan.mixin;

import dev.permalan.replica.gen.GenTrace;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(StructureStart.class)
public abstract class GenStructureStartMixin {
    @Shadow
    public abstract Structure getStructure();

    @Inject(method = "placeInChunk", at = @At("RETURN"))
    private void permalan$placed(CallbackInfo ci) {
        if (!GenTrace.on()) return;
        //? if >=1.21.2 {
        /*var id = GenTrace.level().registryAccess().lookupOrThrow(Registries.STRUCTURE).getKey(getStructure());
        *///?} else {
        var id = GenTrace.level().registryAccess().registryOrThrow(Registries.STRUCTURE).getKey(getStructure());
        //?}
        GenTrace.mark("structure:" + id);
    }
}
