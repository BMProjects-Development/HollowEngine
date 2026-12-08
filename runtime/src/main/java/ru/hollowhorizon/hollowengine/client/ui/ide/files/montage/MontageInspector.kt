package ru.hollowhorizon.hollowengine.client.ui.ide.files.montage

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.ui.Column
import ru.hollowhorizon.hollowengine.client.ui.Row
import ru.hollowhorizon.hollowengine.client.ui.ide.PartIcons
import ru.hollowhorizon.hollowengine.client.ui.ide.componentIcon
import ru.hollowhorizon.hollowengine.client.ui.ide.componentLabel
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeAnimationDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animator.AnimationExpressionEditing
import ru.hollowhorizon.hollowengine.client.ui.ide.sceneComponentChoices
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.PlaybackPreview
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.PreviewDataSection
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.playbackInspectorTarget
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.animation.NodeTrackProperty
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.scene.ScenePathSegment
import java.util.Locale

private const val MontageIcon = PartIcons.MODEL
private const val ClipIcon = "hollowengine:textures/gui/icons/timeline/film.svg"
private const val BoneIcon = PartIcons.NODE

private val ModelExtensions = listOf("gltf", "glb", "geo.json", "fbx", "bbmodel")

/**
 * What the inspector shows for the montage editor: a clip or an event picked on the timeline, or else the node
 * or component picked in the scene; for the root itself, the montage's own settings too.
 */
internal fun montageInspectorTarget(
    document: HollowIdeAnimationDocument,
    state: MontageEditorState,
    bones: List<String>,
): InspectorTarget {
    if (document.readOnly) {
        val animation = document.montage
        val clipTitle = state.title
        return InspectorTarget(
            id = "montage-readonly-${state.path}",
            title = clipTitle,
            icon = ClipIcon,
            subtitle = montageText("read_only_badge"),
        ) {
            Column(tags = listOf("insp-body")) {
                Section(montageText("section_montage")) {
                    Readonly(montageText("duration"), "${animation.duration}s")
                    if (animation.previewTarget.isNotBlank()) {
                        Readonly(montageText("preview_model"), animation.previewTarget)
                    }
                    Readonly(montageText("section_bone_keys"), animation.nodes.size.toString())
                    Hint(montageText("read_only_hint"))
                }
            }
        }
    }

    when (val pick = state.pick) {
        is MontagePick.Playback -> return playbackInspectorTarget(
            lanes = state.session.playback,
            pick = pick.pick,
            conditions = AnimationExpressionEditing,
            eventHint = montageText("event_hint"),
            history = document.history,
            onRemoved = { state.pick = null },
        )

        is MontagePick.Component -> return componentInspectorTarget(state, pick.key, bones)
        is MontagePick.Clip -> return clipInspectorTarget(state.session, pick.id, bones) { state.pick = null }
        null -> Unit
    }

    state.selectedComponent?.let { key ->
        if (state.session.componentEntry(key) != null) {
            return componentInspectorTarget(state, key, bones)
        }
    }

    val path = state.selectedPath
    val bone = path.lastOrNull()?.name
    return InspectorTarget(
        id = "montage-node-${path.joinToString("/")}",
        title = bone ?: state.title,
        icon = if (bone == null) MontageIcon else BoneIcon,
        subtitle = montageText(if (bone == null) "section_montage" else "section_bone"),
        history = document.history,
    ) {
        CompositionLocalProvider(
            LocalEditorBones provides bones,
            LocalInspectorSceneOwner provides (state.nodeAt(path) ?: state.viewer.mount.sceneRoot),
        ) {
            if (bone == null) MontageFields(document, state.preview) else BoneFields(state, path)
            NodeComponentsSection(state, path)
        }
    }
}

