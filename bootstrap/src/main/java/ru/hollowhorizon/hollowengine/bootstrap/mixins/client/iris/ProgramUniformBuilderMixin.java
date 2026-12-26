package ru.hollowhorizon.hollowengine.bootstrap.mixins.client.iris;

import net.irisshaders.iris.gl.program.ProgramUniforms;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.hollowhorizon.hollowengine.bootstrap.impl.BootstrapRuntimeManager;
import ru.hollowhorizon.hollowengine.bridge.client.ShaderBindingHolder;

@Mixin(value = ProgramUniforms.Builder.class, remap = false)
public abstract class ProgramUniformBuilderMixin {
    @Shadow @Final private int program;

    @Inject(method = "buildUniforms", at = @At("RETURN"))
    private void hollowengine$link(CallbackInfoReturnable<ProgramUniforms> cir) {
        var bindings = BootstrapRuntimeManager.bridge().irisShaders().link(program);
        ((ShaderBindingHolder) cir.getReturnValue()).hollowengine$setBindings(bindings);
    }
}
