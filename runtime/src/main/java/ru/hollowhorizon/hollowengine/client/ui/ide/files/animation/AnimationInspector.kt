package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.ui.Column
import ru.hollowhorizon.hollowengine.client.ui.Row
import ru.hollowhorizon.hollowengine.client.ui.ide.ChildOfKeepPoseActions
import ru.hollowhorizon.hollowengine.client.ui.ide.PartIcons
import ru.hollowhorizon.hollowengine.client.ui.ide.componentTypeItems
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdown
import ru.hollowhorizon.hollowengine.client.ui.ide.componentIcon
import ru.hollowhorizon.hollowengine.client.ui.ide.componentLabel
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeAnimationDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.sceneComponentChoices
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.PlaybackPreview
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.PreviewDataSection
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.playbackInspectorTarget
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.animation.NodeTrackProperty
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.ImageSourceField
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.SceneMotionFields
import ru.hollowhorizon.hollowengine.common.ui.scene.UiImage
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.scene.*
import java.util.*
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

private const val AnimationIcon = PartIcons.MODEL
private const val ClipIcon = Assets.Hollowengine.Textures.Gui.Icons.Timeline.FILM_ID
private const val BoneIcon = PartIcons.NODE

/**
 * What the inspector shows for the animation editor: a clip or an event picked on the timeline, or else the node
 * or component picked in the scene; for the root itself, the animation's own settings too.
 */
internal fun animationInspectorTarget(
    document: HollowIdeAnimationDocument,
    state: AnimationEditorState,
    bones: List<String>,
): InspectorTarget {
    if (document.readOnly) {
        val animation = document.animation
        val clipTitle = state.title
        return InspectorTarget(
            id = "anim-readonly-${state.path}",
            title = clipTitle,
            icon = ClipIcon,
            subtitle = animationText("read_only_badge"),
        ) {
            Column(tags = listOf("insp-body")) {
                Section(animationText("section_montage")) {
                    Readonly(animationText("duration"), "${animation.duration}s")
                    if (animation.previewTarget.isNotBlank()) {
                        Readonly(animationText("preview_model"), animation.previewTarget)
                    }
                    Readonly(animationText("section_bone_keys"), animation.nodes.size.toString())
                    Hint(animationText("read_only_hint"))
                }
            }
        }
    }

    state.session.audio.selectedOwner?.let { return audioTrackInspector(state.session, it) }
    when (val pick = state.pick) {
        is AnimationPick.Playback -> return playbackInspectorTarget(
            lanes = state.session.playback,
            pick = pick.pick,
            eventHint = animationText("event_hint"),
            history = document.history,
            onRemoved = { state.pick = null },
        )

        is AnimationPick.Component -> return componentInspectorTarget(state, pick.key, bones)
        is AnimationPick.Audio -> return audioInspectorTarget(state.session, pick.id) { state.pick = null }
        is AnimationPick.Clip -> return clipInspectorTarget(state.session, pick.id, bones) { state.pick = null }
        null -> Unit
    }

    state.selectedComponent?.let { key ->
        if (state.session.componentEntry(key) != null) {
            return componentInspectorTarget(state, key, bones)
        }
    }

    val path = state.selectedPath
    val bone = path.lastOrNull()
    return InspectorTarget(
        id = "anim-node-${path.joinToString("/")}",
        title = bone ?: state.title,
        icon = if (bone == null) AnimationIcon else BoneIcon,
        subtitle = animationText(if (bone == null) "section_montage" else "section_bone"),
        history = document.history,
    ) {
        CompositionLocalProvider(
            LocalEditorBones provides bones,
            LocalInspectorSceneOwner provides (state.nodeAt(path) ?: state.viewer.mount.sceneRoot),
        ) {
            if (bone == null) {
                AnimationFields(document, state.preview)
                Section(animationText("scene_motion")) { SceneMotionFields(state.session) }
            } else BoneFields(state, path)
            NodeComponentsSection(state, path)
        }
    }
}

