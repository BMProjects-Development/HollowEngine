package ru.hollowhorizon.hollowengine.bootstrap.mixins.client.iris;

import net.irisshaders.iris.targets.RenderTargets;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import ru.hollowhorizon.hollowengine.fabric.internal.accessors.IrisTargetAccess;

@Mixin(targets = "net.irisshaders.iris.pipeline.CompositeRenderer$Pass", remap = false)
public abstract class CompositePassMixin implements IrisTargetAccess.Composite, IrisTargetAccess.CompositePass {
    @Shadow String name;

    @Override
    public String hollowengine$programName() {
        return name;
    }

    @Shadow int[] drawBuffers;
    @Shadow int viewWidth;
    @Shadow int viewHeight;

    @Override
    public void hollowengine$refreshSize(RenderTargets targets) {
        if (drawBuffers == null || drawBuffers.length == 0) return;
        var target = targets.get(drawBuffers[0]);
        viewWidth = target.getWidth();
        viewHeight = target.getHeight();
    }
}
