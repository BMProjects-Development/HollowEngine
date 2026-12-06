package ru.hollowhorizon.hollowengine.client.render

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.LevelRenderer
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.culling.Frustum
import net.minecraft.client.renderer.entity.LivingEntityRenderer
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB
import org.joml.Matrix4f
import org.joml.Quaternionf
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.fillAnimationVariables
import ru.hollowhorizon.hollowengine.client.models.internal.manager.AnimatorAssets
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.InstanceBatchManager
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.MODEL_RENDER_PARAMS_KEY
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.ModelRenderParams
import ru.hollowhorizon.hollowengine.client.scene.*
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.WorldCameraPreviewRenderer
import ru.hollowhorizon.hollowengine.client.vfx.vfxEffects
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.colliders.hostRotation
import ru.hollowhorizon.hollowengine.common.colliders.resolveNodeWorldTransform
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderEntityEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderLevelStageEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderStage
import ru.hollowhorizon.hollowengine.common.models.StandardPlayerAnimatorPreset
import ru.hollowhorizon.hollowengine.common.scene.SceneConstraintSolver
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.calculateBounds
import ru.hollowhorizon.hollowengine.common.utils.math.MutableVec3f
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.fabric.internal.IrisHelper
import java.util.*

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

    private var frameNanos = 0L
    private var frameNanosOf = Long.MIN_VALUE

    private val modelCullingBounds = IdentityHashMap<Entity, AABB>()
    private val modelOrigin = MutableVec3f()
    private val frustumCullingDisabledHosts = Collections.newSetFromMap(IdentityHashMap<Entity, Boolean>())
    private val entityFrame = RenderFrame(isPreview = false)

    fun onInitialize() {
        HollowModelManager.initialize()
        AnimatorAssets.register(StandardPlayerAnimatorPreset.ID.rl, StandardPlayerAnimatorPreset.create())
    }

    /** Whether the stages of the level are running: from the sky to the end of the level. */
    private var isLevelStage = false

    /**
     * Whether entities are being drawn into the level now, rather than into an interface. Iris draws its shadows
     * before the sky, outside the level stages, so its shadow pass counts here on its own.
     */
    val isWorldPass: Boolean get() = isLevelStage || isShadowPass

    /**
     * Whether a shader pack draws the level from its light now. Models drawn then are not where the camera sees
     * them, so nothing should remember their placement for the frame.
     */
    val isShadowPass: Boolean get() = IrisHelper.isShadowRendering()

    @SubscribeEvent
    fun onTrackWorldPass(event: RenderLevelStageEvent) {
        isLevelStage = event.stage != RenderStage.AFTER_LEVEL
    }

    @SubscribeEvent
    fun onRenderInstanced(event: RenderLevelStageEvent) {
        when (event.stage) {
            RenderStage.AFTER_ENTITIES, RenderStage.AFTER_LEVEL -> {
                InstanceBatchManager.flush()
                InstanceBatchManager.clear()
            }

            else -> Unit
        }
    }

    /**
     * Advances unowned model default animators once a frame, before anything is drawn with them, and updates
     * culling bounds for every active scene hierarchy.
     */
    @SubscribeEvent(10)
    fun onPrepareModelFrames(event: RenderLevelStageEvent) {
        if (event.stage != RenderStage.AFTER_SKY) return

        modelCullingBounds.clear()
        frustumCullingDisabledHosts.clear()
        val level = Minecraft.getInstance().level ?: return
        val partialTick = event.partialTick
        val frustum = event.frustum

        AttachmentRegistry.forEachSceneRoot(level) { entity, root ->
            root.ensureModelsReady()
            val context = root.scene.context as? ClientSceneContext
            if (context != null && context.hostEntity == null) context.hostEntity = entity
            val worldTransform = resolveNodeWorldTransform(entity, partialTick)
            val carriesVfx = root.scene.vfxEffects?.hasDraws == true
            poseSceneMounts(entity, root, partialTick, worldTransform, frustum, culled = !carriesVfx)

            val localBounds = root.calculateBounds()
            if (carriesVfx || (root.scene.hasDraws && localBounds == null)) {
                frustumCullingDisabledHosts.add(entity)
                return@forEachSceneRoot
            }
            if (localBounds == null) return@forEachSceneRoot
            val worldBounds = buildNodeRenderBounds(localBounds, worldTransform)
            modelCullingBounds.merge(entity, worldBounds) { current, added -> current.minmax(added) }
        }
    }

    private fun poseSceneMounts(
        entity: Entity,
        root: SceneObject,
        partialTick: Float,
        worldTransform: TrsTransformF,
        frustum: Frustum?,
        culled: Boolean,
    ) {
        val frame = TickHandler.renderFrame
        val mounts = root.activeModelMounts()
        val animators = root.scene.sceneAnimators?.active?.toList().orEmpty()
        val seenDrivers = Collections.newSetFromMap(IdentityHashMap<ScenePoseDriver, Boolean>())
        val candidates = ArrayList<PoseCandidate>(mounts.size + animators.size)
        var hasAnyPoseDrivers = false

        for (mount in mounts) {
            mount.syncBindings()
            val driver = mount.poseDriver
            val animator = mount.activeAnimator()
            if (animator != null) {
                animator.preparePipeline(mount)
            } else {
                driver.animator.configure(HollowModelManager.animatorOf(mount.location))
            }
            hasAnyPoseDrivers = true
            if (!seenDrivers.add(driver) || driver.posedFrame == frame) continue

            val lastBounds = if (frustum != null && culled && driver.hasPose) mount.calculateBounds() else null
            val lastWorldBounds = lastBounds?.let { buildNodeRenderBounds(it, worldTransform) }
            val hidden =
                frustum != null && lastWorldBounds != null && !frustum.isVisible(lastWorldBounds.inflate(POSE_MARGIN))
            val wantsPose = !hidden && posesThisFrame(driver, entity, culled)
            candidates += PoseCandidate(mount.sceneRoot, driver, mount, wantsPose)
        }

        for (animator in animators) {
            val target = animator.preparePipeline() ?: continue
            val driver = target.poseDriver()
            hasAnyPoseDrivers = true
            if (!seenDrivers.add(driver) || driver.posedFrame == frame) continue
            val wantsPose = posesThisFrame(driver, entity, culled)
            candidates += PoseCandidate(target, driver, mount = null, wantsPose = wantsPose)
        }

        val hasConstraints = SceneConstraintSolver.needsEvaluation(root)
        if (!hasAnyPoseDrivers) {
            if (hasConstraints) {
                ScenePosePhaser.poseScene(root, emptyList(), frame)
            }
            return
        }

        if (candidates.none { it.wantsPose }) return

        val selected = if (hasConstraints) candidates else candidates.filter { it.wantsPose }
        val requests = selected.map { candidate ->
            ScenePoseRequest(
                root = candidate.root,
                driver = candidate.driver,
                context = animationContext(entity, partialTick, worldTransform),
                mount = candidate.mount,
            )
        }
        ScenePosePhaser.poseScene(root, requests, frame, evaluatePlainSceneWhenEmpty = false)
    }

    private data class PoseCandidate(
        val root: SceneObject,
        val driver: ScenePoseDriver,
        val mount: ClientModelMount?,
        val wantsPose: Boolean,
    )

    /**
     * Whether [driver] of [host] is posed this frame or keeps the pose it has.
     */
    private fun posesThisFrame(driver: ScenePoseDriver, host: Entity, mayThin: Boolean): Boolean {
        if (!mayThin || !driver.hasPose) return true
        val camera = Minecraft.getInstance().gameRenderer.mainCamera.position
        val distanceSqr = host.distanceToSqr(camera)
        val interval = when {
            distanceSqr < EVERY_FRAME_DISTANCE * EVERY_FRAME_DISTANCE -> return true
            distanceSqr < FAST_DISTANCE * FAST_DISTANCE -> FAST_POSE_NANOS
            distanceSqr < SLOW_DISTANCE * SLOW_DISTANCE -> SLOW_POSE_NANOS
            else -> FAR_POSE_NANOS
        }
        val period = (currentFrameNanos() + host.id * POSE_PHASE_NANOS) / interval
        if (period == driver.posePeriod) return false
        driver.posePeriod = period
        return true
    }

    private fun currentFrameNanos(): Long {
        if (frameNanosOf != TickHandler.renderFrame) {
            frameNanosOf = TickHandler.renderFrame
            frameNanos = System.nanoTime()
        }
        return frameNanos
    }

    private fun animationContext(host: Entity, partialTick: Float, worldTransform: TrsTransformF) =
        AnimatorEvaluationContext().also {
            fillAnimationVariables(it, host, partialTick)
            it.modelToWorld = worldTransform
        }

    fun extendCullingBounds(entity: Entity, vanillaBounds: AABB): AABB =
        modelCullingBounds[entity]?.let(vanillaBounds::minmax) ?: vanillaBounds

    fun isFrustumCullingDisabled(entity: Entity): Boolean = entity in frustumCullingDisabledHosts

    @SubscribeEvent
    fun onRenderEntityNodes(event: RenderEntityEvent.Pre) {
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
        val root = entity.sceneObjectOrNull ?: return
        root.ensureModelsReady()
        val allowInstancing = isWorldPass && shouldAllowInstancingInCurrentPass()
        val worldTransform = resolveNodeWorldTransform(entity, partialTick)
        val context = root.scene.context as? ClientSceneContext
        if (context != null && context.hostEntity == null) context.hostEntity = entity

        val thinned = isWorldPass && root.scene.vfxEffects?.hasDraws != true
        poseSceneMounts(entity, root, partialTick, worldTransform, frustum = null, culled = thinned)

        val drawnScene = root.scene.takeIf { it.hasDraws }
        val showSkeleton = DebugSkeletonRenderer.isEnabled
        if (drawnScene == null && !showSkeleton) return

        val hostRotation = hostRotation(entity, partialTick)
        poseStack.pushPose()
        poseStack.mulPose(Quaternionf(hostRotation.x, hostRotation.y, hostRotation.z, hostRotation.w))

        if (drawnScene != null) {
            val light = if (isWorldPass) {
                root.worldTransform.getTranslation(modelOrigin)
                worldTransform.matrixF.transform(modelOrigin, 1f, modelOrigin)
                lightAt(level, entity, modelOrigin, packedLight)
            } else packedLight
            val overlay = (entity as? LivingEntity)?.let { LivingEntityRenderer.getOverlayCoords(it, 0f) }
                ?: OverlayTexture.NO_OVERLAY
            val opacity = WorldCameraPreviewRenderer.entityOpacity(entity, partialTick)
            val sceneToView = poseStack.last().pose()

            entityFrame.clear()
            try {
                drawnScene.collectDraws(entityFrame, sceneToView, light)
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
                    entityFrame.transferPendingTo(RenderFrames.world)
                } else if (!isWorldPass) {
                    entityFrame.execute(view) { it.order > RenderPasses.OPAQUE.order }
                }
            } finally {
                entityFrame.clear()
            }
        }

        if (showSkeleton) {
            DebugSkeletonRenderer.render(root, poseStack, bufferSource)
        }
        poseStack.popPose()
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