private fun componentInspectorTarget(
    state: AnimationEditorState,
    key: AnimationComponentKey,
    bones: List<String>,
): InspectorTarget {
    val entry = state.session.componentEntry(key)
    val label = entry?.let { componentLabel(it.spec) } ?: key.id.toString()
    val icon = entry?.let { componentIcon(it.spec) } ?: AnimationIcon
    return InspectorTarget(
        id = "anim-comp-${key.storageKey()}",
        title = label,
        icon = icon,
        subtitle = key.boneName() ?: animationText("model"),
        history = state.document.history,
    ) {
        CompositionLocalProvider(
            LocalEditorBones provides bones,
            LocalInspectorSceneOwner provides (if (key.isScene) state.viewer.mount.sceneRoot.scene else state.nodeAt(key.path)),
        ) {
            Column(tags = listOf("insp-body")) {
                ComponentEditorSection(state, key)
            }
        }
    }
}

@Composable
private fun AnimationFields(document: HollowIdeAnimationDocument, preview: PlaybackPreview) {
    val animation = document.animation
    Column(tags = listOf("insp-body")) {
        Section(animationText("section_montage")) {
            FieldLabel(animationText("preview_model"), animationText("preview_model_hint"))
            AssetPathField(
                value = animation.previewTarget,
                label = animationText("preview_model"),
                id = "anim-preview-model",
                candidates = { host -> host.assets(EditorAssetRegistry.extensionsOf("model")) },
            ) { value -> document.edit(mergeKey = "preview-model") { it.copy(previewTarget = value.trim()) } }
            NumberRow(animationText("duration"), animation.duration, min = 0.05f) { value ->
                document.edit(mergeKey = "duration") { it.copy(duration = value) }
            }
        }
        PreviewDataSection(preview)
    }
}

/**
 * Where the animation moves [path] at the playhead. Editing a value keys it there; the key button starts animating
 * a part of the node with a key holding what it is now, or takes its keys away.
 */
@Composable
private fun BoneFields(state: AnimationEditorState, path: List<String>) {
    val session = state.session
    val nodeAddress = session.addressFor(path)
    Column(tags = listOf("insp-body")) {
        AnimationKeyStatusBanner(
            isRecording = session.isRecording,
            hasHeld = session.hasHeldBone(nodeAddress),
            time = session.time,
            onKeyNow = { session.keyPicked(path, null) },
        )
        Section(animationText("section_bone_keys"), help = animationText("bone_keys_hint")) {
            PoseParts.forEach { property ->
                key(property) {
                    val animated = session.isBoneAnimated(nodeAddress, property)
                    KeyedField(
                        "bone-${property.name}", animated, onToggle = { session.toggleBone(nodeAddress, property) },
                    ) {
                        Vec3Row(
                            animationText("bone_${property.name.lowercase()}"),
                            session.boneValue(nodeAddress, property),
                            "bone-${nodeAddress.storageKey()}-${property.name}",
                            step = if (property == NodeTrackProperty.ROTATION) 1.0 else null,
                            uniformLockable = property == NodeTrackProperty.SCALE,
                        ) { value ->
                            session.editBone(nodeAddress, property, value)
                        }
                    }
                }
            }
            KeyedField(
                "bone-enabled", session.isBoneAnimated(nodeAddress, NodeTrackProperty.ENABLED),
                onToggle = {
                    session.toggleBone(nodeAddress, NodeTrackProperty.ENABLED)
                },
            ) {
                ToggleRow(animationText("bone_enabled"), session.isBoneShown(nodeAddress)) { enabled ->
                    session.editBoneShown(nodeAddress, enabled)
                }
            }
        }
        session.BoneExpressions(nodeAddress)
    }
}

