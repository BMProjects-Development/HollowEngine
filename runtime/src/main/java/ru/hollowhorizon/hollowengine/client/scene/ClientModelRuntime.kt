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
import ru.hollowhorizon.hollowengine.common.models.ModelClientRuntime
import ru.hollowhorizon.hollowengine.common.models.ModelRig
import ru.hollowhorizon.hollowengine.common.scene.ComponentLifecycle
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.utils.math.Bounds3f
import java.util.UUID

/**
 * Client-side lifecycle and mounted [ModelInstance] owned directly by a [Model] component on a [SceneObject].
 *
 * Replaces the parallel `SceneModels` registry system: mounting and cleanup defer cleanly past `Scene.mutate`,
 * while rig edits flow through `Model.update(...)` (`Updatable<Model>`) in place.
 */
internal class ClientModelRuntime(
    val owner: SceneObject,
    val id: UUID,
    private val component: Model,
) : ModelClientRuntime, ComponentLifecycle {
    private var mounted: ModelInstance? = null
    private var active = false
    private var removed = false

    val instance: ModelInstance?
        get() {
            if (!active || removed) return null
            val current = mounted
            if (current != null && !current.attachment.sceneRoot.isRemoved) return current
            return null
        }

    val attachment: ModelAttachment? get() = instance?.attachment

    override val hasEffects: Boolean get() = attachment?.carriesEffects == true

    override fun attach() {
        component.clientRuntime = this
    }

    override fun activate() {
        active = true
        if (mounted == null || mounted?.attachment?.sceneRoot?.isRemoved == true) {
            owner.scene.defer(::mountIfNeeded)
        }
    }

    override fun suspend() {
        active = false
    }

    override fun remove() {
        active = false
        removed = true
        if (component.clientRuntime === this) component.clientRuntime = null
        val closing = mounted ?: return
        mounted = null
        if (owner.scene.isClosed) {
            closeSafely(closing)
        } else {
            owner.scene.defer { closeSafely(closing) }
        }
    }

    override fun updateRig(rig: ModelRig) {
        val attachment = mounted?.attachment?.takeUnless { it.sceneRoot.isRemoved } ?: return
        attachment.rig = RigAssets.of(attachment.location).overlay(rig)
    }

    override fun calculateBounds(): Bounds3f? {
        if (!active || !owner.modelVisible) return null
        return attachment?.calculateBounds()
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

    override fun close() = remove()

    private fun mountIfNeeded() {
        if (!active || removed || owner.isRemoved || owner.scene.isClosed) return
        val existing = mounted
        if (existing != null && !existing.attachment.sceneRoot.isRemoved) {
            updateRig(component.rig)
            return
        }
        if (existing != null) {
            mounted = null
            closeSafely(existing)
        }
        if (owner.hasModelMountCycle(component.model)) {
            HollowEngine.LOGGER.warn("Skipping recursive model '{}'", component.model)
            return
        }
        val instanceKey = UUID.nameUUIDFromBytes("${owner.address}/$id".encodeToByteArray())
        val mount = owner.createModelMount(
            "geometry",
            modelMountId(instanceKey, component.model),
            modelMountId(id, component.model),
            asset = component.model,
        )
        val attachment = loadModelAttachment(component.model, root = mount, collectSceneSystems = false)
        attachment.instanceId = instanceKey.toString()
        attachment.rig = RigAssets.of(attachment.location).overlay(component.rig)
        mounted = ModelInstance(attachment)
    }

    private fun closeSafely(target: ModelInstance) {
        runCatching(target::close).onFailure {
            HollowEngine.LOGGER.error("Failed to close model runtime {}", id, it)
        }
    }
}

internal fun SceneObject.modelRuntimeOf(id: UUID): ClientModelRuntime? =
    (component(id) as? Model)?.clientRuntime as? ClientModelRuntime

internal fun SceneObject.modelInstanceOf(id: UUID): ModelInstance? =
    modelRuntimeOf(id)?.instance

internal fun SceneObject.modelAttachmentOf(id: UUID): ModelAttachment? =
    modelRuntimeOf(id)?.attachment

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
        for ((id, component) in node.components) {
            if (!node.componentEnabled(id) || component !is Model) continue
            if (component.clientRuntime?.hasEffects == true) {
                found = true
                return
            }
        }
        for (child in node.physicalChildren) visit(child)
    }
    visit(this)
    return found
}

private fun SceneObject.forEachDirectModel(action: (ClientModelRuntime) -> Unit) {
    fun visit(node: SceneObject, isStart: Boolean) {
        if (!node.isActive) return
        if (!isStart && node.isModelMount) return
        for ((id, component) in node.components.entries.toList()) {
            if (!node.componentEnabled(id) || component !is Model) continue
            val runtime = component.clientRuntime as? ClientModelRuntime ?: continue
            action(runtime)
        }
        for (child in node.physicalChildren.toList()) visit(child, isStart = false)
    }
    visit(this, isStart = true)
}
