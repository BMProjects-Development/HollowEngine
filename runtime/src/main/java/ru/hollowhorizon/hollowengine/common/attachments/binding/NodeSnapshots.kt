package ru.hollowhorizon.hollowengine.common.attachments.binding

import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.AnimationsComponent
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.MaterialsComponent
import ru.hollowhorizon.hollowengine.common.attachments.components.Model
import ru.hollowhorizon.hollowengine.common.attachments.snapshot.EntitySnapshot
import ru.hollowhorizon.hollowengine.common.attachments.snapshot.Snapshot
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjectEntity
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.SceneSource
import ru.hollowhorizon.hollowengine.common.scene.migration.LegacyEntityModelMigration
import java.util.*

val ROOT_COMPONENT_ID: UUID = UUID(0L, 1L)

data class NodeMaterializedRecord(
    val snapshotId: UUID,
    val snapshot: Snapshot,
    val hostEntity: Entity?,
) {
    val hostEntityUuid: UUID? get() = hostEntity?.uuid
}

data class SnapshotComponentView(
    val id: UUID = ROOT_COMPONENT_ID,
    val components: List<Any>,
)

data class ModelNodeEntry(
    val nodeId: UUID,
    val model: Model,
    val animations: AnimationsComponent?,
    val materials: MaterialsComponent?,
    internal val owner: SceneObject? = null,
    internal val binding: UUID? = null,
)

fun Snapshot.hostEntityUuidOrNull(): UUID? = (this as? EntitySnapshot)?.entity?.uuid

fun Snapshot.nodeByIdOrNull(nodeId: UUID): SnapshotComponentView? =
    if (nodeId == ROOT_COMPONENT_ID) SnapshotComponentView(components = components) else null

fun Snapshot.modelOrNull(): Model? = components.filterIsInstance<Model>().firstOrNull()

fun Snapshot.animationsOrNull(): AnimationsComponent? = components.filterIsInstance<AnimationsComponent>().firstOrNull()

fun Snapshot.materialsOrNull(): MaterialsComponent? = components.filterIsInstance<MaterialsComponent>().firstOrNull()

fun Snapshot.modelNodes(): List<ModelNodeEntry> {
    val model = components.filterIsInstance<Model>().firstOrNull() ?: return emptyList()
    val animations = components.filterIsInstance<AnimationsComponent>().firstOrNull()
    val materials = components.filterIsInstance<MaterialsComponent>().firstOrNull()
    return listOf(ModelNodeEntry(ROOT_COMPONENT_ID, model, animations, materials))
}

/** All active root [SceneObject]s currently owned by this entity (world object scene and/or legacy model root). */
fun Entity.sceneRoots(): List<SceneObject> {
    val worldRoot = (this as? WorldObjectEntity)?.sceneObjectOrNull?.takeUnless { it.isRemoved }
    val legacyRoot = AttachmentRegistry.attachmentsOrNull(this)?.modelNodeOrNull?.takeUnless { it.isRemoved }
    return when {
        worldRoot != null && legacyRoot != null && worldRoot !== legacyRoot -> listOf(worldRoot, legacyRoot)
        worldRoot != null -> listOf(worldRoot)
        legacyRoot != null -> listOf(legacyRoot)
        else -> emptyList()
    }
}

/** Resolves the stored model components on the world object's authored nodes. */
internal fun Entity.modelNodes(
    snapshot: Snapshot? = AttachmentRegistry.entitySnapshot(level(), uuid),
    includeDisabled: Boolean = false,
): List<ModelNodeEntry> {
    val root = if (this is WorldObjectEntity) sceneObjectOrNull
    else AttachmentRegistry.attachmentsOrNull(this)?.modelNodeOrNull

    val legacy = LegacyEntityModelMigration.modelNodes(snapshot)
    if (root == null) return legacy
    val animations = snapshot?.animationsOrNull()
    val materials = snapshot?.materialsOrNull()
    return buildList {
        addAll(legacy)
        fun visit(node: SceneObject) {
            if (!includeDisabled && !node.isActive) return
            if (node.isModelMount) return
            for ((id, component) in node.components) {
                if (component !is Model || (!includeDisabled && !node.componentEnabled(id))) continue
                if (node.hasSourceCycle(SceneSource.Model(component.model))) continue
                val key = UUID.nameUUIDFromBytes("${node.address}/$id".encodeToByteArray())
                add(ModelNodeEntry(key, component, animations, materials, node, id))
            }
            for (child in node.children) visit(child)
        }
        visit(root)
    }
}

internal fun modelMountId(owner: UUID, asset: String): UUID =
    UUID.nameUUIDFromBytes("model:$owner:$asset".encodeToByteArray())

fun <T : Snapshot> T.withOrReplace(component: Any, nodeId: UUID? = null): T {
    if (nodeId != null && nodeId != ROOT_COMPONENT_ID) return this
    val id = ComponentDescriptorRegistry.idFor(component::class)
        ?: error("Component descriptor not found for ${component::class.qualifiedName}")
    val merged = LinkedHashMap<ResourceLocation, Any>()
    components.forEach { existing ->
        val existingId = ComponentDescriptorRegistry.idFor(existing::class)
            ?: error("Component descriptor not found for ${existing::class.qualifiedName}")
        merged[existingId] = existing
    }
    merged[id] = component
    return withComponents(merged.values.toList())
}

fun <T : Snapshot> T.removeComponents(predicate: (Any) -> Boolean, nodeId: UUID? = null): T {
    if (nodeId != null && nodeId != ROOT_COMPONENT_ID) return this
    return withComponents(components.filterNot(predicate))
}

@Suppress("UNCHECKED_CAST")
fun <T : Snapshot> T.withComponents(updatedComponents: List<Any>): T = when (this) {
    is EntitySnapshot -> copy(components = updatedComponents).also { it.entity = entity }
} as T

