package ru.hollowhorizon.hollowengine.bootstrap.mixins.client.iris;

import com.google.common.collect.ImmutableList;
import net.irisshaders.iris.pipeline.CompositeRenderer;
import net.irisshaders.iris.targets.RenderTargets;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import ru.hollowhorizon.hollowengine.fabric.internal.accessors.IrisTargetAccess;

@Mixin(value = CompositeRenderer.class, remap = false)
public abstract class CompositeRendererMixin implements IrisTargetAccess.Composite {
    @Shadow @Final private ImmutableList<?> passes;

    @Override
    public void hollowengine$refreshSize(RenderTargets targets) {
        for (Object pass : passes) ((IrisTargetAccess.Composite) pass).hollowengine$refreshSize(targets);
    }
}
