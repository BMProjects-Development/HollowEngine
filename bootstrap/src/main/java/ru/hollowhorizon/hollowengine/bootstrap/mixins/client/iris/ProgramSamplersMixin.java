package ru.hollowhorizon.hollowengine.bootstrap.mixins.client.iris;

import net.irisshaders.iris.gl.program.ProgramSamplers;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.hollowhorizon.hollowengine.bridge.client.ShaderBindingHolder;
import ru.hollowhorizon.hollowengine.bridge.client.ShaderSamplers;

@Mixin(value = ProgramSamplers.class, remap = false)
public abstract class ProgramSamplersMixin implements ShaderSamplers.Holder {
    @Unique private ShaderSamplers.Layout hollowengine$layout;

    @Override
    public void hollowengine$setLayout(ShaderSamplers.Layout layout) {
        hollowengine$layout = layout;
    }

    @Override
    public ShaderSamplers.Layout hollowengine$layout() {
        return hollowengine$layout;
    }

    @Unique private Runnable hollowengine$bindings;

    @Override
    public void hollowengine$setBindings(Runnable bindings) {
        hollowengine$bindings = bindings;
    }

    @Inject(method = "update", at = @At("RETURN"))
    private void hollowengine$applyBindings(CallbackInfo ci) {
        if (hollowengine$bindings != null) hollowengine$bindings.run();
    }

    @Inject(method = "removeListeners", at = @At("HEAD"))
    private void hollowengine$releaseBindings(CallbackInfo ci) {
        if (hollowengine$bindings instanceof ShaderBindingHolder.Scoped scoped) scoped.release();
    }
}
