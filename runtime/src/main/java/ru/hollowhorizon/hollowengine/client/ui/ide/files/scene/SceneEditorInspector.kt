package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.models.internal.rig.SceneGenerators
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdePrefabDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeVfxDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.PrefabOpEditor
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animator.AnimationExpressionEditing
import ru.hollowhorizon.hollowengine.client.ui.ide.files.montage.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.*
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.PreviewDataSection
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.playbackInspectorTarget
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui.hasInspectableSelection
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.animation.NodeTrackProperty
import ru.hollowhorizon.hollowengine.common.models.modelSource
import ru.hollowhorizon.hollowengine.common.models.poseName
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.vfx.*

/** Collects persistent non-synthetic targets inside an open prefab for rebinding broken operations. */
internal object BrokenOpRebindPicker {
    internal data class Target(
        val path: List<ScenePathSegment>,
        val displayName: String,
        val pathLabel: String,
        val depth: Int,
        val icon: String,
    )

    fun collectTargets(root: SceneObject): List<Target> {
        val result = ArrayList<Target>()
        fun walk(node: SceneObject, depth: Int, trail: List<String>) {
            if (node.isRemoved || node.isSynthetic) return
            val label = WorldObjectParts.nodeLabel(node)
            val nextTrail = trail + label
            result += Target(
                path = PrefabOpEditor.relativePath(root, node),
                displayName = label,
                pathLabel = nextTrail.joinToString(" / "),
                depth = depth,
                icon = WorldObjectParts.nodeIcon(node),
            )
            for (child in node.children) {
                if (child.isPersistent) walk(child, depth + 1, nextTrail)
            }
        }
        walk(root, 0, emptyList())
        return result
    }
}

internal fun sceneEditorInspectorTarget(state: SceneEditorState, title: String): InspectorTarget? {
    val activeSession = state.animations.session
    if (activeSession?.timeline?.hasInspectableSelection() == true) return null
    val playbackPick = state.animations.playbackPick
    if (playbackPick != null && activeSession != null) {
        return playbackInspectorTarget(
            lanes = activeSession.playback,
            pick = playbackPick,
            conditions = AnimationExpressionEditing,
            eventHint = "hollowengine.gui.montage_editor.event_hint".lang,
            history = activeSession.timeline.history,
            onRemoved = { state.animations.playbackPick = null },
        )
    }
    val clipPickId = state.animations.clipPickId
    if (clipPickId != null && activeSession != null) {
        val sceneRoot = activeSession.currentSceneRoot() ?: state.prefabDocument.root
        val placement = activeSession.clipById(clipPickId)
        val scopeRoot = placement?.path?.takeIf { it.isNotEmpty() }?.let(sceneRoot::resolveRelative) ?: sceneRoot
        val bones = MontageClipCatalog.collectAnimatableNodeNames(scopeRoot)
        return clipInspectorTarget(
            session = activeSession,
            clipId = clipPickId,
            bones = bones,
            onRemoved = { state.animations.clipPickId = null },
        )
    }

    val document = state.prefabDocument
    val vfxDocument = state.vfxDocument

    val selectedAddress = state.selectedAddress
    val selectedComponent = state.selectedComponent
    if (selectedComponent != null) {
        val owner = selectedAddress?.let(vfxDocument::node) ?: document.root
        if (owner.component(selectedComponent) != null) {
            val compKey = "${owner.address}/$selectedComponent"
            return sceneComponentInspector(
                key = compKey,
                history = document.history,
                read = {
                    document.revision
                    state.animations.document?.revision
                    owner.takeUnless { it.isRemoved }?.component(selectedComponent)
                },
                owner = owner,
                fieldFocus = { path -> state.animations.focusField(owner, selectedComponent, path) },
                fieldDriven = { path -> state.animations.drivenValue(owner, selectedComponent, path) },
            ) { updated ->
                val resolved =
                    when (val result = state.animations.recordSpecEditIfRecording(owner, selectedComponent, updated)) {
                        SceneAnimationHost.SpecRecordResult.HandledByAnimation -> return@sceneComponentInspector
                        is SceneAnimationHost.SpecRecordResult.ApplyToPrefab -> result.spec
                    }
                val data = SceneComponentData.encode(resolved, owner.componentEnabled(selectedComponent))
                if (data != null) {
                    document.edit(
                        SceneEdit.Component(
                            owner.address,
                            selectedComponent,
                            owner.editComponentData(selectedComponent, false),
                            data,
                        ),
                        "$compKey/value",
                    )
                }
            }
        }
    }

    if (selectedAddress != null && vfxDocument.node(selectedAddress) != null) {
        return unifiedNodeInspector(state, selectedAddress)
    }

    return unifiedRootInspector(state, title)
}

