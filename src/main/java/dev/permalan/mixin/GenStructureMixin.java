// SPDX-License-Identifier: LGPL-3.0-only - additional attribution terms in NOTICE.md
package dev.permalan.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.permalan.replica.gen.GenHooks;
import java.util.Optional;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePiecesBuilder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** @see GenHooks#forgives */
@Mixin(Structure.class)
public abstract class GenStructureMixin {
    @WrapOperation(method = "generate", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/structure/Structure;findValidGenerationPoint(Lnet/minecraft/world/level/levelgen/structure/Structure$GenerationContext;)Ljava/util/Optional;"))
    private Optional<Structure.GenerationStub> permalan$find(Structure structure, Structure.GenerationContext context, Operation<Optional<Structure.GenerationStub>> find) {
        try {
            return find.call(structure, context);
        } catch (RuntimeException e) {
            if (!GenHooks.forgives(e)) throw e;
            return Optional.empty();
        }
    }

    @WrapOperation(method = "generate", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/structure/Structure$GenerationStub;getPiecesBuilder()Lnet/minecraft/world/level/levelgen/structure/pieces/StructurePiecesBuilder;"))
    private StructurePiecesBuilder permalan$pieces(Structure.GenerationStub stub, Operation<StructurePiecesBuilder> pieces) {
        try {
            return pieces.call(stub);
        } catch (RuntimeException e) {
            if (!GenHooks.forgives(e)) throw e;
            return new StructurePiecesBuilder(); // without pieces there is no structure
        }
    }
}
