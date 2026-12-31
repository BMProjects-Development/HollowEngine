package ru.hollowhorizon.hollowengine.bootstrap.mixins.client.iris;

import net.irisshaders.iris.mixin.LevelRendererAccessor;
import net.irisshaders.iris.shadows.ShadowRenderer;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.hollowhorizon.hollowengine.bootstrap.impl.BootstrapRuntimeManager;

@Pseudo
@Mixin(value = ShadowRenderer.class)
public class ShadowRendererMixin {
    @Inject(method = "renderShadows", at = @At("HEAD"), remap = false)
    private void hollowengine$clearShadowBatch(LevelRendererAccessor levelRenderer, Camera playerCamera, CallbackInfo ci) {
        BootstrapRuntimeManager.bridge().onIrisShadowRenderStart();
    }

    @Inject(method = "renderEntities", at = @At("RETURN"), remap = false)
    private void hollowengine$drawShadowScenes(LevelRendererAccessor renderer, EntityRenderDispatcher dispatcher,
                                               MultiBufferSource.BufferSource buffers, PoseStack stack, float tick,
                                               Frustum frustum, double x, double y, double z,
                                               CallbackInfoReturnable<Integer> ci) {
        BootstrapRuntimeManager.bridge().onIrisShadowEntities(stack, x, y, z);
    }

    @Inject(
            method = "renderShadows",
            at = @At(
                    value = "CONSTANT",
                    args = "stringValue=draw entities"), remap = false
    )
    private void hollowengine$flushShadowBatch(LevelRendererAccessor levelRenderer, Camera playerCamera, CallbackInfo ci) {
        BootstrapRuntimeManager.bridge().onIrisShadowRenderBeforeEndBatch();
    }

    @Inject(method = "renderShadows", at = @At("RETURN"), remap = false)
    private void hollowengine$clearShadowBatchAfter(LevelRendererAccessor levelRenderer, Camera playerCamera, CallbackInfo ci) {
        BootstrapRuntimeManager.bridge().onIrisShadowRenderEnd();
    }
}
