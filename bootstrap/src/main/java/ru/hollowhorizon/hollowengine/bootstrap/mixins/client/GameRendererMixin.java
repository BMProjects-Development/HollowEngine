package ru.hollowhorizon.hollowengine.bootstrap.mixins.client;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalBooleanRef;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.server.packs.resources.ResourceProvider;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.hollowhorizon.hollowengine.bootstrap.impl.BootstrapRuntimeManager;

import java.util.Map;

@Mixin(GameRenderer.class)
public class GameRendererMixin {
    @Shadow @Final private Map<String, ShaderInstance> shaders;

    @Inject(method = "reloadShaders", at = @At("RETURN"))
    private void hollowengine$createVariants(ResourceProvider resources, CallbackInfo ci) {
        BootstrapRuntimeManager.bridge().onVanillaShadersLoaded((GameRenderer) (Object) this, resources, shaders);
    }

    @Inject(method = "shutdownShaders", at = @At("HEAD"))
    private void hollowengine$releaseVariants(CallbackInfo ci) {
        BootstrapRuntimeManager.bridge().releaseShaderVariants(this);
    }

    @Inject(method = "getMainCamera", at = @At("HEAD"), cancellable = true)
    private void hollowengine$worldPreviewCamera(CallbackInfoReturnable<Camera> cir) {
        var preview = BootstrapRuntimeManager.bridge().getWorldPreviewCamera();
        if (preview != null) cir.setReturnValue(preview);
    }

    @Unique private boolean hollowengine$replacePlayerWorld;

    @WrapOperation(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;renderLevel(Lnet/minecraft/client/DeltaTracker;)V"))
    private void hollowengine$playerFrame(GameRenderer renderer, DeltaTracker delta, Operation<Void> original,
                                          @Share("worldReplaced") LocalBooleanRef replaced) {
        var bridge = BootstrapRuntimeManager.bridge();
        bridge.onBeforeLevelFrame(Minecraft.getInstance(), delta);
        replaced.set(!bridge.shouldRenderPlayerWorld());
        boolean previous = hollowengine$replacePlayerWorld;
        hollowengine$replacePlayerWorld = replaced.get();
        try {
            original.call(renderer, delta);
        } finally {
            hollowengine$replacePlayerWorld = previous;
        }
    }

    @WrapOperation(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;renderLevel(Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/GameRenderer;Lnet/minecraft/client/renderer/LightTexture;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V"))
    private void hollowengine$drawWorld(LevelRenderer level, DeltaTracker delta, boolean outline, Camera camera,
                                        GameRenderer renderer, LightTexture light, Matrix4f view, Matrix4f projection,
                                        Operation<Void> original) {
        if (hollowengine$replacePlayerWorld) {
            RenderSystem.clearColor(0, 0, 0, 1);
            RenderSystem.clear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX);
        } else {
            original.call(level, delta, outline, camera, renderer, light, view, projection);
        }
        BootstrapRuntimeManager.bridge().onPlayerViewReady(camera, projection);
    }

    @Inject(method = "renderItemInHand", at = @At("HEAD"), cancellable = true)
    private void onRenderItemInHand(Camera camera, float partialTick, Matrix4f projectionMatrix, CallbackInfo ci) {
        if (BootstrapRuntimeManager.bridge().onRenderItemInHand(camera, partialTick, projectionMatrix)) {
            ci.cancel();
        }
    }

    @WrapWithCondition(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;tryTakeScreenshotIfNeeded()V"))
    private boolean hollowengine$worldScreenshot(GameRenderer renderer, @Share("worldReplaced") LocalBooleanRef replaced) {
        if (replaced.get()) return false;
        BootstrapRuntimeManager.bridge().onLevelFrameRendered(Minecraft.getInstance());
        return true;
    }

    @WrapWithCondition(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;doEntityOutline()V"))
    private boolean hollowengine$worldOutline(LevelRenderer renderer, @Share("worldReplaced") LocalBooleanRef replaced) {
        return !replaced.get();
    }

    @Inject(method = "getFov", at = @At("RETURN"), cancellable = true)
    private void onGetFov(Camera camera, float partialTick, boolean changingFov, CallbackInfoReturnable<Double> cir) {
        double fov = BootstrapRuntimeManager.bridge().onCameraFov(
                (GameRenderer) (Object) this,
                camera,
                cir.getReturnValue(),
                partialTick,
                changingFov
        );
        cir.setReturnValue(fov);
    }
}
