package ru.hollowhorizon.hollowengine.bootstrap.mixins.client.iris;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.irisshaders.iris.compat.dh.DHCompat;
import net.irisshaders.iris.gl.image.GlImage;
import net.irisshaders.iris.gl.program.ComputeProgram;
import net.irisshaders.iris.pathways.HorizonRenderer;
import net.irisshaders.iris.pipeline.CustomTextureManager;
import net.irisshaders.iris.shadows.ShadowCompositeRenderer;
import net.irisshaders.iris.shadows.ShadowRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.irisshaders.iris.gl.buffer.ShaderStorageBufferHolder;
import net.irisshaders.iris.gl.framebuffer.GlFramebuffer;
import net.irisshaders.iris.shadows.ShadowRenderTargets;
import net.irisshaders.iris.uniforms.custom.CustomUniforms;
import net.irisshaders.iris.pathways.CenterDepthSampler;
import net.irisshaders.iris.pipeline.CompositeRenderer;
import net.irisshaders.iris.pipeline.FinalPassRenderer;
import net.irisshaders.iris.targets.RenderTargets;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.pipeline.programs.ShaderKey;
import net.irisshaders.iris.shaderpack.programs.ProgramSet;
import net.irisshaders.iris.shaderpack.programs.ProgramSource;
import net.minecraft.client.renderer.ShaderInstance;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.hollowhorizon.hollowengine.bootstrap.impl.BootstrapRuntimeManager;
import ru.hollowhorizon.hollowengine.fabric.internal.accessors.IrisRenderingPipelineAccessor;
import ru.hollowhorizon.hollowengine.fabric.internal.accessors.IrisTargetAccess;

import java.io.IOException;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@Mixin(value = IrisRenderingPipeline.class, remap = false)
public abstract class IrisRenderingPipelineMixin implements IrisRenderingPipelineAccessor {
    @Shadow
    private boolean initializedBlockIds;

    @Shadow private ShaderStorageBufferHolder shaderStorageBufferHolder;

    @Override
    public void hollowengine$bindStorage() {
        if (shaderStorageBufferHolder != null) shaderStorageBufferHolder.setupBuffers();
    }

    @Shadow @Final private CompositeRenderer beginRenderer;
    @Shadow @Final private CompositeRenderer prepareRenderer;
    @Shadow @Final private CompositeRenderer deferredRenderer;
    @Shadow @Final private CompositeRenderer compositeRenderer;

    @Override
    public void hollowengine$refreshSizes() {
        RenderTargets targets = hollowengine$renderTargets();
        ((IrisTargetAccess.Composite) beginRenderer).hollowengine$refreshSize(targets);
        ((IrisTargetAccess.Composite) prepareRenderer).hollowengine$refreshSize(targets);
        ((IrisTargetAccess.Composite) deferredRenderer).hollowengine$refreshSize(targets);
        ((IrisTargetAccess.Composite) compositeRenderer).hollowengine$refreshSize(targets);
    }

    @Override
    @Accessor("renderTargets")
    public abstract RenderTargets hollowengine$renderTargets();

    @Override
    @Accessor("finalPassRenderer")
    public abstract FinalPassRenderer hollowengine$finalPass();

    @Override
    @Accessor("centerDepthSampler")
    public abstract CenterDepthSampler hollowengine$centerDepth();

    @Unique
    private ProgramSet hollowengine$programSet;

    @Shadow @Final private Set<ShaderInstance> loadedShaders;
    @Shadow @Final private CustomUniforms customUniforms;
    @Shadow private ShadowRenderTargets shadowRenderTargets;
    @Shadow @Final private ShadowCompositeRenderer shadowCompositeRenderer;
    @Shadow @Final private ShadowRenderer shadowRenderer;
    @Shadow @Final private CustomTextureManager customTextureManager;
    @Shadow @Final private DynamicTexture whitePixel;
    @Shadow @Final private Set<GlImage> customImages;
    @Shadow @Final private ComputeProgram[] setup;
    @Shadow @Final private ComputeProgram[] shadowComputes;
    @Shadow @Final private DHCompat dhCompat;

    @Unique private boolean hollowengine$shadersReleased;

    @Inject(method = "destroyShaders", at = @At("HEAD"))
    private void hollowengine$onShadersReleased(CallbackInfo ci) {
        hollowengine$shadersReleased = true;
    }

    @Invoker("destroyShaders")
    protected abstract void hollowengine$destroyShaders();

