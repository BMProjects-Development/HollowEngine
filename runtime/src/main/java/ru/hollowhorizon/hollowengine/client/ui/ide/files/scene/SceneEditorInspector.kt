package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.*
import kotlinx.serialization.json.JsonObject
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.models.internal.rig.SceneGenerators
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdePrefabDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeVfxDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.*
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.PreviewDataSection
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.playbackInspectorTarget
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui.hasInspectableSelection
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.rl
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
    val document = state.prefabDocument
    val vfxDocument = state.vfxDocument

    if (state.hasVfxTimeline && state.session.timeline.hasInspectableSelection()) return null
    state.playbackPick?.takeIf { state.hasVfxTimeline }?.let { pick ->
        return playbackInspectorTarget(
            lanes = state.session.playback,
            pick = pick,
            conditions = VfxExpressionEditing,
            eventHint = vfxText("event_hint"),
            onRemoved = { state.playbackPick = null },
        )
    }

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
                    owner.takeUnless { it.isRemoved }?.component(selectedComponent)
                },
                owner = owner,
            ) { updated ->
                val data = SceneComponentData.encode(updated, owner.componentEnabled(selectedComponent))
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
    val icon = initialSpec?.let(::componentIcon) ?: initial?.let(WorldObjectParts::nodeIcon) ?: PartIcons.BONE
    val subtitle = initialSpec?.let(::componentLabel)

    return InspectorTarget(
        id = "scene-node-$key",
        title = initial?.let(WorldObjectParts::nodeLabel) ?: key,
        subtitle = subtitle,
        icon = icon,
        history = document.history,
    ) {
        document.revision
        val live = vfxDocument.node(address) ?: return@InspectorTarget
        val liveSpec = VfxBranch.surfaceSpec(live)
        val siblings = live.parent?.children.orEmpty().filter { it.isPersistent }
        val canRename = vfxDocument.canEditStructure(address)
        val adapter = remember(vfxDocument, address) { SceneVfxNodeAdapter(vfxDocument, address, key) }

        CompositionLocalProvider(
            LocalInspectorSceneOwner provides live,
            LocalVfxFieldFocus provides { property -> state.focusProperty(address, property) },
            LocalVfxDriven provides if (state.hasVfxTimeline) vfxDrivenLookup(vfxDocument, state, address) else { { null } },
        ) {
            Column(tags = listOf("insp-body")) {
                NodeHead(
                    name = live.name,
                    enabled = live.persistedNodeEnabled,
                    canRename = canRename,
                    rendererBadge = liveSpec is VfxParticleRendererSpec,
                    underEmitter = live.parent?.let { VfxBranch.settings(it) is VfxEmitterSpec } == true,
                    siblingNames = siblings.filter { it !== live }.mapTo(HashSet()) { it.name },
                    fieldKey = key,
                    onEnabled = { next ->
                        if (state.hasVfxTimeline) vfxDocument.setNodeEnabled(address, next)
                        else document.edit(SceneEdit.Enable(address, live.persistedNodeEnabled, next))
                    },
                    onRename = { next ->
                        if (state.hasVfxTimeline) vfxDocument.renameNode(address, next)
                        else document.edit(SceneEdit.Rename(address, live.name, next))
                    },
                )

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
                }

                if (state.hasVfxTimeline) {
                    val liveTransform = VfxBranch.nodeTransform(live)
                    Folding(state, "transform", vfxText("section_transform"), VfxIcons.TRANSFORM) {
                        VfxFloat3Row(vfxText("position"), liveTransform.position, VfxProperty.POSITION) {
                            vfxDocument.editNodePose(address, liveTransform.copy(position = it), mergeKey = "pose-pos:$key")
                        }
                        VfxFloat3Row(vfxText("rotation"), liveTransform.rotation, VfxProperty.ROTATION, step = 1.0) {
                            vfxDocument.editNodePose(address, liveTransform.copy(rotation = it), mergeKey = "pose-rot:$key")
                        }
                        VfxFloat3Row(vfxText("scale"), liveTransform.scale, VfxProperty.SCALE) {
                            vfxDocument.editNodePose(address, liveTransform.copy(scale = it), mergeKey = "pose-scale:$key")
                        }
                    }
                } else {
                    val pose = if (live.modelSource == null) live.localTransform else live.restTransform
                    val serializer = SceneTransformSerializer
                    val json = ComponentJson.format.encodeToJsonElement(serializer, pose) as JsonObject
                    AutoFields("hollowengine:transform".rl, serializer.descriptor, json, "$key/pose") { changed ->
                        val transform = runCatching {
                            ComponentJson.format.decodeFromJsonElement(serializer, changed)
                        }.getOrNull()
                        val normalized = transform?.copyValidatedPoseTo(TrsTransformF())
                            ?: return@AutoFields
                        document.edit(
                            SceneEdit.Pose(live.address, live.editPoseData(), SceneTreeData.writePose(normalized)),
                            "$key/pose",
                        )
                    }
                }

                if (liveSpec != null) {
                    val underEmitter = live.parent?.let { VfxBranch.settings(it) is VfxEmitterSpec } == true
                    VfxNodeSpecFields(adapter, state, liveSpec, underEmitter = underEmitter)
                }
            }
        }
    }
}

