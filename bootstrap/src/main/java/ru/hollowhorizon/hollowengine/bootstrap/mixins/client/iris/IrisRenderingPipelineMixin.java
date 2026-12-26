package ru.hollowhorizon.hollowengine.bootstrap.mixins.client.iris;

import net.irisshaders.iris.gl.buffer.ShaderStorageBufferHolder;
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

    @Override
    public Iterable<ShaderInstance> hollowengine$loadedShaders() {
        return loadedShaders;
    }

    @Override
    public void hollowengine$discardVariant(ShaderInstance shader) {
        if (loadedShaders.remove(shader)) {
            shader.clear();
            shader.close();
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
    @Invoker("createShader")
    public abstract ShaderInstance hollowengine$createShader(
            String name, Optional<ProgramSource> source, ShaderKey key
    ) throws IOException;

    @Override
    @Invoker("createShadowShader")
    public abstract ShaderInstance hollowengine$createShadowShader(
            String name, Optional<ProgramSource> source, ShaderKey key
    ) throws IOException;
}
