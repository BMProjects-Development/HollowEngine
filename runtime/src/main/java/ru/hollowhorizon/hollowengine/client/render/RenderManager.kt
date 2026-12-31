package ru.hollowhorizon.hollowengine.client.render

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.LevelRenderer
import net.minecraft.client.renderer.LightTexture
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.culling.Frustum
import net.minecraft.client.renderer.entity.LivingEntityRenderer
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.joml.Matrix4fc
import ru.hollowhorizon.hollowengine.client.vfx.VfxScenes
import org.joml.Quaternionf
import org.joml.Vector3d
import ru.hollowhorizon.hollowengine.client.decals.hasDecalSources
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.fillAnimationVariables
import ru.hollowhorizon.hollowengine.client.models.internal.manager.AnimatorAssets
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.InstanceBatchManager
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.MODEL_RENDER_PARAMS_KEY
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.ModelRenderParams
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.MeshExtent
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.meshExtent
import ru.hollowhorizon.hollowengine.client.render.lighting.SceneLightCollector
import ru.hollowhorizon.hollowengine.client.render.lighting.SceneLights
import ru.hollowhorizon.hollowengine.client.render.lighting.SkyLight
import ru.hollowhorizon.hollowengine.client.render.lighting.hasLightSources
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.LocalShadows
import ru.hollowhorizon.hollowengine.client.scene.ClientModelPoseModel
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.scene.ensureModelsReady
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.WorldCameraPreviewRenderer
import ru.hollowhorizon.hollowengine.client.vfx.vfxEffects
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.config.HollowEngineConfig
import ru.hollowhorizon.hollowengine.common.config.VolumeQuality
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneOrNull
import ru.hollowhorizon.hollowengine.common.colliders.hostRotation
import ru.hollowhorizon.hollowengine.common.colliders.resolveNodeWorldTransform
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderEntityEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderLevelStageEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderStage
import ru.hollowhorizon.hollowengine.common.models.StandardPlayerAnimatorPreset
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneConstraintSolver
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.SceneWorldSpace
import ru.hollowhorizon.hollowengine.common.scene.calculateBounds
import ru.hollowhorizon.hollowengine.common.scene.pose.NodePoseDriver
import ru.hollowhorizon.hollowengine.common.scene.pose.ScenePoseEngine
import ru.hollowhorizon.hollowengine.common.scene.pose.ScenePoseModel
import ru.hollowhorizon.hollowengine.common.scene.pose.evaluatePoses
import ru.hollowhorizon.hollowengine.common.ui.scene.UiMarker
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSurface
import ru.hollowhorizon.hollowengine.common.utils.math.MutableVec3f
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.fabric.internal.IrisHelper
import java.util.*

private val Scene.hasSurfaceEffects get() = hasLightSources || hasDecalSources
private val Scene.cameraMeshExtent get() = meshExtent(includeVolumes = HollowEngineConfig.volumeQuality != VolumeQuality.OFF)

@ClientOnly
object RenderManager {
    /** How far a pose may reach past the bounds of the last one, while a model out of view keeps it. */
    private const val POSE_MARGIN = 1.0

    /** Nearer than this a model is posed every frame; farther, at most as often as the rates below allow. */
    private const val EVERY_FRAME_DISTANCE = 8.0
    private const val FAST_DISTANCE = 32.0
    private const val SLOW_DISTANCE = 64.0
    private const val FAST_POSE_NANOS = 1_000_000_000L / 60
    private const val SLOW_POSE_NANOS = 1_000_000_000L / 30
    private const val FAR_POSE_NANOS = 1_000_000_000L / 15

    /** Shifts when each entity's model is posed, so the models of a crowd do not all pose in the same frame. */
    private const val POSE_PHASE_NANOS = 7_368_787L

    private val modelCullingBounds = IdentityHashMap<Entity, AABB>()
    private val modelOrigin = MutableVec3f()
    private val frustumCullingDisabledHosts = Collections.newSetFromMap(IdentityHashMap<Entity, Boolean>())
    private val volumeHosts = Collections.newSetFromMap(IdentityHashMap<Entity, Boolean>())

    fun onInitialize() {
        HollowModelManager.initialize()
        AnimatorAssets.register(StandardPlayerAnimatorPreset.ID.rl, StandardPlayerAnimatorPreset.create())
    }

