package ru.hollowhorizon.hollowengine.client.render.lighting.shadow.terrain

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.RenderType
import net.minecraft.client.renderer.chunk.RenderRegionCache
import net.minecraft.core.BlockPos
import net.minecraft.core.SectionPos
import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GL33.*
import ru.hollowhorizon.hollowengine.bridge.client.WorldPreviewTargets
import ru.hollowhorizon.hollowengine.bridge.mixins.client.LevelRendererInvoker
import ru.hollowhorizon.hollowengine.bridge.mixins.client.ViewAreaInvoker
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.ShadowFace
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.shaderSource
import ru.hollowhorizon.hollowengine.common.utils.ModList
import ru.hollowhorizon.hollowengine.fabric.internal.IrisHelper

/** All meshes belong to the level renderer. Only the depth program and command scratch space are ours. */
internal object ShadowTerrain {
    private val sodium by lazy { ModList.isLoaded("sodium") }
    val supported get() = !sodium || SodiumTerrainSupport.available
    private var vanilla: TerrainDepthProgram? = null
    private val origin = BlockPos.MutableBlockPos()

    fun invalidate(section: Long) {
        if (IrisHelper.hasIris) IrisTerrainDepth.invalidate(section)
    }

    fun clearSections() {
        if (IrisHelper.hasIris) IrisTerrainDepth.clearSections()
    }

    /** Returns true for geometry whose silhouette can change without a section rebuild. */
    fun draw(level: ClientLevel, face: ShadowFace, sections: LongArray, count: Int): Boolean {
        if (count == 0) return false
        val active = glGetInteger(GL_ACTIVE_TEXTURE)
        glActiveTexture(GL_TEXTURE0)
        val texture = glGetInteger(GL_TEXTURE_BINDING_2D)
        val samplers = GL.getCapabilities().let { it.OpenGL33 || it.GL_ARB_sampler_objects }
        val sampler = if (samplers) glGetInteger(GL_SAMPLER_BINDING) else 0
        try {
            RenderSystem.disableCull()
            if (sampler != 0) glBindSampler(0, 0)
            return if (sodium) SodiumDepth.draw(level, face, sections, count)
            else drawVanilla(level, face, sections, count)
        } finally {
            if (sampler != 0) glBindSampler(0, sampler)
            glBindTexture(GL_TEXTURE_2D, texture)
            glActiveTexture(active)
        }
    }

    private fun drawVanilla(level: ClientLevel, face: ShadowFace, sections: LongArray, count: Int): Boolean {
        val renderer = Minecraft.getInstance().levelRenderer as LevelRendererInvoker
        val area = renderer.`hollowengine$getViewArea`() as? ViewAreaInvoker ?: return false
        val preview = WorldPreviewTargets.active()?.terrain()
        val dispatcher = renderer.`hollowengine$getSectionRenderDispatcher`()
        var cache: RenderRegionCache? = null
        val program = vanilla ?: TerrainDepthProgram.build(
            shaderSource("lighting/shadow/terrain.vsh"),
            DefaultVertexFormat.BLOCK.elementAttributeNames.withIndex().associate { it.value to it.index },
        ).also { vanilla = it }
        program.begin(face)
        for (i in 0 until count) {
            val key = sections[i]
            val x = SectionPos.x(key)
            val y = SectionPos.y(key)
            val z = SectionPos.z(key)
            origin.set(SectionPos.sectionToBlockCoord(x), SectionPos.sectionToBlockCoord(y), SectionPos.sectionToBlockCoord(z))
            val section = area.`hollowengine$getRenderSectionAt`(origin)?.takeIf { it.origin == origin }
                ?: preview?.requestSection(x, y, z) ?: continue
            if (section.isDirty && level.hasChunk(x, z) && section.hasAllNeighbors() &&
                level.lightEngine.lightOnInSection(SectionPos.of(x, y, z))) {
                val regions = cache ?: RenderRegionCache().also { cache = it }
                section.rebuildSectionAsync(dispatcher, regions)
                section.setNotDirty()
            }
            val compiled = section.getCompiled()
            if (compiled.hasNoRenderableLayers()) continue
            program.offset(face, origin.x, origin.y, origin.z)
            for (layer in RenderType.chunkBufferLayers()) {
                if (layer !== RenderType.solid() && layer !== RenderType.cutout() && layer !== RenderType.cutoutMipped()) continue
                if (compiled.isEmpty(layer)) continue
                val buffer = section.getBuffer(layer)
                if (buffer.isInvalid) continue
                program.cutout(layer !== RenderType.solid())
                buffer.bind()
                buffer.draw()
            }
        }
        return false
    }

    fun release() {
        vanilla?.close()
        vanilla = null
        if (sodium && supported) SodiumDepth.release()
    }
}
