package ru.hollowhorizon.hollowengine.fabric.internal.accessors;

import net.minecraft.client.renderer.ShaderInstance;
import net.irisshaders.iris.pathways.CenterDepthSampler;
import net.irisshaders.iris.pipeline.FinalPassRenderer;
import net.irisshaders.iris.targets.RenderTargets;
import net.irisshaders.iris.pipeline.programs.ShaderKey;
import net.irisshaders.iris.shaderpack.programs.ProgramSet;
import net.irisshaders.iris.shaderpack.programs.ProgramSource;

import java.io.IOException;
import java.util.Map;
import java.util.Optional;

public interface IrisRenderingPipelineAccessor {
    ProgramSet getProgramSet();
    RenderTargets hollowengine$renderTargets();
    void hollowengine$refreshSizes();
    void hollowengine$bindStorage();
    FinalPassRenderer hollowengine$finalPass();
    CenterDepthSampler hollowengine$centerDepth();

    boolean hollowengine$blockIdsReady();

    void hollowengine$inheritBlockIds(IrisRenderingPipelineAccessor source);

    Map<String, ShaderInstance> hollowengine$variants();

    void hollowengine$discardVariant(ShaderInstance shader);

    ShaderInstance hollowengine$createShader(
            String name, Optional<ProgramSource> source, ShaderKey key
    ) throws IOException;

    ShaderInstance hollowengine$createShadowShader(
            String name, Optional<ProgramSource> source, ShaderKey key
    ) throws IOException;
}
