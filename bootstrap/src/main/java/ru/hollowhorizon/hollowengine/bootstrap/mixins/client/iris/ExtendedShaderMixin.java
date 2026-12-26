package ru.hollowhorizon.hollowengine.bootstrap.mixins.client.iris;

import net.irisshaders.iris.gl.program.ProgramSamplers;
import net.irisshaders.iris.pipeline.programs.ExtendedShader;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import ru.hollowhorizon.hollowengine.bridge.client.ShaderSamplers;

@Mixin(value = ExtendedShader.class, remap = false)
public abstract class ExtendedShaderMixin implements ShaderSamplers {
    @Shadow @Final private ProgramSamplers samplers;

    @Override
    public ShaderSamplers.Holder hollowengine$samplers() {
        return (ShaderSamplers.Holder) samplers;
    }
}
