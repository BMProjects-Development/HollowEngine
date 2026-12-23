package ru.hollowhorizon.hollowengine.bootstrap.mixins.client.iris;

import net.irisshaders.iris.targets.DepthTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.hollowhorizon.hollowengine.fabric.internal.accessors.IrisTargetAccess;

/** Samplers retain method references to the original depthtex1/2 objects. */
@Mixin(value = DepthTexture.class, remap = false)
public abstract class DepthTextureMixin implements IrisTargetAccess.Depth {
    @Unique private int hollowengine$viewTexture;

    @Override
    public void hollowengine$useTexture(int texture) {
        hollowengine$viewTexture = texture;
    }

    @Inject(method = "getTextureId", at = @At("HEAD"), cancellable = true)
    private void hollowengine$selectTexture(CallbackInfoReturnable<Integer> cir) {
        if (hollowengine$viewTexture != 0) cir.setReturnValue(hollowengine$viewTexture);
    }
}