private fun unifiedNodeInspector(state: SceneEditorState, address: SceneAddress): InspectorTarget {
    val document = state.prefabDocument
    val vfxDocument = state.vfxDocument
    val initial = vfxDocument.node(address)
    val initialSpec = initial?.let(VfxBranch::surfaceSpec)
    val key = address.keyString()
    val icon = initialSpec?.let(::componentIcon) ?: initial?.let(WorldObjectParts::nodeIcon) ?: PartIcons.NODE
    val subtitle = initialSpec?.let(::componentLabel)

    return InspectorTarget(
        id = "scene-node-$key",
        title = initial?.let(WorldObjectParts::nodeLabel) ?: key,
        subtitle = subtitle,
        icon = icon,
        history = document.history,
        headerContent = {
            document.revision
            val live = vfxDocument.node(address) ?: return@InspectorTarget
            val liveSpec = VfxBranch.surfaceSpec(live)
            val liveIcon = liveSpec?.let(::componentIcon) ?: WorldObjectParts.nodeIcon(live)
            val liveSubtitle = liveSpec?.let(::componentLabel)
            NodeHead(
                name = live.name,
                enabled = state.nodeEnabled(live),
                canRename = vfxDocument.canEditStructure(address),
                rendererBadge = liveSpec is VfxParticleRendererSpec,
                underEmitter = live.parent?.let { VfxBranch.settings(it) is VfxEmitterSpec } == true,
                fieldKey = key,
                icon = liveIcon,
                subtitle = liveSubtitle,
                onEnabled = { next -> state.setNodeEnabled(address, next) },
                onRename = { next -> vfxDocument.renameNode(address, next) },
            )
        },
    ) {
        document.revision
        state.animations.document?.revision
        val live = vfxDocument.node(address) ?: return@InspectorTarget
        val liveSpec = VfxBranch.surfaceSpec(live)
        val settingsId = VfxBranch.settingsBinding(live)
        val adapter = remember(state, vfxDocument, address) { SceneVfxNodeAdapter(state, vfxDocument, address, key) }

        CompositionLocalProvider(
            LocalInspectorSceneOwner provides live,
            LocalInspectorAssetPath provides state.assetPath.takeIf(String::isNotBlank),
            LocalVfxFieldFocus provides { path ->
                if (settingsId != null) state.animations.focusField(
                    live,
                    settingsId,
                    path
                )
            },
            LocalVfxDriven provides { path -> settingsId?.let { state.animations.drivenValue(live, it, path) } },
        ) {
            if (!live.isSynthetic) {
                SceneSourceSection(
                    id = "scene-source-$key",
                    title = "hollowengine.gui.ide.objects.scene_source".lang,
                    placeholder = "hollowengine.gui.ide.objects.scene_source_placeholder".lang,
                    clearTooltip = "hollowengine.gui.ide.objects.scene_source_clear".lang,
                    current = live.sceneSource?.location.orEmpty(),
                    canUse = { path -> !live.hasSourceCycle(SceneSource(path)) },
                ) { next ->
                    val nextSource = next?.let(::SceneSource)
                    if (live.sceneSource != nextSource) {
                        document.edit(SceneEdit.Source(live.address, live.sceneSource, nextSource), null)
                    }
                }
                Box(tags = listOf("insp-divider"))
            }

            val editableSession = state.animations.session?.takeIf {
                state.animations.document?.readOnly != true && live !== document.root
            }
            val liveTransform = VfxBranch.nodeTransform(live)
            if (editableSession != null) {
                editableSession.timeline.currentTime
                editableSession.timeline.keysRevision
                val relPath = PrefabOpEditor.relativePath(document.root, live)
                val fallbackName = if (live.modelSource != null) live.poseName else live.name
                val nodeKey = editableSession.nodeKeyFor(relPath, fallbackName)
                val hasHeld = editableSession.hasHeldBone(nodeKey)
                Folding(state, "transform", vfxText("section_transform"), VfxIcons.TRANSFORM) {
                    MontageKeyStatusBanner(
                        isRecording = editableSession.isRecording,
                        hasHeld = hasHeld,
                        time = editableSession.time,
                        onKeyNow = { editableSession.keyPicked(relPath, null) },
                    )
                    PoseParts.forEach { property ->
                        key(property) {
                            val animated = editableSession.isBoneAnimated(nodeKey, property)
                            val drivenByTimeline = editableSession.isRecording || animated || hasHeld
                            KeyedField(
                                id = "scene-bone-$key-${property.name}",
                                animated = animated,
                                onToggle = { editableSession.toggleBone(nodeKey, property) },
                            ) {
                                if (drivenByTimeline) {
                                    Vec3Row(
                                        montageText("bone_${property.name.lowercase()}"),
                                        editableSession.boneValue(nodeKey, property),
                                        "scene-bone-$key-${property.name}",
                                        step = if (property == NodeTrackProperty.ROTATION) 1.0 else null,
                                        uniformLockable = property == NodeTrackProperty.SCALE,
                                    ) { value ->
                                        editableSession.editBone(nodeKey, property, value)
                                    }
                                } else when (property) {
                                    NodeTrackProperty.POSITION -> VfxFloat3Row(
                                        vfxText("position"),
                                        liveTransform.position,
                                        "position"
                                    ) {
                                        vfxDocument.editNodePose(
                                            address,
                                            liveTransform.copy(position = it),
                                            mergeKey = "pose-pos:$key"
                                        )
                                    }

                                    NodeTrackProperty.ROTATION -> VfxFloat3Row(
                                        vfxText("rotation"),
                                        liveTransform.rotation,
                                        "rotation",
                                        step = 1.0
                                    ) {
                                        vfxDocument.editNodePose(
                                            address,
                                            liveTransform.copy(rotation = it),
                                            mergeKey = "pose-rot:$key"
                                        )
                                    }

                                    NodeTrackProperty.SCALE -> VfxScaleRow(
                                        vfxText("scale"),
                                        liveTransform.scale,
                                        key = key,
                                        property = "scale"
                                    ) {
                                        vfxDocument.editNodePose(
                                            address,
                                            liveTransform.copy(scale = it),
                                            mergeKey = "pose-scale:$key"
                                        )
                                    }

                                    else -> Unit
                                }
                            }
                        }
                    }
                    KeyedField(
                        id = "scene-bone-$key-enabled",
                        animated = editableSession.isBoneAnimated(nodeKey, NodeTrackProperty.ENABLED),
                        onToggle = { editableSession.toggleBone(nodeKey, NodeTrackProperty.ENABLED) },
                    ) {
                        ToggleRow(montageText("bone_enabled"), editableSession.isBoneShown(nodeKey)) { enabled ->
                            editableSession.editBoneShown(nodeKey, enabled)
                        }
                    }
                }
            } else {
                Folding(state, "transform", vfxText("section_transform"), VfxIcons.TRANSFORM) {
                    VfxFloat3Row(vfxText("position"), liveTransform.position, "position") {
                        vfxDocument.editNodePose(address, liveTransform.copy(position = it), mergeKey = "pose-pos:$key")
                    }
                    VfxFloat3Row(vfxText("rotation"), liveTransform.rotation, "rotation", step = 1.0) {
                        vfxDocument.editNodePose(address, liveTransform.copy(rotation = it), mergeKey = "pose-rot:$key")
                    }
                    VfxScaleRow(vfxText("scale"), liveTransform.scale, key = key, property = "scale") {
                        vfxDocument.editNodePose(address, liveTransform.copy(scale = it), mergeKey = "pose-scale:$key")
                    }
                }
            }

            if (liveSpec != null) {
                Box(tags = listOf("insp-divider"))
                val underEmitter = live.parent?.let { VfxBranch.settings(it) is VfxEmitterSpec } == true
                VfxNodeSpecFields(adapter, state, liveSpec, underEmitter = underEmitter)
            }
        }
    }
}