    /**
     * Whether entities are being drawn into the level now, rather than into an interface. Iris draws its shadows
     * before the sky, outside the level stages, so its shadow pass counts here on its own.
     */
    val isWorldPass: Boolean get() = WorldViews.current.inLevel || isShadowPass

    /**
     * Whether a shader pack draws the level from its light now. Models drawn then are not where the camera sees
     * them, so nothing should remember their placement for the frame.
     */
    val isShadowPass: Boolean get() = LocalShadows.rendering || IrisHelper.isShadowRendering()

    @SubscribeEvent(priority = -1)
    fun onTrackWorldPass(event: RenderLevelStageEvent) {
        WorldViews.current.inLevel = event.stage != RenderStage.AFTER_LEVEL
    }

    @SubscribeEvent
    fun onRenderInstanced(event: RenderLevelStageEvent) {
        when (event.stage) {
            RenderStage.AFTER_ENTITIES, RenderStage.AFTER_LEVEL -> {
                val view = WorldViews.current
                try {
                    if (event.stage == RenderStage.AFTER_ENTITIES && !isShadowPass) {
                        view.reflections.prepare(view, RenderSystem.getProjectionMatrix())
                    }
                    InstanceBatchManager.flush()
                } finally {
                    view.reflections.invalidate()
                    InstanceBatchManager.clear()
                }
            }

            else -> Unit
        }
    }

    private class PreparedEntityScene(
        val entity: Entity,
        val root: SceneObject,
        val worldTransform: TrsTransformF,
        val unbounded: Boolean,
        val culled: Boolean,
    )

    /**
     * Advances all active entity scene animators, cross-scene constraints (`ChildOf`), and post-constraint IK
     * in one coordinated 4-phase pass per frame before anything is drawn, then updates culling bounds.
     */
    @SubscribeEvent(10)
    fun onPrepareModelFrames(event: RenderLevelStageEvent) {
        if (event.stage != RenderStage.AFTER_SKY || isShadowPass) return
        WorldViews.current.inLevel = true
        prepareWorldCamera(event.partialTick, event.frustum, event.camera.position, event.viewMatrix, event.projectionMatrix)
    }

    internal fun prepareWorldCamera(
        partialTick: Float, frustum: Frustum?, eye: Vec3, viewMatrix: Matrix4fc, projection: Matrix4fc,
    ) {
        val view = WorldViews.current
        val sources = SceneLightCollector(
            Vector3d(eye.x, eye.y, eye.z), viewMatrix, projection, view.lightBuffers.pool, HollowEngineConfig.localShadowQuality,
        )
        if (view.visibility.showsEntities) prepareModelFrames(partialTick, frustum, sources)
        val scenes = view.prepareScenes()
        view.cameraScenes = scenes
        for ((scene, space) in scenes) {
            if (scene.hasSurfaceEffects) sources.collect(scene, space)
        }
        VfxScenes.current()?.forEachPlayback { playback ->
            val scene = playback.scene
            if (view.visibility.shows(playback.entity) && !scene.isClosed && scene.hasSurfaceEffects) {
                val point = playback.position
                sources.collect(scene, SceneWorldSpace(Vector3d(point.x, point.y, point.z)))
            }
        }
        val sky = if (view.visibility.world) Minecraft.getInstance().level?.let { SkyLight.capture(it, eye, partialTick) } else null
        SceneLights.publish(sources, sky)
    }

    /**
     * Runs the coordinated multi-scene pose evaluation across every active entity scene in the current client level.
     */
    fun prepareModelFrames(partialTick: Float, frustum: Frustum?) = prepareModelFrames(partialTick, frustum, null)

