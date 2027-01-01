package ru.hollowhorizon.hollowengine.client.render.volumetric

import com.mojang.blaze3d.pipeline.RenderTarget
import net.minecraft.client.Minecraft
import org.joml.Vector3f
import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GL33.*
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.render.SceneTextureCopy
import ru.hollowhorizon.hollowengine.client.render.WorldViews
import ru.hollowhorizon.hollowengine.client.render.lighting.SceneLightFrame
import ru.hollowhorizon.hollowengine.client.render.volumetric.geometry.VolumeMeshFields
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderMaterials
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxDrawList
import ru.hollowhorizon.hollowengine.common.config.HollowEngineConfig
import ru.hollowhorizon.hollowengine.common.config.VolumeQuality
import ru.hollowhorizon.hollowengine.fabric.internal.rendering.IrisShaderPatches

data class VolumeStatistics(
    val groups: Int = 0, val parts: Int = 0, val x: Int = 0, val y: Int = 0, val z: Int = 0,
    val bytes: Long = 0, val submitNanos: Long = 0, val compute: Boolean = false, val baked: Int = 0,
) {
    companion object {
        val current get() = WorldViews.primary.lightBuffers.volumes.statistics
        /** Render-thread diagnostic for comparing integration on OpenGL 3.3 and 4.3. */
        var forceRasterIntegration = false
        var baking = true
        var worldLight = true

        /** Render-thread controls for comparing jitter and depth distribution at a fixed quality. */
        var temporal = true
        var depthBias = FroxelGrid.DEFAULT_DEPTH_BIAS
            set(value) {
                require(value.isFinite() && value > 0f)
                field = value
            }
    }
}

/** Per-camera, including nested viewports. No geometry or material instances survive a frame. */
internal class VolumeRenderer : AutoCloseable {
    private val sources = VolumeSources()
    private val groups = linkedMapOf<Any, MutableList<VolumePart>>()
    private val targets = VolumeTargets()
    private val depth = FroxelDepth()
    private val history = VolumeHistory()
    private val baking = VolumeBaking()
    private val direction = Vector3f()
    private val scratch = SceneTextureCopy()
    private var compositeError: String? = null
    private var frameId = -1L
    private var lastError: String? = null
    private var published = 0
    val texture get() = if (frameId == TickHandler.renderFrame) published else 0
    var grid: FroxelGrid? = null
        private set
    var statistics = VolumeStatistics()
        private set

    fun begin() {
        resetGrid()
        groups.clear()
        sources.begin()
        if (statistics.groups != 0) statistics = VolumeStatistics()
    }

    fun enqueue(key: Any, part: VolumePart) {
        groups.getOrPut(key) { arrayListOf() }.add(part)
    }

    fun render(frame: SceneLightFrame, list: VfxDrawList, target: RenderTarget, time: Float, packComposite: Boolean = false) {
        val quality = HollowEngineConfig.volumeQuality
        val wantsMedia = quality != VolumeQuality.OFF && target.width > 0 && target.height > 0
        if (list.ribbons.isNotEmpty()) collectRibbons(list, wantsMedia, time)
        if (!wantsMedia || (groups.isEmpty() && frame.lights.none { it.volumeSource != null })) {
            groups.clear()
            sources.clear()
            return
        }
        if (!GL.getCapabilities().OpenGL33) {
            if (lastError == null) {
                lastError = "Volume rendering requires OpenGL 3.3"
                HollowEngine.LOGGER.warn(lastError)
            }
            groups.clear()
            sources.clear()
            return
        }
        val start = System.nanoTime()
        try {
            frame.buffers.prepare(frame, glGetInteger(GL_MAX_TEXTURE_BUFFER_SIZE))
            sources.lights(frame, this)
            val limit = glGetInteger(GL_MAX_3D_TEXTURE_SIZE)
            val far = Minecraft.getInstance().gameRenderer.depthFar
            val layout = FroxelGrid(frame.projection, target.width, target.height, quality, limit, far, VolumeStatistics.depthBias)
            val bounds = project(layout) ?: return
            val temporal = history.takeIf { VolumeStatistics.temporal && !frame.studio }
            temporal?.prepare(frame, layout, packComposite)
            val ambient = ambient(frame)
            val sky = frame.sky
            if (sky == null) direction.set(-0.45f, 0.85f, 0.25f)
            else {
                direction.set(sky.sunX, sky.sunY, 0f)
                if (sky.sunY < 0f) direction.negate()
                direction.y += 0.35f
            }
            frame.viewMatrix.transformDirection(direction).normalize()
            val source = if (packComposite) IrisShaderPatches.volumeDepth(target) else target.depthTextureId
            volumePass {
                baking.prepare(groups.values, quality, direction)
                val limits = depth.reduce(layout, source)
                targets.begin(layout)
                for (group in groups.values) {
                    val crop = if (group.size == 1) null else {
                        var area = group.first().bounds
                        for (i in 1 until group.size) area = area.union(group[i].bounds)
                        targets.beginUnion(layout, area)
                        area
                    }
                    for (part in group) draw(frame, layout, part, ambient, crop, limits)
                    if (crop != null) targets.endUnion(layout, crop)
                }
                temporal?.resolve(targets, bounds, limits)
                published = targets.integrate(layout, VolumeStatistics.forceRasterIntegration, limits, temporal)
                grid = layout
                frameId = TickHandler.renderFrame
            }
            statistics = VolumeStatistics(groups.size, groups.values.sumOf { it.size }, layout.x, layout.y, layout.layers,
                targets.bytes + depth.bytes + history.bytes + baking.bytes + VolumeWorldLight.bytes,
                System.nanoTime() - start, targets.usedCompute, baking.count)
            lastError = null
        } catch (failure: Exception) {
            if (failure.message != lastError) HollowEngine.LOGGER.error("Could not render participating media", failure)
            lastError = failure.message
            resetGrid()
        } finally {
            VolumeMeshFields.endFrame()
            groups.clear()
            sources.begin()
        }
    }

