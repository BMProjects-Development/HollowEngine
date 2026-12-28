package ru.hollowhorizon.hollowengine.client.render.shaderpatch

/** BSL and Complementary read the same linear scene before encoding different bloom atlases. */
internal const val BLOOM_SOURCE = "composite4"

internal val packBloom = shaderPatch("hollowengine:scene_bloom", ShaderBackend.IRIS) {
    matches(hasStage(BLOOM_SOURCE, ShaderStage.FRAGMENT) && hasStage("composite5", ShaderStage.FRAGMENT))
    val source = stage(BLOOM_SOURCE, ShaderStage.FRAGMENT)
    matches(source.functions("BloomTile").isNotEmpty())
    val tile = source.function("BloomTile", listOf("float", "vec2", "vec2"))
    val combine = stage("composite5", ShaderStage.FRAGMENT)
    val decode = combine.function("GetBloomTile", listOf("float", "vec2", "vec2"))
    val bsl = combine.functions("Bloom").isNotEmpty()
    val mix = if (bsl) combine.function("Bloom", listOf("vec3", "vec2"))
        else combine.function("DoBloom", listOf("vec3", "vec2", "float", "float"))
    matches(source.function("main").calls("BloomTile").isNotEmpty())
    matches(combine.function("main").calls(mix.name).size == 1)
    require(source.hasDeclaration("sampler2D", "colortex0"))
    require((tile.calls("texture2D") + tile.calls("texture")).single()
        .arguments.first().referenceName == "colortex0")
    require((decode.calls("texture2D") + decode.calls("texture")).single()
        .arguments.first().referenceName == if (bsl) "colortex1" else "colortex3")
    require(mix.calls("GetBloomTile").isNotEmpty())
    require(combine.function("main").references("colortex0").isNotEmpty())
}
