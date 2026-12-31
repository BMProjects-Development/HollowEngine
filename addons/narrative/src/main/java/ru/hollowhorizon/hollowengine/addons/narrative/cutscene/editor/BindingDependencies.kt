package ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor

import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.*
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.scene.*
import java.util.UUID

internal data class BindingUse(
    val address: SceneAddress,
    val label: String,
    val property: PropertyAnimationTrack? = null,
    val attachmentType: String? = null,
    val sharedPlacement: String? = null,
) {
    fun compatible(entry: BindingEntry, previous: BindingEntry?): Boolean {
        val path = address.local()
        val node = entry.nodes.find { it.address == path } ?: return false
        val track = property ?: return true
        val field = node.components.find { it.id == track.componentId } ?: return attachmentType != null
        val old = previous?.nodes?.find { it.address == path }?.components?.find { it.id == field.id }
        if (old != null && old.type != field.type || attachmentType != null && field.type != attachmentType) return false
        if (track.property == ComponentFields.ENABLED_PROPERTY) return track.discrete.isEmpty() && track.curves.all { it.channel == 0 }
        val descriptor = field.fields[track.property] ?: run {
            val parent = field.fields[track.property.substringBeforeLast('.')] ?: return false
            val type = ComponentFields.legacyChannelType(parent.type, track.property.substringAfterLast('.')) ?: return false
            BindingField(type, 1)
        }
        return (track.valueType.isBlank() || descriptor.type == track.valueType) &&
            track.curves.all { it.channel in 0 until descriptor.channels } &&
            (track.discrete.isEmpty() || descriptor.channels == 0)
    }
}

internal fun CutsceneAsset.dependencies(
    participant: UUID, load: (String) -> AnimationAsset? = { AnimationAssets.of(it, true) },
): List<BindingUse> = buildList {
    var placement: String? = null
    fun collect(path: SceneAddress?, label: String, property: PropertyAnimationTrack? = null,
                attachmentType: String? = null, shared: Boolean = false) {
        if (path?.owner == participant) add(BindingUse(path, label, property, attachmentType, placement.takeIf { shared }))
    }
    fun references(tag: CompoundTag, label: String, shared: Boolean = false) {
        SceneAddress.remapBindings(tag.getCompound("data")) {
            collect(it, label, shared = shared)
            it
        }
    }
    for (op in scene.ops) if (op is PrefabOp.SetComponent) {
        references(op.component, "${op.path.joinToString("/")} (${op.component.getString("type")})")
    }
    val visiting = mutableSetOf<String>()
    fun visit(asset: AnimationAsset, base: SceneAddress?, prefix: String) {
        fun target(address: SceneAddress?): SceneAddress? = when {
            address == null -> base
            address.isExternal || base == null -> address
            address.isScene -> SceneAddress.scene(base.owner)
            else -> base.copy(path = base.path + address.path)
        }
        fun shared(address: SceneAddress?) = prefix.isNotEmpty() && address?.isExternal == true
        for (track in asset.nodes) {
            val path = if (track.target == null && track.node.isNotBlank()) SceneAddress.self(track.node) else track.target
            collect(target(path), prefix + track.property.name, shared = shared(path))
        }
        for (track in asset.audio) {
            fun sound(address: SceneAddress?) {
                if (address != null) collect(target(address), prefix + "Audio", shared = shared(address))
            }
            sound(track.target)
            sound(track.origin.target)
            track.clips.forEach { sound(it.origin?.target) }
        }
        for (attachment in asset.attachments) {
            val type = attachment.component.getString("type")
            collect(target(attachment.target), prefix + type, shared = shared(attachment.target))
            references(attachment.component, prefix + type, prefix.isNotEmpty())
        }
        for (track in asset.properties) {
            val type = asset.attachments.find { it.target == track.target && it.id == track.componentId }
                ?.component?.getString("type")
            collect(target(track.target), prefix + track.property, track, type, shared(track.target))
            for (step in track.discrete) step.value.remap { collect(it, prefix + track.property, shared = prefix.isNotEmpty()); it }
        }
        for (clip in asset.clips) {
            val path = target(clip.target)
            collect(path, prefix + clip.clip, shared = shared(clip.target))
            if (visiting.add(clip.clip)) {
                if (prefix.isEmpty()) placement = clip.id
                load(clip.clip)?.let { visit(it, path, prefix + clip.clip + " / ") }
                if (prefix.isEmpty()) placement = null
                visiting.remove(clip.clip)
            }
        }
    }
    visit(animation, null, "")
}.distinct()