    private fun project(grid: FroxelGrid): FroxelBounds? {
        for (group in groups.values) group.removeIf { !it.project(grid) }
        groups.values.removeIf { it.isEmpty() }
        if (!grid.valid || groups.isEmpty()) return null
        grid.finish()
        return grid.occupied()
    }

    private fun resetGrid() {
        published = 0
        grid = null
        frameId = -1L
    }

    private fun collectRibbons(list: VfxDrawList, enabled: Boolean, time: Float) {
        list.ribbons.removeIf { draw ->
            val graph = ShaderMaterials.read(draw.material.graph)
            if (graph?.hasVolume != true) return@removeIf false
            if (enabled) {
                try {
                    sources.ribbon(list.modelView, draw, this, time)
                } catch (failure: Exception) {
                    ShaderMaterials.warn(draw.material.graph, failure.message ?: "Cannot prepare volume ribbon")
                }
            }
            !graph.hasSurface
        }
    }

    private fun ambient(frame: SceneLightFrame): Vector3f {
        if (frame.studio) return Vector3f(0.65f)
        val sky = frame.sky ?: return Vector3f(0.018f)
        val c = sky.color
        return Vector3f(c.x.toFloat(), c.y.toFloat(), c.z.toFloat())
            .mul(0.58f * sky.visibility).add(0.038f, 0.044f, 0.058f)
    }

    private fun draw(
        frame: SceneLightFrame, layout: FroxelGrid, part: VolumePart, ambient: Vector3f, crop: FroxelBounds?, limits: Int,
    ) {
        val program = VolumePrograms.material(part) ?: return
        val field = if (part.field == null) null else {
            val source = part.field
            val row = Vector3f()
            val localReach = (0..2).maxOf { part.inverse.getRow(it, row).length() }
            VolumeMeshFields.prepare(source.primitive, source.pose, source.part, source.slot,
                part.shell * localReach, part.shell == 0f, layout.quality.fieldSize,
                source.displacement, part.matrix, source.uvWindow) ?: return
        }
        program.draw(frame, layout, part, field, ambient, direction, crop, limits)
    }

    /** Sample the main attachments directly. The snapshot for later surface passes stays intact. */
    fun composite(target: RenderTarget) {
        if (texture == 0 || target.depthTextureId <= 0 || target.colorTextureId <= 0) return
        try {
            volumePass {
                if (scratch.postColor(target) == 0) return@volumePass
                scratch.bindPostColor()
                val w = target.width
                val h = target.height
                glViewport(0, 0, w, h)
                VolumeComposite.compose(this, target)
                glBindFramebuffer(GL_READ_FRAMEBUFFER, glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING))
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER, target.frameBufferId)
                glBlitFramebuffer(0, 0, w, h, 0, 0, w, h, GL_COLOR_BUFFER_BIT, GL_NEAREST)
            }
            compositeError = null
        } catch (failure: Exception) {
            if (compositeError != failure.message) HollowEngine.LOGGER.error("Could not composite volumes", failure)
            compositeError = failure.message
        }
    }

    override fun close() {
        begin()
        sources.clear()
        targets.close()
        history.close()
        baking.close()
        depth.close()
        scratch.close()
    }
}
