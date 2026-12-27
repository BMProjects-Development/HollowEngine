package ru.hollowhorizon.hollowengine.client.render.shaderpatch.pbr

import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.*

/**
 * A model draws a texture with its own wrap mode. BSL packs atlas coordinates in a pair of
 * varyings using the four corners of a block sprite. That reconstruction is invalid on UV islands.
 */
internal fun patchBslCoordinates(vertex: GlslStage, fragment: GlslStage) {
    val profile = listOf("vTexCoord", "vTexCoordAM")
    require(profile.all { vertex.hasDeclaration("vec4", it) && fragment.hasDeclaration("vec4", it) })
    require(vertex.hasDeclaration("vec4", "mc_midTexCoord"))

    val geometry = vertex.function("main")
    val midpoint = geometry.localInitializers("midCoord").unique("sprite midpoint")
    require(midpoint.references("mc_midTexCoord").size == 1 && midpoint.statement.declarations == listOf("midCoord"))
    midpoint.statement.remove()
    geometry.removeSpriteMapping("vTexCoordAM" to "pq", "vTexCoordAM" to "st", "vTexCoord" to "xy")
    vertex.removeInterface("mc_midTexCoord", "vTexCoord", "vTexCoordAM")
    val main = fragment.function("main")
    val uv = main.localInitializers("newCoord").unique("albedo coordinates")
    require(uv.references("vTexCoord").size == 1 && uv.references("vTexCoordAM").size == 2)
    uv.replace("texCoord")

    if (main.calls("GetParallaxCoord").isNotEmpty() || fragment.functions("GetParallaxCoord").isNotEmpty()) {
        val trace = fragment.function("GetParallaxCoord", listOf("vec2", "float", "float"))
        require(trace.parameterNames.first() == "texCoord")
        val initial = trace.localInitializers("coord").unique("initial trace UV")
        require(initial.isMember("vTexCoord", "st"))
        initial.replace("texCoord")
        trace.unwrapModelUv()
        fragment.unwrapNormalSampler()
        if (main.calls("GetParallaxCoord").isNotEmpty()) main.requireGradient("texture", "newCoord")
    }
    if (main.calls("GetParallaxShadow").isNotEmpty() || fragment.functions("GetParallaxShadow").isNotEmpty()) {
        val shadow = fragment.function("GetParallaxShadow", listOf("float", "float", "vec2", "vec3", "mat3"))
        require(shadow.parameterNames[2] == "coord")
        val local = shadow.localInitializers("newvTexCoord").unique("shadow trace UV")
        require(local.references("coord").size == 1 && local.references("vTexCoordAM").size == 2)
        local.replace("coord")
        shadow.unwrapShadowSample("ptexCoord", "newvTexCoord")
        shadow.unwrapShadowSample("parallaxCoord", "newvTexCoord")
    }
    fragment.removeInterface("vTexCoord", "vTexCoordAM")
}

