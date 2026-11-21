package ru.hollowhorizon.hollowengine.client.scene

import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.models.internal.manager.RigAssets
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.RenderContext
import ru.hollowhorizon.hollowengine.client.models.internal.v2.ModelAttachment
import ru.hollowhorizon.hollowengine.client.models.internal.v2.ModelInstance
import ru.hollowhorizon.hollowengine.client.models.internal.v2.loadModelAttachment
import ru.hollowhorizon.hollowengine.common.attachments.binding.modelMountId
import ru.hollowhorizon.hollowengine.common.attachments.components.Model
import ru.hollowhorizon.hollowengine.common.models.ModelRig
import ru.hollowhorizon.hollowengine.common.scene.Bounded
import ru.hollowhorizon.hollowengine.common.scene.ComponentLifecycle
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.SceneSource
import ru.hollowhorizon.hollowengine.common.utils.math.BoundsBuilder
import java.util.UUID

/**
 * One-way client lifecycle owned by [ru.hollowhorizon.hollowengine.common.scene.SceneComponentStore] for a [Model]
 * component on a [SceneObject].
 *
 * Mounts the imported model branch under [owner] outside `Scene.mutate`, receives in-place rig updates through
 * [change], and unmounts cleanly on removal.
 */
internal class ClientModelMount(
    val owner: SceneObject,
    val id: UUID,
    private var spec: Model,
) : ComponentLifecycle, Bounded {
    private var mounted: ModelInstance? = null
    private var active = false
    private var removed = false

    val instance: ModelInstance?
        get() {
            if (!active || removed) return null
            return mounted?.takeUnless { it.attachment.sceneRoot.isRemoved }
        }

    val attachment: ModelAttachment? get() = instance?.attachment

    val hasEffects: Boolean get() = attachment?.carriesEffects == true

    override fun activate() {
        active = true
        if (mounted == null || mounted?.attachment?.sceneRoot?.isRemoved == true) {
            owner.scene.defer(::mountIfNeeded)
        }
    }

    override fun change(value: Any) {
        val next = value as? Model ?: return
        val modelChanged = spec.model != next.model
        spec = next
        if (!modelChanged) {
            updateRig(next.rig)
            return
        }
        val closing = mounted
        mounted = null
        if (closing != null) {
            if (owner.scene.isClosed) closeSafely(closing)
            else owner.scene.defer { closeSafely(closing) }
        }
        if (active && !removed) owner.scene.defer(::mountIfNeeded)
    }

    override fun suspend() {
        active = false
    }

    override fun remove() {
        active = false
        removed = true
        val closing = mounted ?: return
        mounted = null
        if (owner.scene.isClosed) closeSafely(closing)
        else owner.scene.defer { closeSafely(closing) }
    }

    override fun includeBounds(owner: SceneObject, builder: BoundsBuilder) {
        if (!active || !owner.modelVisible) return
        attachment?.calculateBounds()?.let(builder::merge)
    }

    fun pose(entity: LivingEntity?, carrier: Entity?) {
        val model = attachment ?: return
        model.entity = entity
        model.carrier = carrier
        model.beginPose()
        model.applyRigPose()
        model.endPose()
    }

    fun render(context: RenderContext) {
        if (!owner.modelVisible) return
        attachment?.pipeline?.render(context)
    }

    private fun updateRig(rig: ModelRig) {
        val attachment = mounted?.attachment?.takeUnless { it.sceneRoot.isRemoved } ?: return
        attachment.rig = RigAssets.of(attachment.location).overlay(rig)
    }

    private fun mountIfNeeded() {
        if (!active || removed || owner.isRemoved || owner.scene.isClosed) return
        val existing = mounted
        if (existing != null && !existing.attachment.sceneRoot.isRemoved) {
            updateRig(spec.rig)
            return
        }
        if (existing != null) {
            mounted = null
            closeSafely(existing)
        }
        if (owner.hasSourceCycle(SceneSource.Model(spec.model))) {
            HollowEngine.LOGGER.warn("Skipping recursive model '{}'", spec.model)
            return
        }
        val instanceKey = UUID.nameUUIDFromBytes("${owner.address}/$id".encodeToByteArray())
        val mount = owner.createModelMount(
            "geometry",
            modelMountId(instanceKey, spec.model),
            modelMountId(id, spec.model),
            asset = spec.model,
        )
        val attachment = loadModelAttachment(spec.model, root = mount, collectSceneSystems = false)
        attachment.instanceId = instanceKey.toString()
        attachment.rig = RigAssets.of(attachment.location).overlay(spec.rig)
        mounted = ModelInstance(attachment)
    }

    private fun closeSafely(target: ModelInstance) {
        runCatching(target::close).onFailure {
            HollowEngine.LOGGER.error("Failed to close model mount {}", id, it)
        }
    }
}

internal fun SceneObject.modelMountOf(id: UUID): ClientModelMount? =
    componentLifecycle(id) as? ClientModelMount

internal fun SceneObject.modelInstanceOf(id: UUID): ModelInstance? =
    modelMountOf(id)?.instance

internal fun SceneObject.modelAttachmentOf(id: UUID): ModelAttachment? =
    modelMountOf(id)?.attachment

/** Poses all top-level [Model] components in this branch; nested models follow through [poseChildModels]. */
internal fun SceneObject.poseModels(entity: LivingEntity? = null, carrier: Entity? = null) {
    forEachDirectModel { it.pose(entity, carrier) }
}

/** Poses direct child [Model] components mounted under this model root; each child recurses via its own `endPose`. */
internal fun SceneObject.poseChildModels(entity: LivingEntity? = null, carrier: Entity? = null) {
    forEachDirectModel { it.pose(entity, carrier) }
}

/** Renders all top-level [Model] components in this branch; nested models render through [renderChildModels]. */
internal fun SceneObject.renderModels(context: RenderContext) {
    forEachDirectModel { it.render(context) }
}

/** Renders direct child [Model] components mounted under this model root. */
internal fun SceneObject.renderChildModels(context: RenderContext) {
    forEachDirectModel { it.render(context) }
}

/** Whether any mounted [Model] component in this branch carries legacy effects. */
internal fun SceneObject.hasModelEffects(): Boolean {
    var found = false
    fun visit(node: SceneObject) {
        if (found || !node.isActive) return
        for (id in node.components.keys) {
            if (!node.componentEnabled(id)) continue
            if (node.modelMountOf(id)?.hasEffects == true) {
                found = true
                return
            }
        }
        for (child in node.physicalChildren) visit(child)
    }
    visit(this)
    return found
}

private fun SceneObject.forEachDirectModel(action: (ClientModelMount) -> Unit) {
    fun visit(node: SceneObject, isStart: Boolean) {
        if (!node.isActive) return
        if (!isStart && node.isModelMount) return
        for (id in node.components.keys.toList()) {
            if (!node.componentEnabled(id)) continue
            val mount = node.modelMountOf(id) ?: continue
            action(mount)
        }
        for (child in node.physicalChildren.toList()) visit(child, isStart = false)
    }
    visit(this, isStart = true)
}