/** Remap only the document's own addresses. A removed constraint cannot retain a dangling target. */
internal fun CutsceneAsset.replaceParticipant(
    old: CutsceneLandmark, next: CutsceneLandmark?, uses: List<BindingUse> = dependencies(old.uuid),
): CutsceneAsset {
    require(old in participants)
    val shared = uses.mapNotNullTo(mutableSetOf()) { it.sharedPlacement }
    require(next == null || shared.isEmpty()) { "A shared clip directly references this participant" }
    require(next == null || next.kind == old.kind && participants.none { it.uuid == next.uuid })
    fun move(address: SceneAddress) = if (address.owner == old.uuid && next != null) address.withOwner(next.uuid) else address
    fun removed(address: SceneAddress?) = next == null && address?.owner == old.uuid
    fun payload(tag: CompoundTag): CompoundTag? {
        val copy = tag.copy()
        var drop = false
        SceneAddress.remapBindings(copy.getCompound("data")) {
            if (removed(it)) drop = true
            move(it)
        }
        return copy.takeUnless { drop }
    }
    val ops = scene.ops.mapNotNull { op ->
        if (op !is PrefabOp.SetComponent) op else payload(op.component)?.let { op.copy(component = it) }
    }
    val attachments = animation.attachments.mapNotNull { item ->
        if (removed(item.target)) null else payload(item.component)?.let { item.copy(target = move(item.target), component = it) }
    }
    fun PrefabOp.SetComponent.address() = if (isScene) SceneAddress.scene() else SceneAddress.self(path)
    val dropped = buildSet {
        for (binding in animation.attachments) {
            if (attachments.none { it.id == binding.id && it.target == move(binding.target) }) add(binding.target to binding.id)
        }
        for (op in scene.ops.filterIsInstance<PrefabOp.SetComponent>()) {
            if (ops.none { it is PrefabOp.SetComponent && it.id == op.id && it.address() == op.address() }) add(op.address() to op.id)
        }
    }
    val updated = animation.copy(
        attachments = attachments,
        audio = animation.audio.filterNot { removed(it.target) }.map { track ->
            val retained = track.clips.filterNot { removed((it.origin ?: track.origin).target) }
            val origin = if (removed(track.origin.target)) track.origin.copy(target = null) else track.origin
            track.copy(origin = origin, clips = retained).remap(::move)
        },
        nodes = animation.nodes.filterNot { removed(it.target) }.map { it.copy(target = it.target?.let(::move)) },
        clips = animation.clips.filterNot { removed(it.target) || it.id in shared }.map { it.copy(target = it.target?.let(::move)) },
        properties = animation.properties.mapNotNull { track ->
            if (removed(track.target) || dropped.any { (address, id) ->
                    address == (track.target ?: SceneAddress.self()) && id == track.componentId
                }) return@mapNotNull null
            val steps = track.discrete.mapNotNull { key ->
                var drop = false
                val value = key.value.remap {
                    if (removed(it)) drop = true
                    move(it)
                }
                if (drop) null else key.copy(value = value)
            }
            if (track.discrete.isNotEmpty() && steps.isEmpty() && track.curves.isEmpty()) null
            else track.copy(target = track.target?.let(::move), discrete = steps)
        },
    )
    return copy(scene = scene.withOps(ops), animation = updated,
        participants = participants.mapNotNull { if (it == old) next else it })
}
