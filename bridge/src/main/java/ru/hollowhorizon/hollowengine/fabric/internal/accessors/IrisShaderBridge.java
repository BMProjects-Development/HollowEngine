package ru.hollowhorizon.hollowengine.fabric.internal.accessors;

import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.shaderpack.programs.ProgramSet;
import net.minecraft.client.renderer.ShaderInstance;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.function.Function;

public interface IrisShaderBridge {
    IrisRenderingPipeline create(ProgramSet original, Function<ProgramSet, IrisRenderingPipeline> factory);
    Map<String, ShaderInstance> createPrograms(IrisRenderingPipeline pipeline);
    @Nullable Runnable link(int program);
}