private fun unifiedRootInspector(state: SceneEditorState, title: String): InspectorTarget {
    val document = state.prefabDocument
    val rootId = document.root.address.toString()
    val icon = if (state.isVfxFile) VfxIcons.EFFECT else WorldObjectParts.nodeIcon(document.root)

    return InspectorTarget(rootId, title, icon, history = document.history) {
        document.revision
        val diagnostics = document.diagnostics
        SceneSourceSection(
            id = "$rootId/base",
            title = "hollowengine.gui.ide.objects.prefab_base".lang,
            placeholder = "hollowengine.gui.ide.objects.prefab_base_placeholder".lang,
            clearTooltip = "hollowengine.gui.ide.objects.prefab_base_clear".lang,
            current = document.prefab.base.orEmpty(),
            canUse = { path -> !document.root.hasSourceCycle(SceneSource(path)) },
        ) { next ->
            document.setBase(next)
        }

        if (diagnostics.isNotEmpty()) {
            Box(tags = listOf("insp-divider"))
            DiagnosticsSection(rootId, document, diagnostics)
        }

        if (state.hasLivePreview) {
            Box(tags = listOf("insp-divider"))
            PreviewDataSection(state.playbackPreview)
            Folding(state, "stats", vfxText("section_stats"), VfxIcons.STATS) {
                Readonly(vfxText("nodes"), countVfxNodes(document.root).toString())
                Readonly(vfxText("expressions"), countVfxExpressions(document.root).toString())
            }
        }

        val generators = SceneGenerators.all
        if (generators.isNotEmpty()) {
            Box(tags = listOf("insp-divider"))
            Section("hollowengine.gui.rig_editor.generate".lang, id = "$rootId-generate") {
                for (entry in generators) {
                    InspectorButton(
                        label = entry.titleKey.lang,
                        modifier = Modifier.size(100.percent, 24.px),
                    ) {
                        val generated = entry.generator.generate(document.root)
                        if (generated.isNotEmpty()) document.applyGenerated(generated)
                    }
                }
            }
        }
    }
}