    private fun prepareModelFrames(partialTick: Float, frustum: Frustum?, sources: SceneLightCollector?) {
        modelCullingBounds.clear()
        frustumCullingDisabledHosts.clear()
        volumeHosts.clear()
        val level = Minecraft.getInstance().level ?: return
        val prepared = ArrayList<PreparedEntityScene>()
        val byScene = IdentityHashMap<Scene, PreparedEntityScene>()

        AttachmentRegistry.forEachSceneRoot(level) { entity, root ->
            root.ensureModelsReady()
            val context = root.scene.context as? ClientSceneContext
            if (context != null && context.hostEntity == null) context.hostEntity = entity
            val worldTransform = resolveNodeWorldTransform(entity, partialTick)
            val extent = root.scene.cameraMeshExtent
            val unbounded = root.scene.vfxEffects?.hasDraws == true || extent == MeshExtent.DISPLACED
            val volume = extent == MeshExtent.VOLUME
            if (volume) volumeHosts.add(entity)
            val hasConstraints = SceneConstraintSolver.hasActiveConstraints(root.scene)
            val hasUi = root.scene.activeBindings(UiSurface::class).isNotEmpty() ||
                root.scene.activeBindings(UiMarker::class).isNotEmpty()
            val entry = PreparedEntityScene(
                entity = entity,
                root = root,
                worldTransform = worldTransform,
                unbounded = unbounded,
                culled = !unbounded && !volume && !hasConstraints && !hasUi && !root.scene.hasSurfaceEffects,
            )
            prepared += entry
            byScene[root.scene] = entry
        }

        if (prepared.isEmpty()) return

        ScenePoseEngine.evaluateAll(
            scenes = byScene.keys,
            frame = TickHandler.renderFrame,
            shouldPose = { scene, _, driver, model ->
                val entry = byScene[scene] ?: return@evaluateAll true
                shouldPoseMount(entry.entity, driver, model, entry.worldTransform, frustum, entry.culled)
            },
            makeContext = { scene, _ ->
                val entry = byScene[scene]
                if (entry != null) animationContext(entry.entity, partialTick, entry.worldTransform)
                else AnimatorEvaluationContext()
            },
        )

        if (sources != null) {
            val visibility = WorldViews.current.visibility
            val timer = Minecraft.getInstance().timer
            for ((scene, entry) in byScene) {
                if (!scene.hasSurfaceEffects || !visibility.shows(entry.entity)) continue
                val host = entry.entity
                val tick = if (host.tickCount == 0) 1f
                    else timer.getGameTimeDeltaPartialTick(!level.tickRateManager().isEntityFrozen(host))
                sources.collect(scene, SceneWorldSpace.ofEntity(host, tick))
            }
        }

        for (entry in prepared) {
            if (entry.unbounded) {
                frustumCullingDisabledHosts.add(entry.entity)
                continue
            }
            if (!entry.root.scene.hasDraws) continue
            val localBounds = entry.root.calculateBounds()
            if (localBounds == null) {
                frustumCullingDisabledHosts.add(entry.entity)
                continue
            }
            val worldBounds = buildNodeRenderBounds(localBounds, entry.worldTransform)
            modelCullingBounds.merge(entry.entity, worldBounds) { current, added -> current.minmax(added) }
        }
    }

    private fun poseSceneMounts(
        entity: Entity,
        scene: Scene,
        partialTick: Float,
        worldTransform: TrsTransformF,
        frustum: Frustum?,
        culled: Boolean,
    ) {
        val frame = TickHandler.renderFrame
        scene.evaluatePoses(
            frame = frame,
            shouldPose = { _, driver, model ->
                shouldPoseMount(entity, driver, model, worldTransform, frustum, culled)
            },
        ) {
            animationContext(entity, partialTick, worldTransform)
        }
    }

    private fun shouldPoseMount(
        entity: Entity,
        driver: NodePoseDriver,
        model: ScenePoseModel?,
        worldTransform: TrsTransformF,
        frustum: Frustum?,
        culled: Boolean,
    ): Boolean {
        val mount = (model as? ClientModelPoseModel)?.mount
        val hidden = if (mount != null && frustum != null && culled && driver.hasPose) {
            val lastWorldBounds = mount.calculateBounds()?.let { buildNodeRenderBounds(it, worldTransform) }
            lastWorldBounds != null && !frustum.isVisible(lastWorldBounds.inflate(POSE_MARGIN))
        } else {
            false
        }
        return !hidden && posesThisFrame(driver, entity, culled)
    }

