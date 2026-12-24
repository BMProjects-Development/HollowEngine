package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PoseTarget
import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.animation.AnimationTarget
import ru.hollowhorizon.hollowengine.common.scene.*
import java.util.UUID

/** Resolve against the old source scopes, then encode against the new ones. */
internal fun SceneEditorState.relocate(node: SceneObject, destination: SceneAddress, change: () -> Boolean): Boolean {
    val origin = node.address
    if (origin == destination) return false
    val rootPath = root.address.path
    val from = origin.path.drop(rootPath.size)
    val to = destination.path.drop(rootPath.size)
    val owned = (animations.embedded?.timeline ?: animations.document)?.takeUnless { it.readOnly }
    val relocated = owned?.animation?.relocated(from, to, root)
    val references = mutableListOf<LocalReferences>()
    fun movedAddress(value: SceneObject): SceneAddress =
        if (value.isInBranch(node)) destination.copy(path = destination.path + value.address.path.drop(origin.path.size))
        else value.address
    fun visit(owner: ComponentOwner) {
        for ((id, component) in owner.components) {
            if (SceneComponentData.isUnknown(component)) continue
            val tag = owner.editComponentData(id, false) ?: continue
            val targets = mutableMapOf<SceneAddress, SceneAddress>()
            SceneAddressRewriter.remapLocal(tag) { address ->
                val target = owner.resolveOwner(address) as? SceneObject
                if (target != null && (owner is SceneObject && owner.isInBranch(node) || target.isInBranch(node))) targets[address] = movedAddress(target)
                null
            }
            if (targets.isNotEmpty()) references += LocalReferences(if (owner is SceneObject) movedAddress(owner) else owner.ownerAddress, id, tag, targets)
        }
        if (owner is SceneObject) owner.children.forEach(::visit)
    }
    visit(root.scene)
    visit(root)
    val selected = selectedComponent.takeIf { selectedAddress == origin }
    val result = prefabDocument.history.transaction {
        if (!change()) return@transaction false
        prefabDocument.batch {
            for ((ownerAddress, id, original, targets) in references) {
                val owner = root.resolveEditOwner(ownerAddress) ?: continue
                val next = original.copy()
                SceneAddressRewriter.remapLocal(next) { old ->
                    targets[old]?.let(root.scene::resolve)?.let { if (old.relative) owner.addressOf(it) else it.address }
                }
                if (next != original) prefabDocument.edit(SceneEdit.Component(owner.ownerAddress, id, original, next))
            }
        }
        if (relocated != null) owned.edit { relocated }
        true
    }
    if (result) {
        if (selected == null) selectNode(destination) else selectComponent(destination, selected)
    }
    return result
}

/** Keep unresolved tracks intact so that restoring the exact node or attachment repairs them. */
internal fun AnimationAsset.unresolvedTargets(root: SceneObject): Set<String> = buildSet {
    fun checkPath(track: AnimationTarget): SceneObject? {
        val address = track.target ?: return root
        if (address.isExternal) return null
        return track.resolveTargetNode(root).also {
            if (it == null) add(address.path.joinToString("/"))
        }
    }
    val pose by lazy { PoseTarget.forHierarchy(root) }
    for (track in nodes) {
        if (track.target == null && track.node.isNotBlank()) {
            if (pose.node(track.node) == null) add(track.node)
        } else checkPath(track)
    }
    clips.forEach(::checkPath)
    for (track in audio) {
        fun checkSound(address: SceneAddress?) {
            if (address != null && !address.isExternal && !address.isScene && root.resolveAddress(address) == null)
                add(address.path.joinToString("/"))
        }
        checkSound(track.target)
        checkSound(track.origin.target)
        track.clips.forEach { checkSound(it.origin?.target) }
    }
    fun owner(track: AnimationTarget): ComponentOwner? =
        if (track.target == SceneAddress.scene()) root.scene else checkPath(track)
    val temporary = attachments.mapNotNull { attachment ->
        owner(attachment)?.let { ComponentAddress(it.ownerAddress, attachment.id) }
    }.toSet()
    for (track in properties) {
        val node = owner(track) ?: continue
        val id = track.componentId
        if (id == null || node.component(id) == null && ComponentAddress(node.ownerAddress, id) !in temporary) {
            add("${node.ownerAddress.path.joinToString("/")}: ${track.property} ($id)")
        }
    }
}

private data class LocalReferences(
    val owner: SceneAddress, val id: UUID, val data: CompoundTag, val targets: Map<SceneAddress, SceneAddress>,
)

internal fun AnimationAsset.relocated(from: List<String>, to: List<String>, root: SceneObject? = null): AnimationAsset {
    val pose by lazy { root?.let { PoseTarget.forHierarchy(it) } }
    fun move(address: SceneAddress): SceneAddress =
        if (!address.isScene && address.relative && !address.isExternal && address.path.take(from.size) == from)
            address.copy(path = to + address.path.drop(from.size))
        else address
    return copy(
        nodes = nodes.map {
            val original = it.target ?: it.node.takeIf(String::isNotBlank)?.let { name ->
                pose?.node(name)?.let { resolved -> root?.selfAddressOf(resolved) }
            }
            val next = original?.let(::move)
            if (next == original) it
            else it.copy(target = next, node = if (original?.path == from && it.node == from.last()) to.last() else it.node)
        },
        properties = properties.map { track ->
            track.copy(
                target = track.target?.let(::move),
                discrete = track.discrete.map { it.copy(value = it.value.remap(::move)) },
            )
        },
        clips = clips.map { it.copy(target = it.target?.let(::move)) },
        audio = audio.map { it.remap(::move) },
        attachments = attachments.map {
            val data = it.component.copy()
            SceneAddressRewriter.remapLocal(data, ::move)
            it.copy(target = move(it.target), component = data)
        },
    )
}