private fun componentInspectorTarget(
    state: MontageEditorState,
    key: MontageComponentKey,
    bones: List<String>,
): InspectorTarget {
    val entry = state.session.componentEntry(key)
    val label = entry?.let { componentLabel(it.spec) } ?: key.id.toString()
    val icon = entry?.let { componentIcon(it.spec) } ?: MontageIcon
    return InspectorTarget(
        id = "montage-comp-${key.storageKey()}",
        title = label,
        icon = icon,
        subtitle = key.boneName() ?: montageText("model"),
        history = state.document.history,
    ) {
        CompositionLocalProvider(
            LocalEditorBones provides bones,
            LocalInspectorSceneOwner provides (state.nodeAt(key.path) ?: state.viewer.mount.sceneRoot),
        ) {
            Column(tags = listOf("insp-body")) {
                ComponentEditorSection(state, key)
            }
        }
    }
}

@Composable
private fun MontageFields(document: HollowIdeAnimationDocument, preview: PlaybackPreview) {
    val montage = document.montage
    Column(tags = listOf("insp-body")) {
        Section(montageText("section_montage")) {
            FieldLabel(montageText("preview_model"), montageText("preview_model_hint"))
            AssetPathField(
                value = montage.previewTarget,
                label = montageText("preview_model"),
                id = "montage-preview-model",
                candidates = { host -> host.assets(ModelExtensions) },
            ) { value -> document.edit(mergeKey = "preview-model") { it.copy(previewTarget = value.trim()) } }
            NumberRow(montageText("duration"), montage.duration, min = 0.05f) { value ->
                document.edit(mergeKey = "duration") { it.copy(duration = value) }
            }
        }
        PreviewDataSection(preview)
    }
}

/**
 * Where the montage moves [bone] at the playhead. Editing a value keys it there; the key button starts animating
 * a part of the bone with a key holding what it is now, or takes its keys away.
 */
@Composable
private fun BoneFields(state: MontageEditorState, path: List<ScenePathSegment>) {
    val session = state.session
    session.timeline.currentTime
    session.timeline.keysRevision
    val nodeKey = session.nodeKeyFor(path)
    Column(tags = listOf("insp-body")) {
        MontageKeyStatusBanner(
            isRecording = session.isRecording,
            hasHeld = session.hasHeldBone(nodeKey),
            time = session.time,
            onKeyNow = { session.keyPicked(path, null) },
        )
        Section(montageText("section_bone_keys"), help = montageText("bone_keys_hint")) {
            PoseParts.forEach { property ->
                key(property) {
                    val animated = session.isBoneAnimated(nodeKey, property)
                    KeyedField(
                        "bone-${property.name}", animated, onToggle = { session.toggleBone(nodeKey, property) }) {
                        Vec3Row(
                            montageText("bone_${property.name.lowercase()}"),
                            session.boneValue(nodeKey, property),
                            "bone-${nodeKey.storageKey()}-${property.name}",
                            step = if (property == NodeTrackProperty.ROTATION) 1.0 else null,
                            uniformLockable = property == NodeTrackProperty.SCALE,
                        ) { value ->
                            session.editBone(nodeKey, property, value)
                        }
                    }
                }
            }
            KeyedField(
                "bone-enabled", session.isBoneAnimated(nodeKey, NodeTrackProperty.ENABLED), onToggle = {
                    session.toggleBone(nodeKey, NodeTrackProperty.ENABLED)
                }) {
                ToggleRow(montageText("bone_enabled"), session.isBoneShown(nodeKey)) { enabled ->
                    session.editBoneShown(nodeKey, enabled)
                }
            }
        }
    }
}

