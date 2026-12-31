package ru.hollowhorizon.hollowengine.bootstrap.mixins.client.iris;

import com.google.common.collect.ImmutableList;
import net.irisshaders.iris.gl.framebuffer.GlFramebuffer;
import net.irisshaders.iris.pipeline.FinalPassRenderer;
import net.irisshaders.iris.targets.RenderTargets;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import ru.hollowhorizon.hollowengine.fabric.internal.accessors.IrisTargetAccess;

@Mixin(value = FinalPassRenderer.class, remap = false)
public abstract class FinalPassRendererMixin implements IrisTargetAccess.FinalPass {
    @Shadow @Final private ImmutableList<?> swapPasses;

    @Shadow @Final private GlFramebuffer colorHolder;
    @Shadow private int lastColorTextureVersion;
    @Shadow private int lastColorTextureId;

    @Override
    public void hollowengine$refreshTargets(RenderTargets targets, int output, int version) {
        if (lastColorTextureId != output || lastColorTextureVersion != version) {
            colorHolder.addColorAttachment(0, output);
            lastColorTextureId = output;
            lastColorTextureVersion = version;
        }
        for (Object pass : swapPasses) ((IrisTargetAccess.Swap) pass).hollowengine$refreshTarget(targets);
    }
}
