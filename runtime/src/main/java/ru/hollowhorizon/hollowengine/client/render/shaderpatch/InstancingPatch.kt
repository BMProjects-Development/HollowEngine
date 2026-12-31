package ru.hollowhorizon.hollowengine.client.render.shaderpatch

import ru.hollowhorizon.hollowengine.client.models.internal.rendering.StaticInstanceData
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslFunction
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslStage
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.pbr.FRAME_FUNCTION

internal const val SLOT_ATTRIBUTE = "_he_Slot"
internal const val SLOT_COUNT_UNIFORM = "_he_SlotCount"
internal const val TRANSFORMS_UNIFORM = "_he_Transforms"
internal const val INSTANCE_MODEL_VIEW = "_he_ModelViewMat"
internal const val GLTF_ENTITY = "hollowengine:gltf_entity-1.21.1"
internal const val INSTANCED_OPAQUE = "hollowengine:instanced/entities"
internal const val INSTANCED_TRANSLUCENT = "hollowengine:instanced/entities_translucent"
internal const val INSTANCED_SHADOW = "hollowengine:instanced/shadow_entities"

internal val vanillaInstancing = shaderPatch("hollowengine:vanilla_instancing", ShaderBackend.VANILLA) {
    instancedPrograms {
        val main = function("main", emptyList())
        require(hasDeclaration("mat4", "ModelViewMat") && hasDeclaration("mat3", "NormalMat"))
        require(hasDeclaration("ivec2", "UV1") && hasDeclaration("ivec2", "UV2"))
        vertexInput("ivec2", "InstanceUV1")
        vertexInput("ivec2", "InstanceUV2")
        main.prepend("mat4 he_ObjectToView = $INSTANCE_MODEL_VIEW();")
        main.replaceInput("ModelViewMat", "he_ObjectToView")
        main.replaceInput("NormalMat", "_he_NormalMat()")
        if (!hasMaterialWindow) main.replaceReferences("UV0", "_he_InstanceUV(UV0)")
        main.replaceInput("UV1", "InstanceUV1")
        main.replaceInput("UV2", "InstanceUV2")
    }
}

private fun GlslFunction.replaceInput(name: String, expression: String) {
    require(replaceReferences(name, expression) > 0) { "Missing instanced vertex input '$name'" }
}

internal val GlslStage.hasMaterialWindow get() = functions(FRAME_FUNCTION).isNotEmpty()

internal fun ShaderPatchScope.instancedPrograms(edit: GlslStage.() -> Unit) {
    val transforms = samplerBuffer(TRANSFORMS_UNIFORM, StaticInstanceData.HEADER_TEXELS + StaticInstanceData.SLOT_TEXELS)
    val slotCount = uniform<Int>(SLOT_COUNT_UNIFORM)
    val slot = attribute<Float>(SLOT_ATTRIBUTE)
    for (id in programs) program(id, ShaderStage.VERTEX) {
        declare(transforms, slotCount, slot)
        declare(instanceTransforms)
        if (hasMaterialWindow) function(FRAME_FUNCTION, emptyList()).body("return _he_InstanceWindow();")
        function("main", emptyList()).prepend("""
            if (_he_SlotMat()[3].w == 0.0) {
                gl_Position = vec4(2.0, 0.0, 0.0, 1.0);
                return;
            }
        """.trimIndent())
        edit()
    }
}

private val instanceTransforms = """
    int _he_InstanceBase() {
        return gl_InstanceID * (${StaticInstanceData.HEADER_TEXELS} + ${StaticInstanceData.SLOT_TEXELS} * $SLOT_COUNT_UNIFORM);
    }
    vec4 _he_InstanceWindow() {
        return texelFetch($TRANSFORMS_UNIFORM, _he_InstanceBase() + ${StaticInstanceData.UV_TEXEL});
    }
    vec2 _he_InstanceUV(vec2 uv) {
        vec4 window = _he_InstanceWindow();
        return window.xy + uv * window.zw;
    }
    mat4 _he_SlotMat() {
        int slot = $SLOT_COUNT_UNIFORM == 1 ? 0 : int($SLOT_ATTRIBUTE + 0.5);
        int at = _he_InstanceBase() + ${StaticInstanceData.HEADER_TEXELS} + slot * ${StaticInstanceData.SLOT_TEXELS};
        return mat4(texelFetch($TRANSFORMS_UNIFORM, at), texelFetch($TRANSFORMS_UNIFORM, at + 1),
                    texelFetch($TRANSFORMS_UNIFORM, at + 2), texelFetch($TRANSFORMS_UNIFORM, at + 3));
    }
    mat4 $INSTANCE_MODEL_VIEW() {
        int base = _he_InstanceBase();
        return mat4(texelFetch($TRANSFORMS_UNIFORM, base), texelFetch($TRANSFORMS_UNIFORM, base + 1),
                    texelFetch($TRANSFORMS_UNIFORM, base + 2), texelFetch($TRANSFORMS_UNIFORM, base + 3)) * _he_SlotMat();
    }
    mat3 _he_NormalMat() {
        int base = _he_InstanceBase();
        mat3 instanceNormal = mat3(texelFetch($TRANSFORMS_UNIFORM, base + 4).xyz,
                                   texelFetch($TRANSFORMS_UNIFORM, base + 5).xyz,
                                   texelFetch($TRANSFORMS_UNIFORM, base + 6).xyz);
        mat3 slot = mat3(_he_SlotMat());
        float det = determinant(slot);
        if (abs(det) < 1e-8) return instanceNormal;
        return instanceNormal * transpose(inverse(slot)) * pow(abs(det), 1.0 / 3.0);
    }
""".trimIndent()