@Composable
private fun NodeComponentsSection(state: MontageEditorState, path: List<ScenePathSegment>) {
    val session = state.session
    val entries = session.componentEntries().filter { it.key.path == path }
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
            val choices = sceneComponentChoices(node, syncOnly = false)
            if (choices.isNotEmpty()) {
                var attachExpanded by remember { mutableStateOf(false) }
                CollapsibleSection(
                    "hollowengine.gui.rig_editor.attach".lang,
                    expanded = attachExpanded,
                    onToggle = { attachExpanded = !attachExpanded },
                ) {
                    choices.forEach { choice ->
                        InspectorButton(componentLabel(choice)) {
                            session.addComponent(path, choice)?.let { state.select(path, it) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ComponentEditorSection(state: MontageEditorState, key: MontageComponentKey) {
    val entry = state.session.componentEntry(key) ?: return
    Section(componentLabel(entry.spec)) {
        ComponentEditorBody(state, entry)
    }
}

@Composable
private fun ComponentEditorBody(state: MontageEditorState, entry: MontageComponentEntry) {
    val session = state.session
    session.timeline.currentTime
    session.timeline.keysRevision
    val key = entry.key
    val shown = session.shownSpec(key, entry.spec)
    val descriptor = ComponentDescriptorRegistry.descriptorOrNull(shown::class) ?: return
    val serializer = ComponentJson.serializerOf(shown) ?: return
    val json = ComponentJson.encode(shown) ?: return

    MontageKeyStatusBanner(
        isRecording = session.isRecording,
        hasHeld = session.hasHeldComponent(key),
        time = session.time,
        onKeyNow = { session.keyPicked(key.path, key) },
    )
    ComponentWindowsHeader(state, key, entry.owned)

    val names = ComponentFields.animatable(shown).mapTo(HashSet()) { it.name }
    val animated = object : AnimatedFields {
        override fun isAnimated(name: String): Boolean? = if (name in names) session.isAnimated(key, name) else null

        override fun toggle(name: String) = session.toggle(key, name)
    }
    CompositionLocalProvider(LocalAnimatedFields provides animated) {
        AutoFields(descriptor.id, serializer.descriptor, json, "/${key.storageKey()}") { changed ->
            val decoded = ComponentJson.decode(serializer, changed) ?: return@AutoFields
            session.editComponentSpec(key, entry, decoded, mergeKey = "comp-${key.storageKey()}")
        }
    }
    if (entry.owned) {
        InspectorButton(montageText("remove_attachment"), tags = listOf("danger")) {
            session.removeComponent(key)
            if (state.selectedComponent == key) state.select(key.path, null)
            if ((state.pick as? MontagePick.Component)?.key == key) state.pick = null
        }
    }
}

@Composable
private fun ComponentWindowsHeader(state: MontageEditorState, key: MontageComponentKey, owned: Boolean) {
    if (!owned) {
        FieldLabel(montageText("model_attachment"), montageText("model_attachment_hint"))
        return
    }
    val sceneOp = state.session.ownedSceneOp(key) ?: return
    val duration = state.document.montage.duration
    val session = state.session
    FieldLabel(montageText("windows"), montageText("windows_hint"))
    sceneOp.windows.forEachIndexed { index, window ->
        key(index) {
            Row(tags = listOf("insp-input-row")) {
                NumberRow(
                    montageText("window_start"),
                    window.start,
                    id = "window-${key.id}-$index-start",
                    min = 0f,
                ) { value ->
                    session.editWindow(key, index) { it.copy(start = value) }
                }
                NumberRow(
                    montageText("window_end"),
                    window.end ?: duration,
                    id = "window-${key.id}-$index-end",
                    min = 0f,
                ) { value ->
                    session.editWindow(key, index) { it.copy(end = value.takeIf { end -> end < duration }) }
                }
            }
        }
    }
    InspectorButton(montageText("add_window")) {
        session.addWindow(key, session.timeline.currentTime)
    }
}

@Composable
internal fun MontageKeyStatusBanner(
    isRecording: Boolean,
    hasHeld: Boolean,
    time: Float,
    onKeyNow: () -> Unit,
) {
    if (!isRecording && !hasHeld) return
    val seconds = "%.2f".format(Locale.ROOT, time)
    if (isRecording) {
        Hint(montageKey("recording_status").lang(seconds))
        return
    }
    Column(tags = listOf("insp-section")) {
        Hint(montageKey("held_status").lang(seconds))
        InspectorButton(montageText("key_now"), tags = listOf("primary")) { onKeyNow() }
    }
}
