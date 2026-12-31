package ru.hollowhorizon.hollowengine.bootstrap.mixins.client;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceProvider;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.hollowhorizon.hollowengine.bootstrap.impl.BootstrapRuntimeManager;
import ru.hollowhorizon.hollowengine.bridge.client.GeneratedShaderBuild;
import ru.hollowhorizon.hollowengine.bridge.client.ShaderBindingHolder;

import java.io.BufferedReader;

@Mixin(ShaderInstance.class)
public abstract class ShaderInstanceMixin implements ShaderBindingHolder {
    @Shadow @Final @Mutable private int programId;
    @Unique private int hollowengine$bindingProgram;
    @Unique private Runnable hollowengine$bindings;

    @Override
    public void hollowengine$setBindings(Runnable bindings) {
        hollowengine$bindingProgram = programId;
        hollowengine$bindings = bindings;
    }

    @WrapOperation(method = "<init>", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/packs/resources/ResourceProvider;openAsReader(Lnet/minecraft/resources/ResourceLocation;)Ljava/io/BufferedReader;"))
    private BufferedReader hollowengine$trackConstruction(ResourceProvider provider, ResourceLocation location,
                                                         Operation<BufferedReader> open) {
        if (provider instanceof GeneratedShaderBuild build) build.onConstruct((ShaderInstance) (Object) this);
        return open.call(provider, location);
    }

    // Other renderers may swap in a cached program and refresh locations on the same instance.
    @WrapOperation(method = "<init>", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/ShaderInstance;updateLocations()V"))
    private void hollowengine$patchBeforeUniformLookup(ShaderInstance shader, Operation<Void> update,
                                                        @Local(argsOnly = true) ResourceProvider provider) {
        if (provider instanceof GeneratedShaderBuild build) {
            build.onLinked(shader);
        } else {
            var patched = BootstrapRuntimeManager.bridge().patchVanillaShader(shader);
            if (patched != null) {
                programId = patched.id();
                hollowengine$setBindings(patched.bindings());
            }
        }
        update.call(shader);
    }

    @Inject(method = "apply", at = @At("RETURN"))
    private void hollowengine$applyBindings(CallbackInfo ci) {
        if (hollowengine$bindings != null && programId == hollowengine$bindingProgram) hollowengine$bindings.run();
    }

    @Inject(method = {"clear", "close"}, at = @At("HEAD"))
    private void hollowengine$releaseBindings(CallbackInfo ci) {
        if (hollowengine$bindings instanceof ShaderBindingHolder.Scoped scoped) scoped.release();
    }
}
