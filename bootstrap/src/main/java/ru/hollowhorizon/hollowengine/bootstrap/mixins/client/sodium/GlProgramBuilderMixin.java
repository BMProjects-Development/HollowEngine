package ru.hollowhorizon.hollowengine.bootstrap.mixins.client.sodium;

import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.hollowhorizon.hollowengine.bootstrap.impl.BootstrapRuntimeManager;
import ru.hollowhorizon.hollowengine.bridge.client.ShaderBindingHolder;

import java.util.LinkedHashMap;
import java.util.Map;

@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.gl.shader.GlProgram$Builder", remap = false)
public abstract class GlProgramBuilderMixin {
    @Shadow @Final private ResourceLocation name;
    @Shadow @Final @Mutable private int program;
    @Unique private final Map<String, Integer> hollowengine$attributes = new LinkedHashMap<>();
    @Unique private final Map<String, Integer> hollowengine$outputs = new LinkedHashMap<>();
    @Unique private Runnable hollowengine$bindings;

    @Inject(method = "bindAttribute", at = @At("RETURN"))
    private void hollowengine$attribute(String name, int index, CallbackInfoReturnable<?> cir) {
        hollowengine$attributes.put(name, index);
    }

    @Inject(method = "bindFragmentData", at = @At("RETURN"))
    private void hollowengine$output(String name, int index, CallbackInfoReturnable<?> cir) {
        hollowengine$outputs.put(name, index);
    }

    @Inject(method = "link", at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL20C;glLinkProgram(I)V", shift = At.Shift.AFTER))
    private void hollowengine$patchBeforeInterface(CallbackInfoReturnable<?> cir) {
        var patched = BootstrapRuntimeManager.bridge().patchSodiumShader(
                name.toString(), program, hollowengine$attributes, hollowengine$outputs);
        if (patched != null) {
            program = patched.id();
            hollowengine$bindings = patched.bindings();
        }
    }

    @Inject(method = "link", at = @At("RETURN"))
    private void hollowengine$assignBindings(CallbackInfoReturnable<?> cir) {
        ((ShaderBindingHolder) cir.getReturnValue()).hollowengine$setBindings(hollowengine$bindings);
    }
}
