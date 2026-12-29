package ru.hollowhorizon.hollowengine.client.render.lighting.patches

import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.*

/** Compose decoded material channels once, before both local and native lighting. Preserve host coverage. */
internal fun GlslStage.projectDecals(program: String, receiver: String) {
    val main = function("main")
    when {
        main.calls("DoLighting").isNotEmpty() -> complementary(main, receiver, program)
        main.calls("GetLighting").isNotEmpty() -> bsl(main, receiver, program)
    }
}

private fun bsl(main: GlslFunction, receiver: String, program: String) {
    val light = main.call("GetLighting")
    if (!light.arguments.first().isMember("albedo", "rgb")) return
    val before = light.blockStatements.takeWhile { !it.contains(light) }
    val raw = before.singleOrNull { "rawAlbedo" in it.declarations }?.initializer("rawAlbedo")
    val fields = light.visibleLocals()
    val material = buildString {
        appendLine("HeDecals he_Layers = he_Decals($receiver);")
        appendLine("albedo.rgb = he_DecalBase(he_Layers, albedo.rgb);")
        if ("smoothness" in fields && "metalness" in fields) {
            appendLine("vec2 he_Pbr = he_DecalSurface(he_Layers, vec2(1.0 - smoothness, metalness));")
            appendLine("smoothness = 1.0 - he_Pbr.x;")
            appendLine("metalness = he_Pbr.y;")
            if ("f0" in fields) appendLine("f0 = mix(f0, 0.04, he_Layers.surface.w);")
        }
    }
    (raw ?: light).before(material)
    val emission = "albedo.rgb += he_Layers.emission;"
    if (program == "gbuffers_water" && main.calls("Fog").size == 1) {
        main.call("Fog").before(emission)
    } else {
        val attenuation = main.assignmentValues("albedo", "rgb").singleOrNull {
            it.references("fresnel3").isNotEmpty() && it.references("metalness").isNotEmpty()
        }
        (attenuation ?: light).after(emission)
    }
}

private fun GlslStage.complementary(main: GlslFunction, receiver: String, program: String) {
    val light = main.call("DoLighting")
    val signature = function("DoLighting").parameterNames
    require(light.arguments.first().referenceName == "color")
    val hasMaterial = listOf("smoothnessG", "highlightMult").all {
        light.arguments.getOrNull(signature.indexOf(it))?.referenceName == it
    }
    val water = program == "gbuffers_water"
    val fields = light.visibleLocals()
    light.before(buildString {
        appendLine("HeDecals he_Layers = he_Decals($receiver);")
        appendLine("color.rgb = he_DecalEncoded(he_Layers, color.rgb);")
        if (hasMaterial) {
            appendLine("""
                if (he_Layers.surface.z > 0.0) {
                    float he_Smooth = (1.0 - he_Layers.surface.x / he_Layers.surface.z);
                    float he_SmoothSquared = he_Smooth * he_Smooth;
                    smoothnessG = mix(smoothnessG, he_SmoothSquared, he_Layers.surface.z);
                    highlightMult = mix(highlightMult, 1.0 + 2.5 * he_Smooth, he_Layers.surface.z);
            """.trimIndent())
            if (!water && "smoothnessD" in fields) {
                appendLine("smoothnessD = mix(smoothnessD, he_SmoothSquared, he_Layers.surface.z);")
            }
            appendLine("}")
            if (!water && "materialMask" in fields) {
                val masks = functions("GetCustomMaterials").singleOrNull()?.assignmentValues("materialMask")
                    ?.count { it.references("specularMap").isNotEmpty() } ?: 0
                val entity = program.startsWith("gbuffers_entities")
                val encoded = when (masks) {
                    2 -> "he_Metal >= 0.5 ? 240.0 : 0.04 * 214.0"
                    1 -> "he_Metal * 240.0"
                    else -> if (entity) "he_Metal >= 0.5 ? 101.0 : 254.0" else "step(0.5, he_Metal)"
                }
                appendLine("""
                    if (he_Layers.surface.w >= 0.5) {
                        float he_Metal = he_Layers.surface.y / he_Layers.surface.w;
                        materialMask = ($encoded) / 255.0;
                    }
                """.trimIndent())
            }
        }
    })
    val emission = "color.rgb = he_DecalEmission(color.rgb, he_Layers.emission);"
    if (water && main.calls("DoFog").size == 1) {
        main.call("DoFog").before(emission)
    } else {
        val recolor = light.blockStatements.dropWhile { !it.contains(light) }.getOrNull(1)?.addend("color", "rgb")
        (recolor?.takeIf { it.referenceName == "maRecolor" } ?: light).after(emission)
    }
}
