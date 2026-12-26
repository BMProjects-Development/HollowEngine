package ru.hollowhorizon.hollowengine.bootstrap.mixins.client.iris;

import com.google.common.collect.ImmutableSet;
import net.irisshaders.iris.gl.program.GlUniform1iCall;
import net.irisshaders.iris.gl.program.ProgramSamplers;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.hollowhorizon.hollowengine.bootstrap.impl.BootstrapRuntimeManager;
import ru.hollowhorizon.hollowengine.bridge.client.ShaderSamplers;

import java.util.List;

@Mixin(value = ProgramSamplers.Builder.class, remap = false)
public abstract class ProgramSamplerBuilderMixin {
    @Shadow @Final private int program;
    @Shadow @Final private ImmutableSet<Integer> reservedTextureUnits;
    @Shadow @Final private List<GlUniform1iCall> calls;

    @Inject(method = "build", at = @At("RETURN"))
    private void hollowengine$link(CallbackInfoReturnable<ProgramSamplers> cir) {
        BootstrapRuntimeManager.bridge().irisShaders().link(program, reservedTextureUnits, calls,
                (ShaderSamplers.Holder) cir.getReturnValue());
    }
}