@Composable
private fun DiagnosticsSection(
    rootId: String,
    document: HollowIdePrefabDocument,
    diagnostics: List<PrefabDiagnostic>,
) {
    Section(
        "hollowengine.gui.ide.objects.prefab_diagnostics".lang(diagnostics.size),
        id = "$rootId-diagnostics",
    ) {
        diagnostics.forEachIndexed { index, diagnostic ->
            var rebindOpen by remember(diagnostic) { mutableStateOf(false) }
            var rebindAnchor by remember(diagnostic) { mutableStateOf(UiRect.Zero) }
            Row(id = "$rootId/diag-$index", tags = listOf("insp-input-row")) {
                Text(
                    if (diagnostic.prefabId == "<editor>") diagnostic.message
                    else "${diagnostic.prefabId}: ${diagnostic.message}",
                    tags = listOf("insp-hint", "warning"),
                    modifier = Modifier.size(0.px, UiLength.Fit).grow(1f),
                )
                if (document.ownsBrokenOp(diagnostic)) {
                    if (diagnostic.kind == PrefabDiagnosticKind.MISSING_TARGET_NODE) {
                        Box(modifier = Modifier.onPlaced { rebindAnchor = it }) {
                            InspectorIconButton(
                                PartIcons.ATTACHMENT,
                                "hollowengine.gui.ide.objects.prefab_rebind_broken_op".lang,
                                id = "$rootId/diag-$index-rebind",
                                tags = listOf("insp-pick-button"),
                            ) {
                                rebindOpen = !rebindOpen
                            }
                        }
                    }
                    InspectorIconButton(
                        InspectorIcons.REMOVE,
                        "hollowengine.gui.ide.objects.prefab_remove_broken_op".lang,
                        id = "$rootId/diag-$index-remove",
                        tags = listOf("insp-pick-button"),
                    ) {
                        document.removeBrokenOp(diagnostic)
                    }
                }
            }
            if (rebindOpen) {
                RebindTargetPopup(
                    anchor = rebindAnchor,
                    id = "$rootId/diag-$index-rebind-popup",
                    root = document.root,
                    onDismiss = { rebindOpen = false },
                ) { targetPath ->
                    rebindOpen = false
                    document.rebindBrokenOp(diagnostic, targetPath)
                }
            }
        }
    }
}

