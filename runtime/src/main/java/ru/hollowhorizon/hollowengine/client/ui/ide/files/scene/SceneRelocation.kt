package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.scene.*
import java.util.UUID

/** Resolve against the old source scopes, then encode against the new ones. */
internal fun SceneEditorState.relocate(node: SceneObject, destination: SceneAddress, change: () -> Boolean): Boolean {
    val origin = node.address
    if (origin == destination) return false
    val rootPath = root.address.path
    val from = origin.path.drop(rootPath.size)
    val to = destination.path.drop(rootPath.size)
    val references = mutableListOf<LocalReferences>()
    fun visit(owner: SceneObject) {
        for ((id, component) in owner.components) {
            if (SceneComponentData.isUnknown(component)) continue
            val tag = owner.editComponentData(id, false) ?: continue
            val targets = mutableMapOf<SceneAddress, SceneObject>()
            SceneAddressRewriter.remapLocal(tag) { address ->
                val target = owner.resolveAddress(address)
                if (target != null && (owner.isInBranch(node) || target.isInBranch(node))) targets[address] = target
                null
            }
            if (targets.isNotEmpty()) references += LocalReferences(owner, id, tag, targets)
        }
        owner.children.forEach(::visit)
    }
    visit(root)
    val selected = selectedComponent.takeIf { selectedAddress == origin }
    val result = prefabDocument.history.transaction {
        if (!change()) return@transaction false
        prefabDocument.batch {
            for ((owner, id, original, targets) in references) {
                val next = original.copy()
                SceneAddressRewriter.remapLocal(next) { old ->
                    targets[old]?.let { if (old.relative) owner.targetAddressOf(it) else it.address }
                }
                if (next != original) prefabDocument.edit(SceneEdit.Component(owner.address, id, original, next))
            }
        }
        animations.document?.takeUnless { it.readOnly }?.edit { it.relocated(from, to) }
        true
    }
    if (result) {
        if (selected == null) selectNode(destination) else selectComponent(destination, selected)
    }
    return result
}

private data class LocalReferences(
    val owner: SceneObject, val id: UUID, val data: CompoundTag, val targets: Map<SceneAddress, SceneObject>,
)

internal fun AnimationAsset.relocated(from: List<String>, to: List<String>): AnimationAsset {
    fun move(address: SceneAddress): SceneAddress =
        if (address.relative && !address.isExternal && address.path.take(from.size) == from)
            address.copy(path = to + address.path.drop(from.size))
        else address
    return copy(
        nodes = nodes.map {
            val next = it.target?.let(::move)
            val rename = next != it.target && it.target?.path == from && it.node == from.last()
            it.copy(target = next, node = if (rename) to.last() else it.node)
        },
        properties = properties.map { track ->
            track.copy(
                target = track.target?.let(::move),
                discrete = track.discrete.map { it.copy(value = it.value.remap(::move)) },
            )
        },
        clips = clips.map { it.copy(target = it.target?.let(::move)) },
        attachments = attachments.map {
            val data = it.component.copy()
            SceneAddressRewriter.remapLocal(data, ::move)
            it.copy(target = move(it.target), component = data)
        },
    )
}