    @ModifyExpressionValue(method = "<init>", at = @At(value = "NEW", target = "net/irisshaders/iris/pathways/HorizonRenderer"))
    private HorizonRenderer hollowengine$beginConstruction(HorizonRenderer horizon) {
        BootstrapRuntimeManager.bridge().irisShaders().onConstructionFailure(failure -> {
            if (loadedShaders != null && !hollowengine$shadersReleased) {
                hollowengine$release(failure, this::hollowengine$destroyShaders);
            }
            if (shadowCompositeRenderer != null) hollowengine$release(failure, shadowCompositeRenderer::destroy);
            if (beginRenderer != null) hollowengine$release(failure, beginRenderer::destroy);
            if (prepareRenderer != null) hollowengine$release(failure, prepareRenderer::destroy);
            if (deferredRenderer != null) hollowengine$release(failure, deferredRenderer::destroy);
            if (compositeRenderer != null) hollowengine$release(failure, compositeRenderer::destroy);
            if (hollowengine$finalPass() != null) hollowengine$release(failure, hollowengine$finalPass()::destroy);
            if (hollowengine$centerDepth() != null) hollowengine$release(failure, hollowengine$centerDepth()::destroy);
            if (customTextureManager != null) hollowengine$release(failure, customTextureManager::destroy);
            if (whitePixel != null) hollowengine$release(failure, whitePixel::close);
            hollowengine$release(failure, horizon::destroy);
            hollowengine$release(failure, () -> Minecraft.getInstance().getMainRenderTarget().bindWrite(false));
            if (hollowengine$renderTargets() != null) hollowengine$release(failure, hollowengine$renderTargets()::destroy);
            if (dhCompat != null) hollowengine$release(failure, dhCompat::clearPipeline);
            if (customImages != null) for (GlImage image : customImages) hollowengine$release(failure, image::destroy);
            if (setup != null) for (ComputeProgram compute : setup) if (compute != null) hollowengine$release(failure, compute::destroy);
            if (shadowComputes != null) for (ComputeProgram compute : shadowComputes) if (compute != null) hollowengine$release(failure, compute::destroy);
            if (shadowRenderTargets != null) hollowengine$release(failure, shadowRenderTargets::destroy);
            if (shadowRenderer != null) hollowengine$release(failure, shadowRenderer::destroy);
            if (shaderStorageBufferHolder != null) hollowengine$release(failure, shaderStorageBufferHolder::destroyBuffers);
        });
        return horizon;
    }

    @Unique
    private static void hollowengine$release(Throwable failure, Runnable cleanup) {
        try {
            cleanup.run();
        } catch (Exception error) {
            failure.addSuppressed(error);
        }
    }

    @Unique
    private final Map<ShaderInstance, List<GlFramebuffer>> hollowengine$variantTargets = new IdentityHashMap<>();

    @Override
    public Iterable<ShaderInstance> hollowengine$loadedShaders() {
        return loadedShaders;
    }

    @Override
    public void hollowengine$discardVariant(ShaderInstance shader) {
        List<GlFramebuffer> owned = hollowengine$variantTargets.remove(shader);
        if (owned == null) return;
        loadedShaders.remove(shader);
        ((CustomUniformsAccessor) (Object) customUniforms).hollowengine$locations().remove(shader);
        try {
            shader.clear();
            shader.close();
        } finally {
            List<GlFramebuffer> main = ((IrisTargetAccess) hollowengine$renderTargets()).hollowengine$framebuffers();
            for (GlFramebuffer fb : owned) {
                if (main.remove(fb) || (shadowRenderTargets != null && ((ShadowTargetsAccessor) (Object) shadowRenderTargets)
                        .hollowengine$ownedFramebuffers().remove(fb))) fb.destroy();
            }
        }
    }

    @Inject(method = "destroy", at = @At("HEAD"))
    private void hollowengine$releaseVariants(CallbackInfo ci) {
        BootstrapRuntimeManager.bridge().releaseShaderVariants(this);
    }

    @Inject(method = "<init>", at = @At("TAIL"))
    private void hollowengine$captureProgramSet(ProgramSet set, CallbackInfo ci) {
        hollowengine$programSet = set;
        BootstrapRuntimeManager.bridge().irisShaders().createPrograms((IrisRenderingPipeline) (Object) this);
    }

    @Inject(method = "finalizeLevelRendering", at = @At("RETURN"))
    private void hollowengine$afterFinalPass(CallbackInfo ci) {
        BootstrapRuntimeManager.bridge().onIrisLevelFinished();
    }

    @Override
    public ProgramSet getProgramSet() {
        return hollowengine$programSet;
    }

    @Override
    public boolean hollowengine$blockIdsReady() {
        return initializedBlockIds;
    }

    @Override
    public void hollowengine$inheritBlockIds(IrisRenderingPipelineAccessor source) {
        if (hollowengine$programSet == source.getProgramSet() && source.hollowengine$blockIdsReady()) {
            initializedBlockIds = true;
        }
    }

    @Override
    public ShaderInstance hollowengine$createShader(
            String name, Optional<ProgramSource> source, ShaderKey key
    ) throws IOException {
        return hollowengine$variant(name, source, key, false);
    }

    @Override
    public ShaderInstance hollowengine$createShadowShader(
            String name, Optional<ProgramSource> source, ShaderKey key
    ) throws IOException {
        return hollowengine$variant(name, source, key, true);
    }

    @Unique
    private ShaderInstance hollowengine$variant(
            String name, Optional<ProgramSource> source, ShaderKey key, boolean shadow
    ) throws IOException {
        List<GlFramebuffer> targets = shadow
                ? ((ShadowTargetsAccessor) (Object) shadowRenderTargets).hollowengine$ownedFramebuffers()
                : ((IrisTargetAccess) hollowengine$renderTargets()).hollowengine$framebuffers();
        int start = targets.size();
        try {
            ShaderInstance shader = shadow ? hollowengine$newShadow(name, source, key) : hollowengine$newShader(name, source, key);
            hollowengine$variantTargets.put(shader, List.copyOf(targets.subList(start, targets.size())));
            return shader;
        } catch (IOException | RuntimeException error) {
            while (targets.size() > start) targets.removeLast().destroy();
            throw error;
        }
    }

    @Invoker("createShader")
    protected abstract ShaderInstance hollowengine$newShader(
            String name, Optional<ProgramSource> source, ShaderKey key
    ) throws IOException;

    @Invoker("createShadowShader")
    protected abstract ShaderInstance hollowengine$newShadow(
            String name, Optional<ProgramSource> source, ShaderKey key
    ) throws IOException;
}