internal fun patchComplementaryCoordinates(vertex: GlslStage, fragment: GlslStage) {
    val decoder = fragment.function("GetCustomMaterials")
    if (decoder.calls("GetParallaxCoord").isEmpty()) return
    require(decoder.call("GetParallaxCoord", 5).arguments[2].referenceName == "texCoordM")
    val geometry = vertex.function("main")
    val midpoint = geometry.assignmentValues("midCoord").unique("sprite midpoint")
    require(midpoint.references("mc_midTexCoord").size == 1)
    midpoint.removeAssignment()
    geometry.removeSpriteMapping(
        "signMidCoordPos" to null, "absMidCoordPos" to null, "vTexCoordAM" to "zw", "vTexCoordAM" to "xy",
    )
    val varyings = arrayOf("signMidCoordPos", "absMidCoordPos", "midCoord", "vTexCoordAM")
    vertex.removeInterface("mc_midTexCoord", *varyings)

    val local = fragment.globalInitializer("vTexCoord")
    require(local.references("signMidCoordPos").size == 1)
    local.replace("texCoord")
    val start = decoder.assignmentValues("texCoordM").unique("initial parallax UV")
    require(start.references("vTexCoord").size == 1 && start.references("vTexCoordAM").size == 2)
    start.replace("texCoord")
    decoder.requireGradient("tex", "texCoordM")
    decoder.requireGradient("normals", "texCoordM")
    fragment.unwrapNormalSampler()
    val trace = fragment.function("GetParallaxCoord", listOf("float", "float", "vec2", "float", "vec3"))
    val wrap = trace.call("fract", 1)
    require(wrap.references("vTexCoord").size == 1 && wrap.references("interval").size == 1)
    wrap.replace(wrap.arguments.single().source)
    val result = trace.assignmentValues("newCoord").unique("parallax result")
    require(result.references("localCoord").size == 1 && result.references("vTexCoordAM").size == 2)
    result.replace("localCoord")
    val shadow = fragment.function("GetParallaxShadow", listOf("float", "float", "float", "vec2", "vec3", "mat3"))
    shadow.unwrapShadowSample("parallaxCoord", "coord")
    fragment.function("GetParallaxSlopeNormal", listOf("vec2", "float", "vec3")).modelTexelSize()
    fragment.removeInterface(*varyings)
}

private fun GlslFunction.removeSpriteMapping(vararg mappings: Pair<String, String?>) {
    val delta = localInitializers("texMinMidCoord").unique("sprite half extent")
    require(delta.references("midCoord").size == 1 && delta.references("texCoord").size == 1)
    require(delta.statement.declarations == listOf("texMinMidCoord"))
    delta.statement.remove()
    for ((variable, component) in mappings) {
        val value = assignmentValues(variable, component).unique("sprite mapping $variable")
        require(value.references("texMinMidCoord").size == 1)
        value.removeAssignment()
    }
}

private fun GlslStage.unwrapNormalSampler() {
    val read = function("ReadNormal", listOf("vec2"))
    read.unwrapModelUv()
    read.requireGradient("normals", "coord")
}

private fun GlslFunction.modelTexelSize() {
    val uv = localInitializers("atlasCoord").unique("slope normal lookup")
    require(uv.references("vTexCoordAM").size == 2 && uv.call("fract", 1).arguments.single().referenceName == "texCoord")
    uv.replace("texCoord")
    val size = localInitializers("tileSize").unique("slope normal dimensions")
    require(size.references("vTexCoordAM").size == 1 && size.references("atlasSize").size == 1)
    localInitializers("atlasPixelSize").unique("slope texel size")
        .before("vec2 he_ModelSize = vec2(textureSize(normals, 0));")
    for (usage in references("atlasSize")) {
        if ("tileSize" !in usage.statement.declarations) usage.replace("he_ModelSize")
    }
    size.replace("he_ModelSize")
}

private fun GlslFunction.unwrapShadowSample(sample: String, coord: String) {
    val wrap = calls("fract").filter { it.statement.declarations == listOf(sample) }.unique("shadow lookup $sample")
    val mapping = wrap.statement.initializer(sample)
    require(wrap.references(coord).size == 1 && mapping.references("vTexCoordAM").size == 2)
    mapping.replace(wrap.arguments.single().source)
    requireGradient("normals", sample)
}

private fun GlslFunction.unwrapModelUv() {
    val wrap = assignmentValues("coord").unique("sprite wrap in $name")
    require(wrap.references("vTexCoordAM").size == 2)
    val local = wrap.call("fract", 1).arguments.single()
    require(local.referenceName == "coord" || local.isMember("coord", "st"))
    wrap.removeAssignment()
}

private fun GlslFunction.requireGradient(sampler: String, uv: String) {
    calls().filter {
        it.name in setOf("texture2DGradARB", "textureGrad") &&
            it.arguments.map { arg -> arg.referenceName } == listOf(sampler, uv, "dcdx", "dcdy")
    }.unique("gradient lookup of $sampler at $uv in $name")
}
