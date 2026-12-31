package ru.hollowhorizon.hollowengine.bootstrap.mixins.client;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.mojang.blaze3d.shaders.Program;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import ru.hollowhorizon.hollowengine.bridge.client.GeneratedShaderBuild;

import java.io.InputStream;

@Mixin(Program.class)
public abstract class ShaderStageMixin {
    @ModifyExpressionValue(method = "compileShaderInternal", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/platform/GlStateManager;glCreateShader(I)I", remap = false))
    private static int hollowengine$trackStage(int shader, Program.Type type, String name, InputStream input) {
        if (shader != 0 && input instanceof GeneratedShaderBuild.StageInput stage) {
            stage.onStageCreated(type, name, shader);
        }
        return shader;
    }
}
