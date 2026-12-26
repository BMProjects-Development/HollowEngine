package ru.hollowhorizon.hollowengine.bootstrap.mixins.client;

import net.minecraft.client.renderer.ShaderInstance;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.hollowhorizon.hollowengine.bootstrap.impl.BootstrapRuntimeManager;
import ru.hollowhorizon.hollowengine.bridge.client.ShaderBindingHolder;

@Mixin(ShaderInstance.class)
public abstract class ShaderInstanceMixin implements ShaderBindingHolder {
    @Shadow @Final @Mutable private int programId;
    @Unique private Runnable hollowengine$bindings;

    @Override
    public void hollowengine$setBindings(Runnable bindings) {
        hollowengine$bindings = bindings;
    }

    @Inject(method = "updateLocations", at = @At("HEAD"))
    private void hollowengine$patchBeforeUniformLookup(CallbackInfo ci) {
        var patched = BootstrapRuntimeManager.bridge().patchVanillaShader((ShaderInstance) (Object) this);
        if (patched != null) {
            programId = patched.id();
            hollowengine$bindings = patched.bindings();
        }
    }

    @Inject(method = "apply", at = @At("RETURN"))
    private void hollowengine$applyBindings(CallbackInfo ci) {
        if (hollowengine$bindings != null) hollowengine$bindings.run();
    }
}
