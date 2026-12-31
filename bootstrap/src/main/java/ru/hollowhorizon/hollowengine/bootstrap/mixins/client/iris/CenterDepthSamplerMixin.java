package ru.hollowhorizon.hollowengine.bootstrap.mixins.client.iris;

import net.irisshaders.iris.pathways.CenterDepthSampler;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import ru.hollowhorizon.hollowengine.fabric.internal.accessors.IrisTargetAccess;

@Mixin(value = CenterDepthSampler.class, remap = false)
public abstract class CenterDepthSamplerMixin implements IrisTargetAccess.CenterDepth {
    @Shadow @Final @Mutable private int altTexture;
    @Shadow private boolean hasFirstSample;

    @Override
    public boolean hollowengine$sampled() {
        return hasFirstSample;
    }

    @Override
    public void hollowengine$selectHistory(int texture, boolean sampled) {
        altTexture = texture;
        hasFirstSample = sampled;
    }
}