@Composable
private fun NodeComponentsSection(state: AnimationEditorState, path: List<String>) {
    val session = state.session
    val entries = session.componentEntries(path)
    val node = state.nodeAt(path)
    Column(tags = listOf("insp-body")) {
        entries.forEach { entry ->
            key(entry.key) {
                Section(componentLabel(entry.spec)) {
                    ComponentEditorBody(state, entry)
                }
            }
        }
        if (node != null) {
            if (path.isEmpty()) {
                val choices = sceneComponentChoices(node.scene, syncOnly = false)
                if (choices.isNotEmpty()) {
                    var expanded by remember { mutableStateOf(false) }
                    UiDropdown(
                        id = "animation-scene-component",
                        label = Lang.Hollowengine.Gui.RigEditor.ATTACH_SCENE.lang,
                        icon = PartIcons.ADD,
                        expanded = expanded,
                        onExpandedChange = { expanded = it },
                        items = componentTypeItems(choices) { choice ->
                            session.addComponent(path, choice, isScene = true)?.let { state.select(path, it) }
                        },
                    )
                }
            }
            val choices = sceneComponentChoices(node, syncOnly = false)
            if (choices.isNotEmpty()) {
                var attachExpanded by remember { mutableStateOf(false) }
                UiDropdown(
                    id = "animation-component-$path",
                    label = Lang.Hollowengine.Gui.RigEditor.ATTACH.lang,
                    icon = PartIcons.ADD,
                    expanded = attachExpanded,
                    onExpandedChange = { attachExpanded = it },
                    items = componentTypeItems(choices) { choice ->
                        session.addComponent(path, choice)?.let { state.select(path, it) }
                    },
                )
            }
        }
    }
}

@Composable
private fun ComponentEditorSection(state: AnimationEditorState, key: AnimationComponentKey) {
    val entry = state.session.componentEntry(key) ?: return
    Section(componentLabel(entry.spec)) {
        ComponentEditorBody(state, entry)
    }
}

@Composable
private fun ComponentEditorBody(state: AnimationEditorState, entry: AnimationComponentEntry) {
    val key = entry.key
    AnimationComponentFields(state.session, entry, state.nodeAt(key.path), state.viewer.mount.sceneRoot) {
        if (state.selectedComponent == key) state.select(key.path, null)
        if ((state.pick as? AnimationPick.Component)?.key == key) state.pick = null
    }
}

