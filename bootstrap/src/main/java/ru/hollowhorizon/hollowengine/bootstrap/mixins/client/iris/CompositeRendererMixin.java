package ru.hollowhorizon.hollowengine.bootstrap.mixins.client.iris;

import com.google.common.collect.ImmutableList;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.irisshaders.iris.pipeline.CompositeRenderer;
import net.irisshaders.iris.pipeline.WorldRenderingPipeline;
import net.irisshaders.iris.targets.RenderTarget;
import org.spongepowered.asm.mixin.injection.At;
import ru.hollowhorizon.hollowengine.bootstrap.impl.BootstrapRuntimeManager;
import net.irisshaders.iris.targets.RenderTargets;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import ru.hollowhorizon.hollowengine.fabric.internal.accessors.IrisTargetAccess;

@Mixin(value = CompositeRenderer.class, remap = false)
public abstract class CompositeRendererMixin implements IrisTargetAccess.Composite {
    @Shadow @Final private ImmutableList<?> passes;

    @Shadow @Final private RenderTargets renderTargets;
    @Shadow @Final private WorldRenderingPipeline pipeline;

    @WrapOperation(method = "renderAll", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/irisshaders/iris/pipeline/CompositeRenderer;setupMipmapping(Lnet/irisshaders/iris/targets/RenderTarget;Z)V"))
    private void hollowengine$beforeMipmaps(RenderTarget target, boolean alternate, Operation<Void> original,
                                            @Local(ordinal = 0) int passIndex) {
        if (target != null && target == renderTargets.get(0)) {
            var pass = (IrisTargetAccess.CompositePass) passes.get(passIndex);
            BootstrapRuntimeManager.bridge().irisShaders().beforeSceneMipmaps(
                    pipeline, pass.hollowengine$programName(), target, alternate);
        }
        original.call(target, alternate);
    }

    @Override
    public void hollowengine$refreshSize(RenderTargets targets) {
        for (Object pass : passes) ((IrisTargetAccess.Composite) pass).hollowengine$refreshSize(targets);
    }
}
