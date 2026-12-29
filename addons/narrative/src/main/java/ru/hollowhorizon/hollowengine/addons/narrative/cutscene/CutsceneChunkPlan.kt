package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import ru.hollowhorizon.hollowengine.common.animation.AnimationBlend
import ru.hollowhorizon.hollowengine.common.animation.AnimationTransition
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.common.animation.SceneAnimationBinding
import java.util.UUID
import net.minecraft.world.level.ChunkPos
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AuthoredAnimationClip
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.network.MAX_CHUNK_CAMERAS
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.pose.SceneAnimationSample
import ru.hollowhorizon.hollowengine.common.textures.TextureConsumer
import ru.hollowhorizon.hollowengine.common.ui.scene.*

/** Evaluates only authored data. No entity attachments, behaviors, scripts or VFX run on this scene. */
internal class CutsceneChunkPlan(
    asset: CutsceneAsset, basis: CutsceneBasis, private val loop: Boolean,
    actors: Map<UUID, SceneObject> = emptyMap(),
) : AutoCloseable {
    private var placement = basis
    private var space = basis.space
    private val scene = Scene(object : SceneContext by SceneContext.SERVER_DATA {
        override val mountsSources = true
        override fun worldSpace() = space
        override fun resolveExternalScene(ownerId: UUID) = actors[ownerId]
        override fun resolveExternalOwner(ownerId: UUID) = actors[ownerId]?.scene
    })
    private val root = scene.create("cutscene")
    private val clip: AuthoredAnimationClip
    internal val prepared: SceneAnimationBinding.Prepared
    private val consumers = mutableListOf<SceneObject>()
    private val cameras = mutableListOf<SceneObject>()
    var needsServerStage = false
        private set
    val hasCameras get() = cameras.isNotEmpty()
    var listeners = emptyList<Vec3>()
        private set
    private var sampledTime = Float.NaN
    private var sampledCenters = emptySet<ChunkPos>()

    init {
        try {
            asset.scene.applyTo(root)
            prepared = asset.prepare(root, actors)
            clip = AuthoredAnimationClip(asset.animation.previewTarget, prepared.stageAnimation)
            fun visit(node: SceneObject) {
                if (!needsServerStage) needsServerStage = node.components.values.any {
                    when (it) {
                        is ComponentConfig -> it.type.factory?.runsOn(LogicalSide.SERVER) == true
                        is UiAction -> it.server
                        is UiScriptPanel -> it.server
                        else -> false
                    }
                }
                if (node.spatialScope == null && node.componentOfType<SceneCamera>(includeDisabled = true) != null)
                    cameras += node
                if (node.components.values.any { it is TextureConsumer || it is UiImage || it is UiFilter || it is UiBackground }) consumers += node
                node.children.forEach(::visit)
            }
            visit(root)
        } catch (failure: Exception) {
            scene.close()
            throw failure
        }
    }

    private val transition = AnimationTransition()

    fun beginTransition(seconds: Float, clock: AnimationBlend?) {
        if (!hasCameras) return
        if (clock != null) SceneAnimationSample(root, clip, seconds, transition = transition).evaluate()
        transition.begin(clock)
        sampledTime = Float.NaN
    }

    private fun sample(seconds: Float, centers: MutableSet<ChunkPos>, current: Boolean) {
        SceneAnimationSample(root, clip, seconds, transition = if (current) transition else null).evaluate()
        for (node in consumers) {
            if (!node.isActive || !node.isVisible || !node.visibleOpacity()) continue
            for ((id, component) in node.components) {
                if (!node.componentEnabled(id)) continue
                for (link in textureOutputsOf(component)) {
                    if (link.target.node.isExternal) continue
                    val eye = node.resolveAddress(link.target.node) ?: continue
                    if (eye.spatialScope != null || !eye.isActive || !eye.isVisible) continue
                    val camera = eye.component(link.target.id) as? SceneCamera ?: continue
                    if (!eye.componentEnabled(link.target.id) || link.output !in camera.textureOutputs) continue
                    if (!camera.validClipRange || !camera.needsWorldChunks) continue
                    val point = eye.worldPosition()
                    if (!point.isFinite) continue
                    centers.add(ChunkPos(BlockPos.containing(point.x, point.y, point.z)))
                    if (centers.size == MAX_CHUNK_CAMERAS) return
                }
            }
        }
    }

    private fun SceneObject.visibleOpacity(): Boolean {
        var node: SceneObject? = this
        while (node != null) {
            val opacity = node.componentOfType<UiOpacity>()
            if (opacity != null && (ComponentFields.read(opacity, "opacity")?.firstOrNull() ?: 1f) <= 0f) return false
            node = node.parent
        }
        return true
    }

    /** Current shots take precedence over the next second of camera movement and cuts. */
    fun centers(seconds: Float, basis: CutsceneBasis = placement): Set<ChunkPos> {
        require(seconds in 0f..clip.duration)
        if (placement != basis) {
            placement = basis
            space = basis.space
            sampledTime = Float.NaN
        }
        if (sampledTime == seconds) return sampledCenters
        val result = linkedSetOf<ChunkPos>()
        sample(seconds, result, current = true)
        listeners = buildList {
            for (node in cameras) {
                if ((node.listenerVolume() ?: 0f) > 0f) {
                    val p = node.worldPosition()
                    if (p.isFinite) {
                        add(Vec3(p.x, p.y, p.z))
                        if (result.size < MAX_CHUNK_CAMERAS) result.add(ChunkPos(BlockPos.containing(p.x, p.y, p.z)))
                    }
                }
            }
        }
        if (result.size < MAX_CHUNK_CAMERAS && clip.duration > 0f) {
            val ahead = seconds + PRELOAD_SECONDS
            val next = if (loop) ahead % clip.duration else ahead.coerceAtMost(clip.duration)
            if (next != seconds) sample(next, result, current = false)
        }
        sampledTime = seconds
        sampledCenters = result
        return result
    }

    override fun close() = scene.close()

    private companion object {
        const val PRELOAD_SECONDS = 1f
    }
}
