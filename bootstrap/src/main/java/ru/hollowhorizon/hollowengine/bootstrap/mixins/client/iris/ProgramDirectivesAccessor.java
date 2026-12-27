package ru.hollowhorizon.hollowengine.bootstrap.mixins.client.iris;

import net.irisshaders.iris.gl.blending.AlphaTest;
import net.irisshaders.iris.shaderpack.properties.ProgramDirectives;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = ProgramDirectives.class, remap = false)
public interface ProgramDirectivesAccessor {
    @Mutable
    @Accessor("alphaTestOverride")
    void hollowengine$alphaTest(AlphaTest alphaTest);

    @Accessor("unknownDrawBuffers")
    void hollowengine$unknownDrawBuffers(boolean unknown);
}
