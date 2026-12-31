package ru.hollowhorizon.hollowengine.bootstrap.mixins.client.iris;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.irisshaders.iris.gl.framebuffer.GlFramebuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.hollowhorizon.hollowengine.fabric.internal.accessors.IrisTargetAccess;

/** Preserve Iris's references to the original FBO while selecting the matching view at bind time. */
@Mixin(value = GlFramebuffer.class, remap = false)
public abstract class GlFramebufferMixin implements IrisTargetAccess.Framebuffer {
    @Unique private GlFramebuffer hollowengine$view;
    @Unique private boolean hollowengine$depthOnly;

    @Override
    public void hollowengine$select(GlFramebuffer view) {
        hollowengine$view = view;
    }

    @Override
    public boolean hollowengine$depthOnly() {
        return hollowengine$depthOnly;
    }

    @Inject(method = "noDrawBuffers", at = @At("RETURN"))
    private void hollowengine$markDepthOnly(CallbackInfo ci) {
        hollowengine$depthOnly = true;
    }

    @Inject(method = "getColorAttachment", at = @At("HEAD"), cancellable = true)
    private void hollowengine$color(int index, CallbackInfoReturnable<Integer> cir) {
        if (hollowengine$view != null) cir.setReturnValue(hollowengine$view.getColorAttachment(index));
    }

    @ModifyExpressionValue(
            method = {"bind", "bindAsReadBuffer", "bindAsDrawBuffer", "getId"},
            at = @At(value = "INVOKE", target = "Lnet/irisshaders/iris/gl/framebuffer/GlFramebuffer;getGlId()I")
    )
    private int hollowengine$framebuffer(int original) {
        return hollowengine$view == null ? original : hollowengine$view.getId();
    }
}
