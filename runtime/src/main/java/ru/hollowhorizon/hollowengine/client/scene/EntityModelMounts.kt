package ru.hollowhorizon.hollowengine.client.scene

import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.api.RuntimeAttachment
import ru.hollowhorizon.hollowengine.common.attachments.binding.ModelNodeEntry
import ru.hollowhorizon.hollowengine.common.attachments.binding.ROOT_COMPONENT_ID
import ru.hollowhorizon.hollowengine.common.attachments.binding.modelMountId
import ru.hollowhorizon.hollowengine.common.attachments.binding.modelNodes
import ru.hollowhorizon.hollowengine.common.attachments.components.MaterialsComponent
import ru.hollowhorizon.hollowengine.common.attachments.components.Model
import java.util.UUID

/**
 * Transitional client runtime registry mapping legacy `Entity` [ModelNodeEntry] records (whose `Model`
 * still lives in `EntitySnapshot` rather than on a [SceneObject]) onto [ClientModelMount] + [ModelPoseDriver].
 *
 * Scene-native `Model` components on [SceneObject] resolve directly via [SceneObject.modelMountOf].
 */
internal object EntityModelMounts {
    private data class LegacyKey(val nodeId: UUID, val model: String)
    private data class DriverKey(val nodeId: UUID, val model: String)

    internal class LegacyEntry(
        val mount: ClientModelMount,
        private val valid: () -> Boolean,
        val driver: ModelPoseDriver = ModelPoseDriver(),
    ) : RuntimeAttachment {
        var appliedMaterials: MaterialsComponent? = null

        override val isValid: Boolean get() = mount.isMounted && valid()

        override fun close() {
            mount.close()
        }
    }

    internal class DriverEntry(
        private val valid: () -> Boolean,
        val driver: ModelPoseDriver = ModelPoseDriver(),
    ) : RuntimeAttachment {
        var appliedMaterials: MaterialsComponent? = null

        override val isValid: Boolean get() = valid()

        override fun close() {
            driver.reset()
        }
    }

    fun resolveMount(entity: Entity, node: ModelNodeEntry): ClientModelMount? {
        val owner = node.owner
        val binding = node.binding
        if (owner != null && binding != null) {
            return owner.modelMountOf(binding)
        }
        return getOrCreateLegacy(entity, node.nodeId, node.model.model).mount
    }

    fun mountOrNull(entity: Entity, nodeId: UUID, model: String): ClientModelMount? {
        val state = AttachmentRegistry.attachmentsOrNull(entity) ?: return null
        return state.runtime.getOrNull<LegacyEntry>(LegacyKey(nodeId, model))?.mount?.takeIf { it.isMounted }
    }

    fun mountOrNull(entity: Entity, node: ModelNodeEntry): ClientModelMount? {
        val owner = node.owner
        val binding = node.binding
        if (owner != null && binding != null) {
            owner.modelMountOf(binding)?.let { return it }
        }
        return mountOrNull(entity, node.nodeId, node.model.model)
    }

    fun driverFor(entity: Entity, node: ModelNodeEntry): DriverEntry {
        val owner = node.owner
        val binding = node.binding
        val state = AttachmentRegistry.attachments(entity)
        val key = DriverKey(node.nodeId, node.model.model)
        if (owner == null || binding == null) {
            val legacy = getOrCreateLegacy(entity, node.nodeId, node.model.model)
            return state.runtime.getOrPut(key) {
                DriverEntry({ legacy.isValid }, legacy.driver)
            }
        }
        return state.runtime.getOrPut(key) {
            DriverEntry({ !owner.isRemoved && (owner.component(binding) as? Model)?.model == node.model.model })
        }
    }

    private fun getOrCreateLegacy(entity: Entity, nodeId: UUID, model: String): LegacyEntry {
        val state = AttachmentRegistry.attachments(entity)
        val key = LegacyKey(nodeId, model)
        state.runtime.getOrNull<LegacyEntry>(key)?.let { existing ->
            if (existing.mount.isMounted) return existing
            state.runtime.remove(key)
        }
        return state.runtime.getOrPut(key) {
            val root = state.sceneObject.createModelMount(
                "geometry",
                modelMountId(nodeId, model),
                modelMountId(ROOT_COMPONENT_ID, model),
                asset = model,
            )
            LegacyEntry(
                mount = mountModelAsset(model, root = root),
                valid = {
                    AttachmentRegistry.entitySnapshot(entity.level(), entity.uuid)?.modelNodes()
                        ?.any { it.nodeId == nodeId && it.model.model == model } == true
                },
            )
        }
    }
}