@Composable
internal fun AnimationComponentFields(
    session: AnimationTimelineSession, entry: AnimationComponentEntry, host: SceneObject?,
    root: SceneObject?, onRemoved: () -> Unit,
) {
    val key = entry.key
    val base = if (entry.spec is Component) ComponentConfig.snapshot(entry.spec) else entry.spec
    val shown = session.shownSpec(key, base)
    val descriptor = ComponentRegistry.typeOf(shown) ?: return

    AnimationKeyStatusBanner(
        isRecording = session.isRecording,
        hasHeld = session.hasHeldComponent(key),
        time = session.time,
        onKeyNow = { session.keyPicked(key.path, key) },
    )
    ComponentWindowsHeader(session, key, entry.owned)
    KeyedField(
        id = "comp-enabled-${key.storageKey()}",
        animated = session.isComponentEnabledAnimated(key),
        onToggle = { session.toggleComponentEnabled(key) },
    ) {
        ToggleRow(
            label = animationText("component_enabled"),
            checked = session.shownComponentEnabled(key, entry.enabled),
        ) { enabled ->
            session.editComponentEnabled(key, entry, enabled)
        }
    }

    val names = ComponentFields.animatable(shown).mapTo(HashSet()) { it.name }
    val animated = object : AnimatedFields {
        override fun isAnimated(name: String): Boolean? = if (name in names) session.isAnimated(key, name) else null

        override fun toggle(name: String) = session.toggle(key, name)
    }
    CompositionLocalProvider(
        LocalAnimatedFields provides animated,
        LocalInspectorSceneOwner provides (if (key.isScene) host?.scene else host),
    ) {
        val node = host
        val excluded = if (descriptor.type == UiImage::class && node != null && root != null) {
            ImageSourceField(root, node, key.id, shown as ComponentConfig) {
                session.editComponentSpec(key, entry, it)
            }
            setOf("texture", "provider", "surface")
        } else emptySet()
        AutoFields(descriptor.id, descriptor.codec.descriptor, shown, "/${key.storageKey()}", excluded = excluded, componentId = key.id) { changed ->
            session.editComponentSpec(key, entry, changed, mergeKey = "comp-${key.storageKey()}")
        }
    }
    session.ComponentExpressions(key)
    if (descriptor.type == ChildOf::class && (!key.isScene || key.owner != null)) {
        val node = host
        val targetAddress = entry.targetAddress(shown)
        val canAttach = node != null && targetAddress != null && node.resolveAddress(targetAddress) != null
        val canDetach = node != null && session.shownComponentEnabled(key, entry.enabled)
        ChildOfKeepPoseActions(
            idPrefix = key.storageKey(),
            canAttach = canAttach,
            canDetach = canDetach,
            onAttachKeepPose = {
                val liveNode = node ?: return@ChildOfKeepPoseActions
                val addr = targetAddress ?: return@ChildOfKeepPoseActions
                if (key.isScene || session.isRecording || session.isComponentEnabledAnimated(key) ||
                    session.isAnimated(key, "positionOffset")
                ) {
                    session.attachChildOfKeepingPose(liveNode, key, entry, addr)
                } else {
                    val computed = ChildOfKeepPose.computeAttachOffsets(liveNode, addr)
                        ?: return@ChildOfKeepPoseActions
                    session.editComponentSpec(key, entry, computed)
                    session.editComponentEnabled(key, entry, true)
                }
            },
            onDetachKeepPose = {
                val liveNode = node ?: return@ChildOfKeepPoseActions
                session.detachChildOfKeepingPose(liveNode, key, entry)
            },
        )
    }
    if (entry.owned) {
        InspectorButton(animationText("remove_attachment"), tags = listOf("danger")) {
            session.attachments.removeComponent(key)
            onRemoved()
        }
    }
}

@Composable
private fun ComponentWindowsHeader(session: AnimationTimelineSession, key: AnimationComponentKey, owned: Boolean) {
    if (!owned) {
        FieldLabel(animationText("model_attachment"), animationText("model_attachment_hint"))
        return
    }
    val attachment = session.attachments.ownedAttachment(key) ?: return
    val duration = session.document.animation.duration
    FieldLabel(animationText("windows"), animationText("windows_hint"))
    attachment.windows.forEachIndexed { index, window ->
        key(index) {
            Row(tags = listOf("insp-input-row")) {
                NumberRow(
                    animationText("window_start"),
                    window.start,
                    id = "window-${key.id}-$index-start",
                    min = 0f,
                ) { value ->
                    session.attachments.editWindow(key, index) { it.copy(start = value) }
                }
                NumberRow(
                    animationText("window_end"),
                    window.end ?: duration,
                    id = "window-${key.id}-$index-end",
                    min = 0f,
                ) { value ->
                    session.attachments.editWindow(key, index) { it.copy(end = value.takeIf { end -> end < duration }) }
                }
            }
        }
    }
    InspectorButton(animationText("add_window")) {
        session.attachments.addWindow(key, session.timeline.currentTime)
    }
}

@Composable
internal fun AnimationKeyStatusBanner(
    isRecording: Boolean,
    hasHeld: Boolean,
    time: Float,
    onKeyNow: () -> Unit,
) {
    if (!isRecording && !hasHeld) return
    val seconds = "%.2f".format(Locale.ROOT, time)
    if (isRecording) {
        Hint(Lang.Hollowengine.Gui.MontageEditor.RECORDING_STATUS.lang(seconds))
        return
    }
    Column(tags = listOf("insp-section")) {
        Hint(Lang.Hollowengine.Gui.MontageEditor.HELD_STATUS.lang(seconds))
        InspectorButton(animationText("key_now"), tags = listOf("primary")) { onKeyNow() }
    }
}
