package ru.hollowhorizon.hollowengine.bootstrap.mixins.client.iris;

import net.irisshaders.iris.gl.blending.AlphaTest;
import net.irisshaders.iris.shaderpack.ShaderPack;
import net.irisshaders.iris.shaderpack.properties.ProgramDirectives;
import net.irisshaders.iris.shaderpack.include.AbsolutePackPath;
import net.irisshaders.iris.shaderpack.loading.ProgramId;
import net.irisshaders.iris.shaderpack.programs.ProgramSet;
import net.irisshaders.iris.shaderpack.programs.ProgramSource;
import net.irisshaders.iris.shaderpack.properties.ShaderProperties;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.hollowhorizon.hollowengine.fabric.internal.accessors.ProgramSetAccessor;

import java.util.EnumMap;
import java.util.Map;
import java.util.function.Function;

@Mixin(value = ProgramSet.class, remap = false)
public abstract class ProgramSetMixin implements ProgramSetAccessor {
    @Shadow @Final private ShaderPack pack;
    @Shadow @Final private EnumMap<ProgramId, ProgramSource> gbufferPrograms;
    @Unique private AbsolutePackPath hollowengine$root;
    @Unique private Function<AbsolutePackPath, String> hollowengine$source;
    @Unique private ShaderProperties hollowengine$properties;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void hollowengine$rememberInputs(AbsolutePackPath root, Function<AbsolutePackPath, String> source,
                                            ShaderProperties properties, ShaderPack pack, CallbackInfo ci) {
        hollowengine$root = root;
        hollowengine$source = source;
        hollowengine$properties = properties;
    }

    @Override
    public ProgramSet hollowengine$copy(Map<String, String> files) {
        return new ProgramSet(hollowengine$root, path -> {
            String name = path.getPathString();
            String replacement = files.get(name.substring(name.lastIndexOf('/') + 1));
            return replacement != null ? replacement : hollowengine$source.apply(path);
        }, hollowengine$properties, pack);
    }

    @Override
    public Map<ProgramId, ProgramSource> hollowengine$programs() {
        return gbufferPrograms;
    }

    @Override
    public ProgramDirectives hollowengine$materialDirectives(ProgramDirectives original) {
        ProgramDirectives copy = original.withOverriddenDrawBuffers(original.getDrawBuffers());
        ProgramDirectivesAccessor fields = (ProgramDirectivesAccessor) copy;
        fields.hollowengine$alphaTest(AlphaTest.ALWAYS);
        fields.hollowengine$unknownDrawBuffers(original.hasUnknownDrawBuffers());
        return copy;
    }

    @Override
    public ShaderProperties hollowengine$properties() {
        return hollowengine$properties;
    }
}
