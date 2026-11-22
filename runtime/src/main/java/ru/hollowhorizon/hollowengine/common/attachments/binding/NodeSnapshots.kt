package ru.hollowhorizon.hollowengine.common.attachments.binding

import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.snapshot.EntitySnapshot
import ru.hollowhorizon.hollowengine.common.attachments.snapshot.Snapshot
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

fun Snapshot.hostEntityUuidOrNull(): UUID? = (this as? EntitySnapshot)?.entity?.uuid

fun Snapshot.nodeByIdOrNull(nodeId: UUID): SnapshotComponentView? =
    if (nodeId == ROOT_COMPONENT_ID) SnapshotComponentView(components = components) else null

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

