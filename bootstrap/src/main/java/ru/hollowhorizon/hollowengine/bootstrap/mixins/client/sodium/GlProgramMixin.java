package ru.hollowhorizon.hollowengine.bootstrap.mixins.client.sodium;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.hollowhorizon.hollowengine.bridge.client.ShaderBindingHolder;

@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.gl.shader.GlProgram", remap = false)
public abstract class GlProgramMixin implements ShaderBindingHolder {
    @Unique private Runnable hollowengine$bindings;

    @Override
    public void hollowengine$setBindings(Runnable bindings) {
        hollowengine$bindings = bindings;
    }

    @Inject(method = "bind", at = @At("RETURN"))
    private void hollowengine$applyBindings(CallbackInfo ci) {
        if (hollowengine$bindings != null) hollowengine$bindings.run();
    }

    @Inject(method = {"unbind", "delete"}, at = @At("HEAD"))
    private void hollowengine$releaseBindings(CallbackInfo ci) {
        if (hollowengine$bindings instanceof ShaderBindingHolder.Scoped scoped) scoped.release();
    }
}
