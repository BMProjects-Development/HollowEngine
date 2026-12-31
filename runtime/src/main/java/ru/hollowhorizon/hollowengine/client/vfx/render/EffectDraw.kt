package ru.hollowhorizon.hollowengine.client.vfx.render

import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderMaterials
import ru.hollowhorizon.hollowengine.common.models.*

internal val MaterialSpec.texture get() =
    (textures[MaterialSpec.ALBEDO] as? TextureSource.Asset)?.location?.takeIf(String::isNotBlank) ?: Mesh.WHITE_TEXTURE
internal val MaterialSpec.blend get() = state.blend ?: ShaderMaterials.read(graph)?.state?.blend ?: MaterialBlend.BLEND

private val NO_NAMES = emptyArray<String>()
private val NO_VALUES = FloatArray(0)

internal fun MaterialSpec.effectUniforms(): VfxUniformValues =
    VfxUniformValues(graph, NO_NAMES, NO_VALUES, emptyList(), this)