@Composable
private fun RebindTargetPopup(
    anchor: UiRect,
    id: String,
    root: SceneObject,
    onDismiss: () -> Unit,
    onPick: (List<ScenePathSegment>) -> Unit,
) {
    var query by remember(id) { mutableStateOf("") }
    val sceneChanges = root.scene.onChanged.observe { it.kind != SceneChangedEvent.Kind.TRANSFORM }
    val targets = remember(root, sceneChanges) { BrokenOpRebindPicker.collectTargets(root) }
    val matches = remember(targets, query) {
        if (query.isBlank()) targets
        else targets.filter {
            it.displayName.contains(query, ignoreCase = true) || it.pathLabel.contains(query, ignoreCase = true)
        }
    }

    Popup(
        anchorBounds = anchor,
        id = id,
        tags = listOf("dropdown-popup", "insp-bone-popup"),
        onDismiss = onDismiss,
    ) {
        TextField(
            value = query,
            id = "$id-search",
            placeholder = "hollowengine.gui.ide.objects.prefab_rebind_search".lang,
            fontSize = 9f,
            onChange = { query = it },
            tags = listOf("insp-input"),
            modifier = Modifier.size(100.percent, 22.px),
        )
        Column(
            tags = listOf("insp-bone-list"),
            modifier = Modifier.scrollable(horizontal = false),
        ) {
            if (matches.isEmpty()) {
                Text("hollowengine.gui.ide.objects.prefab_rebind_no_nodes".lang, tags = listOf("insp-hint"))
            } else {
                matches.forEachIndexed { index, option ->
                    key("$index-${option.pathLabel}") {
                        Row(
                            id = "$id-opt-$index",
                            tags = listOf("dropdown-item"),
                            modifier = Modifier.input(hoverable = true, clickable = true).cursor(UiCursorShape.HAND)
                                .alignItems(vertical = UiAlign.CENTER)
                                .padding((6 + (if (query.isBlank()) option.depth else 0) * 10).px, 0.px, 6.px, 0.px)
                                .onClick { event ->
                                    onPick(option.path)
                                    event.consume()
                                },
                        ) {
                            Image(option.icon, modifier = Modifier.size(11.px, 11.px).padding(0.px, 0.px, 4.px, 0.px))
                            Text(
                                if (query.isBlank()) option.displayName else option.pathLabel,
                                tags = listOf("dropdown-item-label"),
                            )
                        }
                    }
                }
            }
        }
    }
}

private class SceneVfxNodeAdapter(
    private val state: SceneEditorState,
    private val document: HollowIdeVfxDocument,
    private val address: SceneAddress,
    override val fieldKey: String,
) : VfxNodeEditing {
    override val history get() = document.history
    override fun beginGesture() = document.beginGesture()
    override fun endGesture() = document.endGesture()
    override fun editSpec(spec: VfxNodeSpec, mergeKey: String?, label: UndoLabel?) {
        val live = document.node(address)
        val settingsId = live?.let(VfxBranch::settingsBinding)
        val resolved = if (live != null && settingsId != null) {
            when (val result = state.animations.recordSpecEditIfRecording(live, settingsId, spec)) {
                SceneAnimationHost.SpecRecordResult.HandledByAnimation -> return
                is SceneAnimationHost.SpecRecordResult.ApplyToPrefab -> result.spec as? VfxNodeSpec ?: spec
            }
        } else {
            spec
        }
        document.editNodeSpec(address, resolved, mergeKey = mergeKey, label = label)
    }

    override fun beamTargets(): List<Pair<SceneAddress, String>> {
        val exclude = document.node(address)
        return collectVfxBeamTargets(document.root, exclude = exclude)
    }
}

private fun countVfxNodes(root: SceneObject): Int = VfxBranch.children(root).sumOf { 1 + countVfxNodes(it) }

private fun countVfxExpressions(root: SceneObject): Int {
    val own = root.components.values.filterIsInstance<VfxNodeSpec>().sumOf { it.expressions().size }
    return own + VfxBranch.children(root).sumOf { countVfxExpressions(it) }
}
