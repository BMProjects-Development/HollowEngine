package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.ui.ide.componentLabel
import ru.hollowhorizon.hollowengine.client.ui.ide.files.EditableAnimation
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.ComponentJson
import ru.hollowhorizon.hollowengine.client.ui.inspector.ComponentLabels
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.colliders.Collider
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.models.IkChain
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.sounds.Sound
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanel
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.vfx.VfxNodeSpec
import java.util.*
import ru.hollowhorizon.hollowengine.generated.Lang

internal data class AnimationComponentKey(
    val path: List<String>,
    val id: UUID,
    val isScene: Boolean = false,
    val owner: UUID? = null,
) {
    val target get() = when {
        isScene -> SceneAddress.scene(owner)
        owner != null -> SceneAddress.self(path).withOwner(owner)
        else -> sceneTargetOf(path)
    }

    fun boneName(): String? = path.lastOrNull()

    fun matches(track: PropertyAnimationTrack) = track.componentKey() == this

    fun storageKey(): String = "${target?.storageKey().orEmpty()}|$id"
}

internal data class AnimationComponentEntry(
    val key: AnimationComponentKey,
    val spec: Any,
    val enabled: Boolean,
    val owned: Boolean,
) {
    fun targetAddress(value: Any = spec) = when (value) {
        is ComponentConfig -> value["target"] as? SceneAddress
        is ChildOf -> value.targetAddress
        else -> null
    }
}

private fun AnimationAttachment.componentKey() =
    AnimationComponentKey(target.path, id, target.isScene, target.owner)

