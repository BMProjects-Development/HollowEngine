package ru.hollowhorizon.hollowengine.client.ui.ide.files.montage

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.ui.Column
import ru.hollowhorizon.hollowengine.client.ui.Row
import ru.hollowhorizon.hollowengine.client.ui.ide.componentIcon
import ru.hollowhorizon.hollowengine.client.ui.ide.componentLabel
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeMontageDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animator.AnimationExpressionEditing
import ru.hollowhorizon.hollowengine.client.ui.ide.sceneComponentChoices
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.PlaybackPreview
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.PreviewDataSection
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.playbackInspectorTarget
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.models.BoneMask
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.models.MontageBoneProperty
import ru.hollowhorizon.hollowengine.common.models.MontageClip
import ru.hollowhorizon.hollowengine.common.scene.ScenePathSegment
import java.util.Locale

private const val MontageIcon = "hollowengine:textures/gui/icons/files/rig.svg"
private const val ClipIcon = "hollowengine:textures/gui/icons/timeline/film.svg"
private const val BoneIcon = "hollowengine:textures/gui/icons/graph.svg"

private val ModelExtensions = listOf("gltf", "glb", "geo.json", "fbx", "bbmodel")

/**
 * What the inspector shows for the montage editor: a clip or an event picked on the timeline, or else the node
 * or component picked in the scene; for the root itself, the montage's own settings too.
 */
internal fun montageInspectorTarget(
    document: HollowIdeMontageDocument,
    state: MontageEditorState,
    bones: List<String>,
): InspectorTarget {
    when (val pick = state.pick) {
        is MontagePick.Clip -> return InspectorTarget(
            id = "montage-clip-${pick.id}",
            title = document.montage.clips.firstOrNull { it.id == pick.id }?.animation ?: pick.id,
            icon = ClipIcon,
            subtitle = montageText("section_clip"),
        ) { ClipFields(document, state, pick.id) }

        is MontagePick.Playback -> return playbackInspectorTarget(
            lanes = state.session.playback,
            pick = pick.pick,
            conditions = AnimationExpressionEditing,
            eventHint = montageText("event_hint"),
            onRemoved = { state.pick = null },
        )

        is MontagePick.Component -> return componentInspectorTarget(state, pick.key, bones)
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
    ) {
        CompositionLocalProvider(
            LocalEditorBones provides bones,
            LocalInspectorSceneOwner provides (state.nodeAt(path) ?: state.viewer.mount.sceneRoot),
        ) {
            if (bone == null) MontageFields(document, state.preview) else BoneFields(state, bone)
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
private fun MontageFields(document: HollowIdeMontageDocument, preview: PlaybackPreview) {
    val montage = document.montage
    Column(tags = listOf("insp-body")) {
        Section(montageText("section_montage")) {
            FieldLabel(montageText("preview_model"), montageText("preview_model_hint"))
            AssetPathField(
                value = montage.previewModel,
                label = montageText("preview_model"),
                id = "montage-preview-model",
                candidates = { host -> host.assets(ModelExtensions) },
            ) { value -> document.edit(mergeKey = "preview-model") { it.copy(previewModel = value.trim()) } }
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
private fun BoneFields(state: MontageEditorState, bone: String) {
    val session = state.session
    session.timeline.currentTime
    Column(tags = listOf("insp-body")) {
        MontageKeyStatusBanner(
            isRecording = session.isRecording,
            hasHeld = session.hasHeldBone(bone),
            time = session.time,
            onKeyNow = { session.keyPicked(state.selectedPath, null) },
        )
        Section(montageText("section_bone_keys"), help = montageText("bone_keys_hint")) {
            PoseParts.forEach { property ->
                key(property) {
                    val animated = session.isBoneAnimated(bone, property)
                    KeyedField(
                        "bone-${property.name}", animated, onToggle = { session.toggleBone(bone, property) }) {
                        Vec3Row(
                            montageText("bone_${property.name.lowercase()}"),
                            session.boneValue(bone, property),
                            "bone-$bone-${property.name}",
                            step = if (property == MontageBoneProperty.ROTATION) 1.0 else null,
                        ) { value ->
                            session.editBone(bone, property, value)
                        }
                    }
                }
            }
            KeyedField(
                "bone-visible", session.isBoneAnimated(bone, MontageBoneProperty.VISIBLE), onToggle = {
                    session.toggleBone(bone, MontageBoneProperty.VISIBLE)
                }) {
                ToggleRow(montageText("bone_visible"), session.isBoneShown(bone)) { shown ->
                    session.editBoneShown(bone, shown)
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
private fun ClipFields(document: HollowIdeMontageDocument, state: MontageEditorState, id: String) {
    val clip = document.montage.clips.firstOrNull { it.id == id } ?: return Hint(montageText("clip_removed"))
    val session = state.session
    fun edit(change: (MontageClip) -> MontageClip) = session.editClip(id, change)

    Column(tags = listOf("insp-body")) {
        Section(montageText("section_clip")) {
            val names = state.viewer.animations.map { it.name }
            TextRow(montageText("animation"), clip.animation, completions = assetCompletions(names)) { value ->
                edit { it.copy(animation = value.trim()) }
            }
            NumberRow(montageText("start"), clip.start, min = 0f) { value -> edit { it.copy(start = value) } }
            NumberRow(montageText("length"), clip.length, min = 0.05f) { value -> edit { it.copy(length = value) } }
            NumberRow(montageText("from"), clip.from, min = 0f) { value -> edit { it.copy(from = value) } }
            NumberRow(montageText("speed"), clip.speed) { value -> edit { it.copy(speed = value) } }
            ToggleRow(
                montageText("loop"), clip.loop, hint = montageText("loop_hint")
            ) { value -> edit { it.copy(loop = value) } }
            NumberRow(
                montageText("fade_in"), clip.fadeIn, min = 0f, help = montageText("fade_hint")
            ) { value -> edit { it.copy(fadeIn = value) } }
            NumberRow(montageText("fade_out"), clip.fadeOut, min = 0f) { value -> edit { it.copy(fadeOut = value) } }
            KeyedField(
                "clip-weight", session.isWeightAnimated(id), onToggle = { session.toggleWeight(id) }) {
                FieldLabel(
                    montageText("weight") + ": " + montageText(if (session.isWeightAnimated(id)) "weight_keyed" else "weight_full"),
                    montageText("weight_hint"),
                )
            }
            TextRow(
                montageText("mask"),
                clip.mask.text(),
                completions = assetCompletions(LocalEditorBones.current),
                help = montageText("mask_hint")
            ) { value ->
                edit {
                    it.copy(
                        mask = BoneMask.of(
                            *value.split(',').map(String::trim).filter(String::isNotEmpty).toTypedArray()
                        )
                    )
                }
            }
        }
        InspectorButton(montageText("remove_clip"), tags = listOf("danger")) {
            document.edit(label = UndoLabel(montageKey("remove_clip"))) { montage -> montage.copy(clips = montage.clips.filterNot { it.id == id }) }
            state.pick = null
        }
    }
}

private fun BoneMask.text(): String = (includes + excludes.map { "!$it" }).joinToString(", ")

@Composable
private fun MontageKeyStatusBanner(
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
