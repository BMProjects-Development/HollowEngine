package ru.hollowhorizon.hollowengine.bridge.client;

import com.mojang.blaze3d.shaders.Program;
import net.minecraft.client.renderer.ShaderInstance;

/** Callbacks carried by the resource provider and its streams during one generated shader build. */
public interface GeneratedShaderBuild {
    void onConstruct(ShaderInstance shader);
    void onLinked(ShaderInstance shader);

    interface StageInput {
        void onStageCreated(Program.Type type, String name, int shader);
    }
}
