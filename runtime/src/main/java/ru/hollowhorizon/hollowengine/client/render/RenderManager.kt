package ru.hollowhorizon.hollowengine.client.render

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.LevelRenderer
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.entity.LivingEntityRenderer
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB
import org.joml.Matrix4d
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
import ru.hollowhorizon.hollowengine.client.sounds.sounds
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.WorldCameraPreviewRenderer
import ru.hollowhorizon.hollowengine.client.vfx.vfx
import ru.hollowhorizon.hollowengine.common.attachments.binding.NodeRuntimeState
import ru.hollowhorizon.hollowengine.common.attachments.binding.sceneRoots
import ru.hollowhorizon.hollowengine.common.attachments.components.AnimationsComponent
import ru.hollowhorizon.hollowengine.common.attachments.components.MaterialsComponent
import ru.hollowhorizon.hollowengine.common.colliders.hostPosition
import ru.hollowhorizon.hollowengine.common.colliders.hostRotation
import ru.hollowhorizon.hollowengine.common.colliders.hostScale
import ru.hollowhorizon.hollowengine.common.colliders.resolveNodeWorldTransform
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjects
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderEntityEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderLevelStageEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderPlayerEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderStage
import ru.hollowhorizon.hollowengine.common.models.ModelRig
import ru.hollowhorizon.hollowengine.common.models.StandardPlayerAnimatorPreset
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
    private val componentPlacement = Matrix4d()
    private val componentRotation = Quaternionf()
    private val modelOrigin = MutableVec3f()
    private val frustumCullingDisabledHosts = Collections.newSetFromMap(IdentityHashMap<Entity, Boolean>())
    private val collectedWorldContexts = Collections.newSetFromMap(IdentityHashMap<ClientSceneContext, Boolean>())
    private val entityFrame = RenderFrame(isPreview = false)

    internal fun wasCollectedInWorldPass(context: ClientSceneContext): Boolean = context in collectedWorldContexts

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

    @SubscribeEvent(10)
    fun onDrawWorldObjectComponents(event: RenderLevelStageEvent) {
        when (event.stage) {
            RenderStage.AFTER_SKY -> WorldObjectComponents.update(event)
            RenderStage.AFTER_WEATHER -> WorldObjectComponents.collect(event)
            else -> Unit
        }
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
     * Advances legacy entity model animations once a frame, before anything is drawn with them, and updates
     * culling bounds and legacy entity sound/VFX systems.
     */
    @SubscribeEvent(10)
    fun onPrepareModelFrames(event: RenderLevelStageEvent) {
        if (event.stage != RenderStage.AFTER_SKY) return

        modelCullingBounds.clear()
        frustumCullingDisabledHosts.clear()
        collectedWorldContexts.clear()
        val level = Minecraft.getInstance().level ?: return
        val partialTick = event.partialTick
        val frustum = event.frustum
        val updateAudio = !isShadowPass && !WorldCameraPreviewRenderer.isRendering

        NodeRuntimeState.service(level).forEachModelNodeRecord { record, node ->
            val host = record.hostEntity ?: return@forEachModelNodeRecord
            val mount = EntityModelMounts.resolveMount(host, node) ?: return@forEachModelNodeRecord
            val clientContext = mount.sceneRoot.scene.context as? ClientSceneContext
            if (clientContext != null && clientContext.hostEntity == null) clientContext.hostEntity = host

            val driverEntry = EntityModelMounts.driverFor(host, node)
            val sceneAnimator = mount.sceneRoot.parent?.modelAnimatorComponent()
            val driver =
                if (sceneAnimator != null && node.animations == null) sceneAnimator.driverFor(mount) else driverEntry.driver
            syncModelConfig(mount, driverEntry, sceneAnimator, node.animations, node.materials, node.model.rig)

            val worldTransform = resolveNodeWorldTransform(host, partialTick)
            val carriesVfx = clientContext?.vfx?.hasDraws == true
            val culled = !carriesVfx

            val lastBounds = if (culled && driver.hasPose) mount.calculateBounds() else null
            val lastWorldBounds = lastBounds?.let { buildNodeRenderBounds(it, worldTransform) }
            val hidden =
                frustum != null && lastWorldBounds != null && !frustum.isVisible(lastWorldBounds.inflate(POSE_MARGIN))
            if (!hidden && posesThisFrame(driver, host, culled)) {
                driver.update(mount, animationContext(host, partialTick, worldTransform))
            }

            if (node.owner == null && clientContext != null) {
                val sounds = if (updateAudio) clientContext.sounds else null
                val vfx = clientContext.vfx
                if (sounds?.hasActive == true || vfx?.hasDraws == true) {
                    val position = hostPosition(host, partialTick)
                    val rotation = hostRotation(host, partialTick)
                    val scale = hostScale(host, partialTick)
                    componentPlacement.translation(position.x, position.y, position.z)
                        .rotate(componentRotation.set(rotation.x, rotation.y, rotation.z, rotation.w))
                        .scale(scale.x.toDouble(), scale.y.toDouble(), scale.z.toDouble())
                    sounds?.updateSpatial(componentPlacement, host, node.nodeId.toString(), TickHandler.renderFrame)
                    vfx?.updateWorld(componentPlacement, event.camera.position, driver.effectAnimation)
                }
            }

            if (!culled) {
                frustumCullingDisabledHosts.add(host)
                return@forEachModelNodeRecord
            }

            val localBounds = mount.calculateBounds() ?: return@forEachModelNodeRecord
            val worldBounds = lastWorldBounds?.takeIf { localBounds == lastBounds } ?: buildNodeRenderBounds(
                localBounds,
                worldTransform
            )
            modelCullingBounds.merge(host, worldBounds) { current, added -> current.minmax(added) }
        }

        for (entity in WorldObjects.all(level)) {
            val root = entity.sceneObjectOrNull ?: continue
            if (root.isRemoved) continue
            root.ensureModelsReady()
            val context = root.scene.context as? ClientSceneContext
            if (context != null && context.hostEntity == null) context.hostEntity = entity
            if (context?.vfx?.hasDraws == true) {
                frustumCullingDisabledHosts.add(entity)
                continue
            }
            val localBounds = root.calculateBounds() ?: continue
            val worldBounds = buildNodeRenderBounds(localBounds, resolveNodeWorldTransform(entity, partialTick))
            modelCullingBounds.merge(entity, worldBounds) { current, added -> current.minmax(added) }
        }
    }

    private fun syncModelConfig(
        mount: ClientModelMount,
        driverEntry: EntityModelMounts.DriverEntry,
        sceneAnimator: ClientModelAnimator?,
        animations: AnimationsComponent?,
        materials: MaterialsComponent?,
        rig: ModelRig,
    ) {
        val fallback = HollowModelManager.animatorOf(mount.location)
        if (sceneAnimator != null && animations == null) {
            sceneAnimator.sync(mount, fallback)
        } else {
            driverEntry.driver.animator.configure(fallback, animations)
        }
        val activeDriver =
            if (sceneAnimator != null && animations == null) sceneAnimator.driverFor(mount) else driverEntry.driver
        activeDriver.syncOverlayRig(mount, rig)
        if (driverEntry.appliedMaterials != materials) {
            driverEntry.appliedMaterials = materials
            mount.applyMaterials(materials?.materials ?: emptyMap())
        }
    }

    /**
     * Whether [driver] of [host] is posed this frame or keeps the pose it has.
     */
    private fun posesThisFrame(driver: ModelPoseDriver, host: Entity, mayThin: Boolean): Boolean {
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

    @SubscribeEvent
    fun onRenderPlayerNodes(event: RenderPlayerEvent) {
        renderHostedNodes(event.player, event.partialTicks, event.poseStack, event.buffer, event.packedLight)
    }

    private fun renderHostedNodes(
        entity: Entity,
        partialTick: Float,
        poseStack: PoseStack,
        bufferSource: MultiBufferSource,
        packedLight: Int,
    ) {
        val level = Minecraft.getInstance().level ?: return
        val materialization = NodeRuntimeState.service(level)
        val allowInstancing = isWorldPass && shouldAllowInstancingInCurrentPass()
        val worldTransform = resolveNodeWorldTransform(entity, partialTick)

        val collectedContexts = IdentityHashMap<ClientSceneContext, Int>()

        materialization.forEachModelNodeOf(entity) { _, node ->
            val mount = EntityModelMounts.resolveMount(entity, node) ?: return@forEachModelNodeOf
            val context = mount.sceneRoot.scene.context as? ClientSceneContext ?: return@forEachModelNodeOf
            if (context.hostEntity == null) context.hostEntity = entity

            val driverEntry = EntityModelMounts.driverFor(entity, node)
            val sceneAnimator = mount.sceneRoot.parent?.modelAnimatorComponent()
            val driver =
                if (sceneAnimator != null && node.animations == null) sceneAnimator.driverFor(mount) else driverEntry.driver
            syncModelConfig(mount, driverEntry, sceneAnimator, node.animations, node.materials, node.model.rig)

            val thinned = isWorldPass && context.vfx?.hasDraws != true
            if (posesThisFrame(driver, entity, thinned)) {
                driver.update(mount, animationContext(entity, partialTick, worldTransform))
            }
        }

        val roots = entity.sceneRoots()
        for (root in roots) {
            root.ensureModelsReady()
            val context = root.scene.context as? ClientSceneContext ?: continue
            if (context.hostEntity == null) context.hostEntity = entity
            if (!context.hasDraws) continue

            val light = if (isWorldPass) {
                root.worldTransform.getTranslation(modelOrigin)
                worldTransform.matrixF.transform(modelOrigin, 1f, modelOrigin)
                lightAt(level, entity, modelOrigin, packedLight)
            } else packedLight
            collectedContexts.putIfAbsent(context, light)
        }

        val showSkeleton = DebugSkeletonRenderer.isEnabled && roots.isNotEmpty()
        if (collectedContexts.isEmpty() && !showSkeleton) return

        val hostRotation = hostRotation(entity, partialTick)
        val hostScale = hostScale(entity, partialTick)
        poseStack.pushPose()
        if (isWorldPass) {
            val shift = hostRenderShift(entity, partialTick)
            poseStack.translate(shift.x, shift.y, shift.z)
        }
        poseStack.mulPose(Quaternionf(hostRotation.x, hostRotation.y, hostRotation.z, hostRotation.w))
        poseStack.scale(hostScale.x, hostScale.y, hostScale.z)

        if (collectedContexts.isNotEmpty()) {
            val overlay = (entity as? LivingEntity)?.let { LivingEntityRenderer.getOverlayCoords(it, 0f) }
                ?: OverlayTexture.NO_OVERLAY
            val opacity = WorldCameraPreviewRenderer.entityOpacity(entity, partialTick)
            val sceneToView = poseStack.last().pose()

            entityFrame.clear()
            try {
                for ((context, light) in collectedContexts) {
                    context.collect(entityFrame, sceneToView, light)
                }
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
                    if (!WorldCameraPreviewRenderer.isRendering) {
                        collectedWorldContexts.addAll(collectedContexts.keys)
                    }
                } else if (!isWorldPass) {
                    entityFrame.execute(view) { it.order > RenderPasses.OPAQUE.order }
                }
            } finally {
                entityFrame.clear()
            }
        }

        if (showSkeleton) {
            for (root in roots) DebugSkeletonRenderer.render(root, poseStack, bufferSource)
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
