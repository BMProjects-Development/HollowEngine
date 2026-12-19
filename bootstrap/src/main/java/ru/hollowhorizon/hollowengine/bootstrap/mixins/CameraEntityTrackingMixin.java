package ru.hollowhorizon.hollowengine.bootstrap.mixins;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import ru.hollowhorizon.hollowengine.bridge.world.CameraChunkTrackingView;

@Mixin(targets = "net.minecraft.server.level.ChunkMap$TrackedEntity")
public abstract class CameraEntityTrackingMixin {
    @WrapOperation(method = "updatePlayer", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/phys/Vec3;subtract(Lnet/minecraft/world/phys/Vec3;)Lnet/minecraft/world/phys/Vec3;"))
    private Vec3 hollowengine$nearestView(Vec3 position, Vec3 entity, Operation<Vec3> original, ServerPlayer player) {
        var offset = original.call(position, entity);
        return player.getChunkTrackingView() instanceof CameraChunkTrackingView view
                ? view.nearestOffset(offset, entity) : offset;
    }
}