    /**
     * Whether [driver] of [host] is posed this frame or keeps the pose it has.
     */
    private fun posesThisFrame(driver: NodePoseDriver, host: Entity, mayThin: Boolean): Boolean {
        if (!mayThin || !driver.hasPose) return true
        val camera = Minecraft.getInstance().gameRenderer.mainCamera.position
        val distanceSqr = host.distanceToSqr(camera)
        val interval = when {
            distanceSqr < EVERY_FRAME_DISTANCE * EVERY_FRAME_DISTANCE -> return true
            distanceSqr < FAST_DISTANCE * FAST_DISTANCE -> FAST_POSE_NANOS
            distanceSqr < SLOW_DISTANCE * SLOW_DISTANCE -> SLOW_POSE_NANOS
            else -> FAR_POSE_NANOS
        }
        val period = (TickHandler.frameNanos + host.id * POSE_PHASE_NANOS) / interval
        if (period == driver.posePeriod) return false
        driver.posePeriod = period
        return true
    }

    private fun animationContext(host: Entity, partialTick: Float, worldTransform: TrsTransformF) =
        AnimatorEvaluationContext().also {
            fillAnimationVariables(it, host, partialTick)
            it.modelToWorld = worldTransform
        }

    fun extendCullingBounds(entity: Entity, vanillaBounds: AABB): AABB =
        modelCullingBounds[entity]?.let(vanillaBounds::minmax) ?: vanillaBounds

    internal fun shadowBounds(entity: Entity): AABB? =
        if (entity in frustumCullingDisabledHosts) null else modelCullingBounds[entity]?.inflate(POSE_MARGIN)

    internal fun poseShadowScene(entity: Entity, scene: Scene, tick: Float) {
        poseSceneMounts(entity, scene, tick, resolveNodeWorldTransform(entity, tick), frustum = null, culled = true)
    }

    fun isFrustumCullingDisabled(entity: Entity): Boolean = entity in frustumCullingDisabledHosts || entity in volumeHosts

    fun hasExtendedCullingBounds(entity: Entity): Boolean {
        val extended = modelCullingBounds[entity] ?: return false
        val vanilla = entity.boundingBoxForCulling
        return extended.minX < vanilla.minX || extended.minY < vanilla.minY || extended.minZ < vanilla.minZ || extended.maxX > vanilla.maxX || extended.maxY > vanilla.maxY || extended.maxZ > vanilla.maxZ
    }

    @SubscribeEvent
    fun onRenderEntityNodes(event: RenderEntityEvent.Pre) {
        if (LocalShadows.rendering) return
        renderHostedNodes(event.entity, event.partialTicks, event.poseStack, event.buffer, event.packedLight)
    }

    private fun renderHostedNodes(
        entity: Entity,
        partialTick: Float,
        poseStack: PoseStack,
        bufferSource: MultiBufferSource,
        packedLight: Int,
    ) {
        val level = Minecraft.getInstance().level ?: return
        val scene = entity.sceneOrNull ?: return
        val model = entity.sceneObjectOrNull
        for (root in scene.children) root.ensureModelsReady()
        val allowInstancing = isWorldPass && shouldAllowInstancingInCurrentPass()
        val worldTransform = resolveNodeWorldTransform(entity, partialTick)
        val context = scene.context as? ClientSceneContext
        if (context != null && context.hostEntity == null) context.hostEntity = entity

        val thinned = isWorldPass && scene.vfxEffects?.hasDraws != true && !scene.hasSurfaceEffects &&
                scene.cameraMeshExtent == MeshExtent.BOUNDED
        poseSceneMounts(entity, scene, partialTick, worldTransform, frustum = null, culled = thinned)

        val drawnScene = scene.takeIf { it.hasDraws }
        val showSkeleton = DebugSkeletonRenderer.isEnabled
        if (drawnScene == null && !showSkeleton) return

        val hostRotation = hostRotation(entity, partialTick)
        poseStack.pushPose()
        poseStack.mulPose(Quaternionf(hostRotation.x, hostRotation.y, hostRotation.z, hostRotation.w))

        if (drawnScene != null) {
            val light = if (isWorldPass && model != null) {
                model.worldTransform.getTranslation(modelOrigin)
                worldTransform.matrixF.transform(modelOrigin, 1f, modelOrigin)
                lightAt(level, entity, modelOrigin, packedLight)
            } else packedLight
            val overlay = (entity as? LivingEntity)?.let { LivingEntityRenderer.getOverlayCoords(it, 0f) }
                ?: OverlayTexture.NO_OVERLAY
            val opacity = WorldCameraPreviewRenderer.entityOpacity(entity, partialTick)
            val sceneToView = poseStack.last().pose()

            submitScene(drawnScene, sceneToView, light, overlay, opacity, allowInstancing)
        }

        if (showSkeleton) {
            for (root in scene.children) DebugSkeletonRenderer.render(root, poseStack, bufferSource)
        }
        poseStack.popPose()
    }

