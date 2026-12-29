package ru.hollowhorizon.hollowengine.client.render.lighting.shadow.terrain

import it.unimi.dsi.fastutil.ints.IntArrayList
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap
import net.caffeinemc.mods.sodium.client.gl.device.MultiDrawBatch
import net.caffeinemc.mods.sodium.client.gl.device.RenderDevice
import net.caffeinemc.mods.sodium.client.gl.shader.ShaderConstants
import net.caffeinemc.mods.sodium.client.gl.shader.ShaderParser
import net.caffeinemc.mods.sodium.client.model.quad.properties.ModelQuadFacing
import net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer
import net.caffeinemc.mods.sodium.client.render.chunk.data.SectionRenderDataUnsafe
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion
import net.caffeinemc.mods.sodium.client.render.chunk.shader.ChunkShaderBindingPoints
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses
import net.minecraft.client.multiplayer.ClientLevel
import ru.hollowhorizon.hollowengine.bridge.client.SodiumTerrain
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.ShadowFace
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.shaderSource
import ru.hollowhorizon.hollowengine.fabric.internal.IrisHelper

/** The region's VAO and index buffer are shared. Its player and sun draw lists are never used. */
internal object SodiumDepth {
    val attributes = mapOf(
        "a_Position" to ChunkShaderBindingPoints.ATTRIBUTE_POSITION,
        "a_Color" to ChunkShaderBindingPoints.ATTRIBUTE_COLOR,
        "a_TexCoord" to ChunkShaderBindingPoints.ATTRIBUTE_TEXTURE,
        "a_LightAndData" to ChunkShaderBindingPoints.ATTRIBUTE_LIGHT_MATERIAL_INDEX,
    )
    private val regions = Reference2IntOpenHashMap<RenderRegion>()
    private val indices = ArrayList<IntArrayList>()
    private var batch: MultiDrawBatch? = null
    private var standard: TerrainDepthProgram? = null

    private fun standard(): TerrainDepthProgram {
        standard?.let { return it }
        val constants = ShaderConstants.builder().apply { add("USE_VERTEX_COMPRESSION") }.build()
        val source = ShaderParser.parseShader(shaderSource("lighting/shadow/sodium.vsh"), constants)
        return TerrainDepthProgram.build(source.src(), attributes).also { standard = it }
    }

    fun draw(level: ClientLevel, face: ShadowFace, sections: LongArray, count: Int): Boolean {
        val renderer = SodiumWorldRenderer.instanceNullable() as? SodiumTerrain ?: return false
        val source = renderer.`hollowengine$sections`() ?: return false
        val commands = source.`hollowengine$commands`() ?: return false
        val draw = batch ?: MultiDrawBatch(RenderRegion.REGION_SIZE * ModelQuadFacing.COUNT).also { batch = it }
        val wave = if (IrisHelper.hasIris) IrisTerrainDepth.current() else null
        var animated = false
        try {
            for (i in 0 until count) {
                val section = source.`hollowengine$requestSection`(sections[i]) ?: continue
                if (!animated && wave != null) animated = wave.animated(level, sections[i])
                val region = section.region
                val index = regions.size
                val slot = regions.putIfAbsent(region, index + 1)
                if (slot == 0) {
                    if (index == indices.size) indices.add(IntArrayList())
                    indices[index].clear()
                }
                indices[if (slot == 0) index else slot - 1].add(section.sectionIndex)
            }
            if (regions.isEmpty()) return false
            val program = wave?.program ?: standard()
            program.begin(face, RenderDevice.INSTANCE.subTexelPrecisionBits)
            wave?.apply(face)
            RenderDevice.enterManagedCode()
            try {
                RenderDevice.INSTANCE.createCommandList().use { list ->
                    for (pass in DefaultTerrainRenderPasses.ALL) {
                        if (pass.isTranslucent) continue
                        program.cutout(pass.supportsFragmentDiscard())
                        val entries = regions.reference2IntEntrySet().fastIterator()
                        while (entries.hasNext()) {
                            val entry = entries.next()
                            val region = entry.key
                            val storage = region.getStorage(pass) ?: continue
                            val resources = region.resources ?: continue
                            val selection = indices[entry.intValue - 1]
                            draw.clear()
                            for (i in 0 until selection.size) {
                                val mesh = storage.getDataPointer(selection.getInt(i))
                                val mask = SectionRenderDataUnsafe.getSliceMask(mesh)
                                if (mask != 0) commands.`hollowengine$append`(draw, mesh, mask)
                            }
                            if (draw.isEmpty) continue
                            program.offset(face, region.originX, region.originY, region.originZ)
                            commands.`hollowengine$submit`(list, resources, draw)
                        }
                    }
                }
                return animated
            } finally {
                RenderDevice.exitManagedCode()
            }
        } finally {
            regions.clear()
        }
    }

    fun release() {
        batch?.delete()
        batch = null
        standard?.close()
        standard = null
    }
}
