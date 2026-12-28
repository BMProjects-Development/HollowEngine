package ru.hollowhorizon.hollowengine.fabric.internal.rendering

import ru.hollowhorizon.hollowengine.client.render.shaderpatch.INSTANCE_MODEL_VIEW
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderBackend
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslStage
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.instancedPrograms
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.hasMaterialWindow
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.shaderPatch

internal val irisInstancing = shaderPatch("hollowengine:instancing", ShaderBackend.IRIS) {
    instancedPrograms { applyInstancing() }
}

/** Adapts the pack's legacy vertex inputs before Iris upgrades the shader to core GLSL. */
private fun GlslStage.applyInstancing() {
    function("main", emptyList())
    val transforms = calls("ftransform").filter { it.arguments.isEmpty() }
    val matrices = mapOf(
        "gl_ModelViewMatrix" to "$INSTANCE_MODEL_VIEW()",
        "gl_ModelViewProjectionMatrix" to "_he_ModelViewProjectionMat()",
    )
    val matrixInput = matrices.keys.any { references(it).isNotEmpty() || references("${it}Transpose").isNotEmpty() }
    require(transforms.isNotEmpty() || matrixInput) {
        "No compatible model-view input for instancing"
    }

    vertexInput("vec3", "Position")
    vertexInput("vec2", "UV0")
    vertexInput("vec3", "Normal")
    declare(compatibilityVertexInputs)

    transforms.forEach { it.replace("_he_ModelViewProjectionMat() * _he_Vertex()") }
    for ((name, value) in matrices) {
        replaceReferences(name, value)
        replaceReferences("${name}Inverse", "inverse($value)")
        replaceReferences("${name}Transpose", "transpose($value)")
        replaceReferences("${name}InverseTranspose", "transpose(inverse($value))")
    }
    replaceReferences("gl_NormalMatrix", "_he_NormalMat()")
    replaceReferences("gl_Vertex", "_he_Vertex()")
    replaceReferences("gl_Normal", "_he_Normal()")
    replaceReferences("gl_MultiTexCoord0", if (hasMaterialWindow) "vec4(UV0, 0.0, 1.0)" else "_he_TexCoord0()")
}

private val compatibilityVertexInputs = """
    mat4 _he_ModelViewProjectionMat() {
        return gl_ProjectionMatrix * $INSTANCE_MODEL_VIEW();
    }
    vec4 _he_Vertex() {
        return vec4(Position, 1.0);
    }
    vec3 _he_Normal() {
        return Normal;
    }
    vec4 _he_TexCoord0() {
        return vec4(_he_InstanceUV(UV0), 0.0, 1.0);
    }
""".trimIndent()
