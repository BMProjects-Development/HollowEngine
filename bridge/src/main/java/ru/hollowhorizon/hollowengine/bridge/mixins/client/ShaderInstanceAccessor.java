package ru.hollowhorizon.hollowengine.bridge.mixins.client;

import com.mojang.blaze3d.shaders.Uniform;
import net.minecraft.client.renderer.ShaderInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

@Mixin(ShaderInstance.class)
public interface ShaderInstanceAccessor {
    @Accessor("samplerNames")
    List<String> samplerNames();

    @Accessor("samplerLocations")
    List<Integer> samplerLocations();

    @Accessor("uniforms")
    List<Uniform> uniforms();
}
