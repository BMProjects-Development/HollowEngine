package ru.hollowhorizon.hollowengine.bootstrap.mixins.client.iris;

import net.irisshaders.iris.targets.RenderTargets;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import ru.hollowhorizon.hollowengine.fabric.internal.accessors.IrisTargetAccess;

@Mixin(targets = "net.irisshaders.iris.pipeline.FinalPassRenderer$SwapPass", remap = false)
public abstract class SwapPassMixin implements IrisTargetAccess.Swap {
    @Shadow public int target;
    @Shadow int targetTexture;
    @Shadow public int width;
    @Shadow public int height;

    @Override
    public void hollowengine$refreshTarget(RenderTargets targets) {
        var buffer = targets.get(target);
        targetTexture = buffer.getMainTexture();
        width = buffer.getWidth();
        height = buffer.getHeight();
    }
}