    @SubscribeEvent(priority = 1)
    fun onWorldScenes(event: RenderLevelStageEvent) {
        if (event.stage != RenderStage.AFTER_ENTITIES || isShadowPass) return
        val eye = event.camera.position
        drawWorldScenes(event.poseStack, eye.x, eye.y, eye.z)
    }

    internal fun drawWorldScenes(stack: PoseStack, x: Double, y: Double, z: Double) {
        val view = WorldViews.current
        val level = Minecraft.getInstance().level ?: return
        val shadows = isShadowPass
        view.lightmap.clear()
        VfxScenes.current()?.forEachPlayback { playback ->
            if (!view.visibility.shows(playback.entity) || playback.scene.isClosed) return@forEachPlayback
            val point = playback.position
            val matrix = Matrix4f(stack.last().pose()).translate(
                (point.x - x).toFloat(), (point.y - y).toFloat(), (point.z - z).toFloat())
            val sample: ((SceneObject) -> Int)? = if (shadows) null else { node ->
                val world = node.worldTransform
                playback.runtime.environment.lightAt(point.x + world.m03, point.y + world.m13, point.z + world.m23)
            }
            submitScene(playback.scene, matrix, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, 1f, true, sample)
        }
        for ((scene, space) in view.cameraScenes ?: view.prepareScenes()) {
            if (scene.isClosed || !scene.hasDraws) continue
            val matrix = space.relativeTo(stack.last().pose(), x, y, z)
            val sample: ((SceneObject) -> Int)? = if (shadows) null else { node ->
                view.lightmap.lightAt(level, space, node)
            }
            submitScene(scene, matrix, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, 1f, true, sample)
        }
    }

    private fun submitScene(
        drawnScene: Scene, sceneToView: Matrix4f, light: Int, overlay: Int, opacity: Float, allowInstancing: Boolean,
        sample: ((SceneObject) -> Int)? = null,
    ) {
        val entityFrame = if (isWorldPass) WorldViews.current.entityFrame else WorldViews.current.localFrame
        entityFrame.clear()
        try {
            drawnScene.collectDraws(entityFrame, sceneToView, light, sample)
            val view = RenderView(
                modelView = Matrix4f(RenderSystem.getModelViewMatrix()),
                projection = Matrix4f(RenderSystem.getProjectionMatrix()),
                isPreview = !isWorldPass,
                isShadow = isShadowPass,
            ).with(
                MODEL_RENDER_PARAMS_KEY,
                ModelRenderParams(
                    overlay = overlay,
                    opacity = opacity,
                    wireframe = false,
                    allowInstancing = allowInstancing,
                ),
            )
            entityFrame.execute(view) { it == RenderPasses.OPAQUE }
            if (isWorldPass && !isShadowPass) {
                entityFrame.transferPendingTo(WorldViews.current.frame)
            } else if (!isWorldPass) {
                entityFrame.execute(view) { it.order > RenderPasses.OPAQUE.order }
            }
        } finally {
            entityFrame.clear()
        }
    }

    private fun lightAt(
        level: Level,
        entity: Entity,
        origin: Vec3f,
        packedLight: Int,
    ): Int {
        val position = BlockPos.containing(origin.x.toDouble(), origin.y.toDouble(), origin.z.toDouble())
        if (position == entity.blockPosition()) return packedLight
        if (!level.getBlockState(position).isAir) {
            val above = position.above()
            return if (!level.getBlockState(above).isAir) packedLight
            else LevelRenderer.getLightColor(level, above)
        }
        return LevelRenderer.getLightColor(level, position)
    }

    private fun shouldAllowInstancingInCurrentPass(): Boolean = true
}
