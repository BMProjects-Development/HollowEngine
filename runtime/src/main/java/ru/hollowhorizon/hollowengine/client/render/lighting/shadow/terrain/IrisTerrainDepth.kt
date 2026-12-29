package ru.hollowhorizon.hollowengine.client.render.lighting.shadow.terrain

import it.unimi.dsi.fastutil.ints.IntSet
import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap
import net.irisshaders.iris.Iris
import net.irisshaders.iris.gl.blending.AlphaTest
import net.irisshaders.iris.gl.program.ProgramUniforms
import net.irisshaders.iris.gl.state.FogMode
import net.irisshaders.iris.gl.uniform.UniformType
import net.irisshaders.iris.pipeline.IrisRenderingPipeline
import net.irisshaders.iris.pipeline.transform.PatchShaderType
import net.irisshaders.iris.pipeline.transform.TransformPatcher
import net.irisshaders.iris.shaderpack.loading.ProgramId
import net.irisshaders.iris.shaderpack.materialmap.WorldRenderingSettings
import net.irisshaders.iris.shaderpack.programs.ProgramSet
import net.irisshaders.iris.uniforms.CommonUniforms
import net.irisshaders.iris.uniforms.custom.CustomUniforms
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.SectionPos
import net.minecraft.world.level.block.state.BlockState
import org.lwjgl.opengl.GL33.*
import ru.hollowhorizon.hollowengine.LOGGER
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.ShadowFace
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.*
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslStage
import ru.hollowhorizon.hollowengine.fabric.internal.IrisHelper
import java.util.IdentityHashMap
import java.util.function.Predicate

/** A pack-specific depth variant shares the pipeline's expression inputs, never its framebuffers. */
internal class IrisTerrainDepth private constructor(
    val program: TerrainDepthProgram,
    private val custom: CustomUniforms,
    private val materials: IntSet?,
) {
    private val light = program.location("he_LightFromEye")
    private val animatedSections = Long2BooleanOpenHashMap()
    private val timed = glGetUniformLocation(program.id, "frameTimeCounter") >= 0 ||
            glGetUniformLocation(program.id, "worldTime") >= 0
    private val waves = Predicate<BlockState> { state ->
        val ids = WorldRenderingSettings.INSTANCE.blockStateIds
        materials == null || ids == null || materials.contains(ids.getInt(state))
    }
    private val uniforms: ProgramUniforms

    init {
        val holder = ProgramUniforms.builder(TERRAIN_SHADOW, program.id)
        holder.externallyManagedUniform("he_DepthMatrix", UniformType.MAT4)
        holder.externallyManagedUniform("he_LightFromEye", UniformType.VEC3)
        holder.externallyManagedUniform("he_Cutout", UniformType.INT)
        holder.externallyManagedUniform("u_RegionOffset", UniformType.VEC3)
        holder.externallyManagedUniform("u_TexCoordShrink", UniformType.VEC2)
        CommonUniforms.addDynamicUniforms(holder, FogMode.PER_VERTEX)
        custom.assignTo(holder)
        custom.mapholderToPass(holder, this)
        uniforms = holder.buildUniforms()
    }

    fun apply(face: ShadowFace) {
        try {
            uniforms.update()
            custom.push(this)
        } finally {
            ProgramUniforms.clearActiveUniforms()
        }
        val eye = Minecraft.getInstance().gameRenderer.mainCamera.position
        val fromEye = face.origin.subtract(eye)
        glUniform3f(light, fromEye.x.toFloat(), fromEye.y.toFloat(), fromEye.z.toFloat())
    }

    fun animated(level: ClientLevel, key: Long): Boolean {
        if (!timed) return false
        if (materials == null) return true
        if (animatedSections.containsKey(key)) return animatedSections.get(key)
        val chunk = level.chunkSource.getChunk(SectionPos.x(key), SectionPos.z(key), false) ?: return false
        val index = level.getSectionIndexFromSectionY(SectionPos.y(key))
        val section = chunk.getSection(index)
        if (section.hasOnlyAir() || !section.maybeHas(waves)) return false
        var moving = false
        section.states.count { state, count -> if (!moving && count > 0) moving = waves.test(state) }
        animatedSections.put(key, moving)
        return moving
    }

    companion object {
        private val variants = IdentityHashMap<Any, IrisTerrainDepth>()
        private val vertex = StageKey(TERRAIN_SHADOW, ShaderStage.VERTEX)

        fun current(): IrisTerrainDepth? = variants[IrisHelper.currentPipeline()]

        fun invalidate(section: Long) {
            for (variant in variants.values) variant.animatedSections.remove(section)
        }

        fun clearSections() {
            for (variant in variants.values) variant.animatedSections.clear()
        }

        fun release(owner: Any) {
            variants.remove(owner)?.program?.close()
        }

        fun install(pipeline: IrisRenderingPipeline, set: ProgramSet) {
            if (!SodiumTerrainSupport.available) return
            val host = set.get(ProgramId.Shadow).orElse(null) ?: return
            if (host.geometrySource.isPresent || host.tessControlSource.isPresent || host.tessEvalSource.isPresent) return
            val original = host.vertexSource.orElse(null) ?: return
            val sources = ShaderSources(mapOf(vertex to original))
            val plan = ShaderPatches.plan(ShaderBackend.IRIS, sources, Iris.getCurrentPackName())
            if (terrainShadowPatch !in plan.accepted) return
            try {
                val patched = plan.changes.getValue(vertex)
                val materials = GlslStage.parse(patched).waveMaterials()
                val transformed = TransformPatcher.patchSodium(
                    TERRAIN_SHADOW, patched, null, null, null,
                    shaderSource("lighting/shadow/terrain.fsh"), AlphaTest.ALWAYS, set.packDirectives.textureMap,
                )
                val attributes = SodiumDepth.attributes + mapOf("mc_Entity" to 11, "mc_midTexCoord" to 12)
                val program = TerrainDepthProgram.build(transformed.getValue(PatchShaderType.VERTEX), attributes)
                try {
                    variants[pipeline] = IrisTerrainDepth(program, pipeline.customUniforms, materials)
                    LOGGER.debug("Activated terrain shadow deformation for {} (material filter: {})", Iris.getCurrentPackName(), materials)
                } catch (failure: Throwable) {
                    program.close()
                    throw failure
                }
            } catch (failure: Exception) {
                LOGGER.warn("Could not link terrain shadow deformation for {}", Iris.getCurrentPackName(), failure)
            }
        }
    }
}
