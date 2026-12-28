package ru.hollowhorizon.hollowengine.fabric.internal.accessors;

import net.irisshaders.iris.gl.program.GlUniform1iCall;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.pipeline.WorldRenderingPipeline;
import net.irisshaders.iris.targets.RenderTarget;
import net.irisshaders.iris.shaderpack.programs.ProgramSet;
import ru.hollowhorizon.hollowengine.bridge.client.ShaderSamplers;

import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

public interface IrisShaderBridge {
    IrisRenderingPipeline create(ProgramSet original, Function<ProgramSet, IrisRenderingPipeline> factory);
    void onConstructionFailure(Consumer<Throwable> rollback);
    void createPrograms(IrisRenderingPipeline pipeline);
    void beforeSceneMipmaps(WorldRenderingPipeline pipeline, String program, RenderTarget scene, boolean alternate);
    void link(int program, Set<Integer> reserved, List<GlUniform1iCall> calls, ShaderSamplers.Holder target);
}
