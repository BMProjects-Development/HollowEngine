package ru.hollowhorizon.hollowengine.bootstrap.mixins.client.iris;

import net.irisshaders.iris.gl.framebuffer.GlFramebuffer;
import net.irisshaders.iris.shadows.ShadowRenderTargets;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

@Mixin(value = ShadowRenderTargets.class, remap = false)
public interface ShadowTargetsAccessor {
    @Accessor("ownedFramebuffers")
    List<GlFramebuffer> hollowengine$ownedFramebuffers();
}
