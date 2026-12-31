package ru.hollowhorizon.hollowengine.bootstrap.mixins.client.sodium;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.caffeinemc.mods.sodium.client.gl.shader.GlProgram;
import net.caffeinemc.mods.sodium.client.render.chunk.shader.ChunkShaderTextureSlot;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.opengl.GL20C;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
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
import java.util.function.Function;

@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.gl.shader.GlProgram$Builder", remap = false)
public abstract class GlProgramBuilderMixin {
    @Shadow @Final private ResourceLocation name;
    @Unique private final Map<String, Integer> hollowengine$attributes = new LinkedHashMap<>();
    @Unique private final Map<String, Integer> hollowengine$outputs = new LinkedHashMap<>();

    @Inject(method = "bindAttribute", at = @At("RETURN"))
    private void hollowengine$attribute(String name, int index, CallbackInfoReturnable<?> cir) {
        hollowengine$attributes.put(name, index);
    }

    @Inject(method = "bindFragmentData", at = @At("RETURN"))
    private void hollowengine$output(String name, int index, CallbackInfoReturnable<?> cir) {
        hollowengine$outputs.put(name, index);
    }

    @WrapOperation(method = "link", at = @At(value = "NEW", target = "net/caffeinemc/mods/sodium/client/gl/shader/GlProgram"))
    private GlProgram<?> hollowengine$createProgram(int program, Function<?, ?> factory, Operation<GlProgram<?>> create) {
        var patched = BootstrapRuntimeManager.bridge().patchSodiumShader(
                name.toString(), program, hollowengine$attributes, hollowengine$outputs, ChunkShaderTextureSlot.values().length);
        if (patched == null) return create.call(program, factory);
        return (GlProgram<?>) patched.createHost(name.toString(), program,
                id -> (ShaderBindingHolder) create.call(id, factory), GL20C::glDeleteProgram);
    }
}
