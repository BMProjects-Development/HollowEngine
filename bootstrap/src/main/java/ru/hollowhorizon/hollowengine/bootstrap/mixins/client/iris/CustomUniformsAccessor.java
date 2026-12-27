package ru.hollowhorizon.hollowengine.bootstrap.mixins.client.iris;

import net.irisshaders.iris.uniforms.custom.CustomUniforms;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

@Mixin(value = CustomUniforms.class, remap = false)
public interface CustomUniformsAccessor {
    @Accessor("locationMap")
    Map<Object, ?> hollowengine$locations();
}