private fun unifiedRootInspector(state: SceneEditorState, title: String): InspectorTarget {
    val document = state.prefabDocument
    val vfxDocument = state.vfxDocument
    val rootId = document.root.address.toString()
    val icon = if (state.isVfxFile) VfxIcons.EFFECT else PartIcons.BONE

    return InspectorTarget(rootId, title, icon, history = document.history) {
        document.revision
        val diagnostics = document.diagnostics
        Column(tags = listOf("insp-body")) {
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
                DiagnosticsSection(rootId, document, diagnostics)
            }

            if (state.hasVfxTimeline) {
                val timeline = vfxDocument.timelineSpec()
                Folding(state, "timeline", vfxText("section_timeline"), VfxIcons.TIMELINE) {
                    VfxNumberRow(
                        vfxText("timeline_duration"),
                        timeline.duration,
                        vfxText("timeline_duration_hint"),
                        min = 0.1f,
                    ) { duration ->
                        vfxDocument.editTimeline { it.copy(duration = duration) }
                    }
                    ToggleRow(vfxText("timeline_loop"), timeline.loop) { loop ->
                        vfxDocument.editTimeline { it.copy(loop = loop) }
                    }
                }
                PreviewDataSection(state.playbackPreview)
                Folding(state, "stats", vfxText("section_stats"), VfxIcons.STATS) {
                    Readonly(vfxText("nodes"), countVfxNodes(document.root).toString())
                    Readonly(vfxText("expressions"), VfxBranch.expressions(document.root).size.toString())
                }
            }

            val generators = SceneGenerators.all
            if (generators.isNotEmpty()) {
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
    val targets = remember(root, root.scene.revision) { BrokenOpRebindPicker.collectTargets(root) }
    val matches = remember(targets, query) {
        if (query.isBlank()) targets
        else targets.filter {
            it.displayName.contains(query, ignoreCase = true) ||
                it.pathLabel.contains(query, ignoreCase = true)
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
                            modifier = Modifier.input(hoverable = true, clickable = true)
                                .cursor(UiCursorShape.HAND)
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
    private val document: HollowIdeVfxDocument,
    private val address: SceneAddress,
    override val fieldKey: String,
) : VfxNodeEditing {
    override val history get() = document.history
    override fun beginGesture() = document.beginGesture()
    override fun endGesture() = document.endGesture()
    override fun editSpec(spec: VfxNodeSpec, mergeKey: String?, label: UndoLabel?) =
        document.editNodeSpec(address, spec, mergeKey = mergeKey, label = label)

    override fun beamTargets(): List<Pair<SceneAddress, String>> {
        val exclude = document.node(address)
        return collectVfxBeamTargets(document.root, exclude = exclude)
    }
}

private fun countVfxNodes(root: SceneObject): Int =
    VfxBranch.children(root).sumOf { 1 + countVfxNodes(it) }
