package ru.hollowhorizon.hollowengine.bootstrap.mixins.client.iris;

import net.irisshaders.iris.gl.program.ProgramUniforms;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.hollowhorizon.hollowengine.bridge.client.IrisPreviewScope;
import ru.hollowhorizon.hollowengine.bridge.client.ShaderBindingHolder;

@Mixin(value = ProgramUniforms.class, remap = false)
public abstract class ProgramUniformsMixin implements ShaderBindingHolder {
    @Shadow long lastTick;
    @Shadow int lastFrame;
    @Unique private long hollowengine$lastPass;
    @Unique private Runnable hollowengine$bindings;

    @Override
    public void hollowengine$setBindings(Runnable bindings) {
        hollowengine$bindings = bindings;
    }

    @Inject(method = "update", at = @At("HEAD"))
    private void hollowengine$refreshView(CallbackInfo ci) {
        if (hollowengine$bindings != null) hollowengine$bindings.run();
        long pass = IrisPreviewScope.pass();
        if (hollowengine$lastPass == pass) return;
        hollowengine$lastPass = pass;
        // Environment overrides, including rain and world time, can differ within one game tick.
        lastTick = Long.MIN_VALUE;
        lastFrame = Integer.MIN_VALUE;
    }
}