/** Authored attachments, their active windows and the underlying scene components. */
internal class AnimationAttachments(
    private val document: EditableAnimation,
    private val onPick: (AnimationPick?) -> Unit,
    private val onRemoved: (AnimationComponentKey) -> Unit,
) {
    private val animation get() = document.animation
    var actors: Map<UUID, SceneObject> = emptyMap()
    var actorLabels: Map<UUID, String> = emptyMap()
    private val windows = linkedMapOf<AnimationComponentKey, SegmentLane>()
    val lanes get() = windows.values

    fun clearLanes() = windows.clear()

    fun ownedAttachment(key: AnimationComponentKey) = animation.attachments.firstOrNull { it.componentKey() == key }

    private fun ownedEntry(attachment: AnimationAttachment, root: SceneObject?): AnimationComponentEntry? {
        val raw = attachment.component
        val type = SceneComponentData.typeOf(raw) ?: return null
        val tag = if (root == null) raw else SceneComponentData.resolveSelf(raw, root)
        val config = runCatching { ComponentConfig.read(type, tag) }.getOrNull() ?: return null
        return AnimationComponentEntry(attachment.componentKey(), config, tag.getBoolean("enabled"), owned = true)
    }

    private fun liveEntry(key: AnimationComponentKey, node: ComponentOwner): AnimationComponentEntry? {
        val spec = node.component(key.id) ?: return null
        val descriptor = ComponentRegistry.typeOf(spec)?.codec?.descriptor
        if (descriptor != null && ComponentLabels.isHidden(descriptor)) return null
        return AnimationComponentEntry(key, spec, node.componentEnabled(key.id), owned = false)
    }

    fun entry(key: AnimationComponentKey, root: SceneObject?): AnimationComponentEntry? {
        val base = if (key.owner == null) root else actors[key.owner]
        val owned = ownedAttachment(key)
        if (owned != null) return ownedEntry(owned, base)
        return (if (key.isScene) base?.scene else base?.resolveRelative(key.path))?.let { liveEntry(key, it) }
    }

    fun entries(root: SceneObject?, path: List<String>? = null): List<AnimationComponentEntry> = buildList {
        val owned = hashSetOf<AnimationComponentKey>()
        for (attachment in animation.attachments) {
            if (path != null && (attachment.target.isExternal || path != attachment.target.path)) continue
            val base = if (attachment.target.isExternal) actors[attachment.target.owner] else root
            if (owned.add(attachment.componentKey())) ownedEntry(attachment, base)?.let(::add)
        }
        fun visit(node: ComponentOwner, current: List<String>, owner: UUID? = null) {
            if (node.isRemoved) return
            for (id in node.components.keys) {
                val key = AnimationComponentKey(current, id, node is Scene, owner)
                if (key !in owned) liveEntry(key, node)?.let(::add)
            }
            if (node is SceneObject && path == null) for (child in node.children) visit(child, current + child.name, owner)
        }
        if (path == null) for ((id, actor) in actors) {
            visit(actor.scene, emptyList(), id)
            visit(actor, emptyList(), id)
        }
        if (root != null && path.isNullOrEmpty() && root.spatialScope == null) visit(root.scene, emptyList())
        if (path == null) root?.let { visit(it, emptyList()) }
        else root?.resolveRelative(path)?.let { visit(it, path) }
    }

    /** Only explicit authoring defaults can supply a first key before preview exists. */
    fun add(key: AnimationComponentKey, type: ComponentType<*>): Boolean {
        var config = ComponentConfig(type)
        for ((index, field) in type.codec.fields.withIndex()) {
            val codec = field.codec ?: continue
            if (!field.animatable || codec.descriptor.isNullable) continue
            val initial = ComponentLabels.initialValue(type.codec.descriptor, index) ?: continue
            val seed = runCatching { ComponentJson.format.decodeFromString(codec, initial) }.getOrNull() ?: continue
            config = config.with(field, seed)
        }
        return write(key, config, true, label = UndoLabel(Lang.Hollowengine.Gui.RigEditor.ATTACH))
    }

    fun write(
        key: AnimationComponentKey, spec: Any, enabled: Boolean,
        mergeKey: String? = null, label: UndoLabel? = null,
    ): Boolean {
        val encoded = SceneComponentData.encode(spec, enabled) ?: return false
        document.edit(mergeKey, label = label) { asset ->
            val current = asset.attachments
            val index = current.indexOfFirst { it.componentKey() == key }
            val updated = if (index < 0) {
                current + AnimationAttachment(key.target ?: SceneAddress.self(), key.id, encoded)
            } else current.toMutableList().apply { set(index, get(index).copy(target = key.target ?: SceneAddress.self(), component = encoded)) }
            asset.copy(attachments = updated)
        }
        return true
    }

    fun removeComponent(key: AnimationComponentKey) {
        document.edit(label = UndoLabel(Lang.Hollowengine.Gui.MontageEditor.REMOVE_ATTACHMENT)) { asset ->
            asset.copy(
                attachments = asset.attachments.filterNot { it.componentKey() == key },
                properties = asset.properties.filterNot(key::matches),
            )
        }
        onRemoved(key)
    }

    fun refresh(specOf: (AnimationComponentKey) -> Any?) {
        for (attachment in animation.attachments) {
            val key = attachment.componentKey()
            val lane = windows[key] ?: continue
            val spec = specOf(key) ?: continue
            val label = componentLabel(spec)
            val color = windowColor(spec)
            lane.segments.clear()
            attachment.windows.forEachIndexed { index, window ->
                val end = window.end ?: animation.duration
                lane.segments += TimelineSegment(
                    id = "$INDEXED$index", start = window.start, length = (end - window.start).coerceAtLeast(0f),
                    label = label, color = color,
                )
            }
        }
    }

    fun windowLane(key: AnimationComponentKey) =
        SegmentLane("window-${key.storageKey()}", animationText("lane_window"), exclusive = true).also { lane ->
            lane.onEdit = { segment ->
                segment.index()?.let { index ->
                    editWindow(key, index) { AnimationWindow(segment.start, segment.end.openEnded()) }
                }
            }
            lane.onSelect = { segment -> onPick(segment?.let { AnimationPick.Component(key) }) }
            lane.menu = { time, segment -> windowMenu(key, time, segment) }
            windows[key] = lane
        }

    private fun windowMenu(key: AnimationComponentKey, time: Float, segment: TimelineSegment?): List<UiDropdownItem> {
        val index = segment?.index()
        val attachment = ownedAttachment(key) ?: return emptyList()
        return buildList {
            if (index == null) {
                add(UiDropdownItem(animationText("add_window")) { addWindow(key, time) })
            } else {
                add(
                    UiDropdownItem(animationText("split_window")) {
                        editAttachment(key) { owned ->
                            val window = owned.windows.getOrNull(index) ?: return@editAttachment owned
                            val next = owned.windows.toMutableList()
                            next[index] = AnimationWindow(window.start, time)
                            next.add(index + 1, AnimationWindow(time, window.end))
                            owned.copy(windows = next)
                        }
                    },
                )
                add(
                    UiDropdownItem(animationText("remove_window"), enabled = attachment.windows.size > 1) {
                        editAttachment(key) { owned ->
                            owned.copy(windows = owned.windows.filterIndexed { at, _ -> at != index })
                        }
                    },
                )
            }
            add(
                UiDropdownItem(animationText("remove_attachment"), separatorBefore = true) {
                    removeComponent(key)
                },
            )
        }
    }

    /** Hangs the component at [key] once more, from [time] for a short while. */
    fun addWindow(key: AnimationComponentKey, time: Float) = editAttachment(key) { owned ->
        val end = (time + NEW_WINDOW).coerceAtMost(animation.duration)
        owned.copy(windows = (owned.windows + AnimationWindow(time, end.openEnded())).sortedBy { it.start })
    }

    fun editWindow(key: AnimationComponentKey, index: Int, change: (AnimationWindow) -> AnimationWindow) =
        editAttachment(key) { owned ->
            owned.copy(windows = owned.windows.mapIndexed { at, window -> if (at == index) change(window) else window })
        }

    private fun editAttachment(key: AnimationComponentKey, change: (AnimationAttachment) -> AnimationAttachment) {
        document.edit(label = UndoLabel(Lang.Hollowengine.Gui.MontageEditor.EDIT_WINDOW)) { anim ->
            anim.copy(attachments = anim.attachments.map { attachment ->
                if (attachment.componentKey() == key) change(attachment) else attachment
            })
        }
    }

    /** The end of a stretch, or none when it runs to the end of the animation. */
    private fun Float.openEnded(): Float? = takeIf { it < animation.duration - EPSILON }

    private fun TimelineSegment.index(): Int? = id.removePrefix(INDEXED).toIntOrNull()

    private fun windowColor(spec: Any): Color = when {
        Decal::class.java.isAssignableFrom(spec.componentClass) -> Color("C77DDB")
        Sound::class.java.isAssignableFrom(spec.componentClass) -> Color("70BCD8")
        VfxNodeSpec::class.java.isAssignableFrom(spec.componentClass) -> Color("FF8A3D")
        Collider::class.java.isAssignableFrom(spec.componentClass) -> Color("E05A5A")
        ChildOf::class.java.isAssignableFrom(spec.componentClass) -> Color("E6A94F")
        IkChain::class.java.isAssignableFrom(spec.componentClass) -> Color("4FD1FF")
        UiPanel::class.java.isAssignableFrom(spec.componentClass) -> Color("5FB3E6")
        else -> EventColor
    }

    private companion object {
        const val INDEXED = "at-"
        const val NEW_WINDOW = 0.5f
        val EventColor = Color("E06C75")
    }
}
