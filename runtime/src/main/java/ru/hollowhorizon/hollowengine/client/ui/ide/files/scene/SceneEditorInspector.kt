package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import ru.hollowhorizon.hollowengine.common.ui.scene.*
import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.models.internal.rig.SceneGenerators
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdePrefabDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeVfxDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animation.*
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
        val path: List<String>,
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
                walk(child, depth + 1, nextTrail)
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
            eventHint = "hollowengine.gui.montage_editor.event_hint".lang,
            history = activeSession.timeline.history,
            onRemoved = { state.animations.playbackPick = null },
        )
    }
    activeSession?.audio?.selectedOwner?.let { return audioTrackInspector(activeSession, it) }
    val soundId = state.animations.audioPickId
    if (soundId != null && activeSession != null) {
        return audioInspectorTarget(activeSession, soundId) { state.animations.audioPickId = null }
    }
    val clipPickId = state.animations.clipPickId
    if (clipPickId != null && activeSession != null) {
        val sceneRoot = activeSession.currentSceneRoot() ?: state.prefabDocument.root
        val placement = activeSession.clips.clipById(clipPickId)
        val scopeRoot = placement?.resolveTargetNode(sceneRoot) ?: sceneRoot
        val bones = AnimationClipCatalog.collectAnimatableNodeNames(scopeRoot)
        return clipInspectorTarget(
            session = activeSession,
            clipId = clipPickId,
            bones = bones,
            onRemoved = { state.animations.clipPickId = null },
        )
    }

    val document = state.prefabDocument
    val vfxDocument = state.vfxDocument

    if (state.selectionCleared) return null
    val selectedAddress = state.selectedAddress
    if (selectedAddress?.isExternal == true) return participantInspector(state, selectedAddress)
    val selectedComponent = state.selectedComponent
    if (selectedComponent != null) {
        val owner = if (selectedAddress == null) document.root else document.root.resolveEditOwner(selectedAddress) ?: return null
        if (owner.component(selectedComponent) != null) {
            if (owner is SceneObject && owner.isUiNode() && owner.component(selectedComponent)?.isUiComponent() == true) return if (owner === document.root) unifiedRootInspector(state, title)
                else unifiedNodeInspector(state, owner.address)
            val compKey = "${owner.ownerAddress}/$selectedComponent"
            val editableSession = activeSession?.takeIf { state.animations.document?.readOnly != true }
            return sceneComponentInspector(
                key = compKey,
                history = document.history,
                read = {
                    document.revision
                    owner.takeUnless { it.isRemoved }?.component(selectedComponent)?.let {
                        state.animations.inspectorSpec(owner, selectedComponent, it)
                    }
                },
                owner = owner,
                fieldFocus = { path -> state.animations.focusField(owner, selectedComponent, path) },
                fieldDriven = { path -> state.animations.drivenValue(owner, selectedComponent, path) },
                fields = if (owner !is SceneObject) null else { component ->
                    SceneComponentFields(state, owner, selectedComponent, component)
                },
                headerExtra = editableSession?.let { session ->
                    {
                        val animKey = state.animations.componentKey(owner, selectedComponent)
                        val entry = session.componentEntry(animKey)
                        if (entry != null) {
                            val animated = session.isComponentEnabledAnimated(animKey)
                            KeyedField(
                                id = "scene-comp-enabled-$compKey",
                                animated = animated,
                                onToggle = { session.toggleComponentEnabled(animKey) },
                            ) {
                                ToggleRow(
                                    label = animationText("component_enabled"),
                                    checked = session.shownComponentEnabled(animKey, entry.enabled),
                                ) { enabled ->
                                    if (session.isRecording || animated) {
                                        session.editComponentEnabled(animKey, entry, enabled)
                                    } else {
                                        val currentSpec = owner.component(selectedComponent) ?: entry.spec
                                        val data = SceneComponentData.encode(currentSpec, enabled) ?: return@ToggleRow
                                        document.edit(
                                            SceneEdit.Component(
                                                owner.ownerAddress,
                                                selectedComponent,
                                                owner.editComponentData(selectedComponent, false),
                                                data,
                                            ),
                                            null,
                                        )
                                    }
                                }
                            }
                        }
                    }
                },
                footerExtra = { current ->
                    if (owner !is SceneObject) return@sceneComponentInspector
                    val childOf = current as? ChildOf ?: return@sceneComponentInspector
                    val targetAddress = childOf.targetAddress
                    val canAttach = targetAddress != null && owner.resolveAddress(targetAddress) != null
                    val relPath = PrefabOpEditor.relativePath(document.root, owner)
                    val animKey = AnimationComponentKey(relPath, selectedComponent)
                    val animEntry = editableSession?.componentEntry(animKey)
                    val isEnabled = if (editableSession != null && animEntry != null) {
                        editableSession.shownComponentEnabled(animKey, animEntry.enabled)
                    } else {
                        owner.componentEnabled(selectedComponent)
                    }
                    ChildOfKeepPoseActions(
                        idPrefix = compKey,
                        canAttach = canAttach,
                        canDetach = isEnabled,
                        onAttachKeepPose = {
                            val addr = targetAddress ?: return@ChildOfKeepPoseActions
                            if (editableSession != null && animEntry != null && editableSession.isRecording) {
                                editableSession.attachChildOfKeepingPose(owner, animKey, animEntry, addr)
                            } else {
                                val computed = ChildOfKeepPose.computeAttachOffsets(owner, addr)
                                    ?: return@ChildOfKeepPoseActions
                                val data = SceneComponentData.encode(computed, enabled = true)
                                    ?: return@ChildOfKeepPoseActions
                                document.edit(
                                    SceneEdit.Component(
                                        owner.ownerAddress,
                                        selectedComponent,
                                        owner.editComponentData(selectedComponent, false),
                                        data,
                                    ),
                                    null,
                                )
                            }
                        },
                        onDetachKeepPose = {
                            if (editableSession != null && animEntry != null && editableSession.isRecording) {
                                editableSession.detachChildOfKeepingPose(owner, animKey, animEntry)
                            } else {
                                val baked = ChildOfKeepPose.computeDetachLocalTransform(owner)
                                    ?: return@ChildOfKeepPoseActions
                                val currentSpec = owner.component(selectedComponent) ?: childOf
                                val disabledData = SceneComponentData.encode(currentSpec, enabled = false)
                                    ?: return@ChildOfKeepPoseActions
                                val beforeComp = owner.editComponentData(selectedComponent, false)
                                val beforePose = owner.editPoseData()
                                val afterPose = SceneTransformSerializer.writePose(baked)
                                document.history.begin()
                                try {
                                    document.edit(
                                        SceneEdit.Component(owner.address, selectedComponent, beforeComp, disabledData),
                                        null,
                                    )
                                    document.edit(SceneEdit.Pose(owner.address, beforePose, afterPose), null)
                                } finally {
                                    document.history.commit()
                                }
                            }
                        },
                    )
                },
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
                            owner.ownerAddress,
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
                onRename = { next ->
                    if (!live.isRemoved && live.address == address) state.relocate(live, address.withLastSegment(next)) {
                        vfxDocument.renameNode(address, next)
                    }
                },
            )
        },
    ) {
        document.revision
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
            if (live.isUiNode()) {
                SurfaceNodeSection(state, live)
                if (live.componentOfType<UiWidget>(true) != null || UiHierarchy.surfaceOf(live.parent) != null ||
                    live.components.values.all { it is UiSurface || it is ScreenProjection } &&
                    live.componentsOfType<ScreenProjection>().any { it.audience == SurfaceAudience.Owner } &&
                    live.componentsOfType<ScreenProjection>().all { it.audience == SurfaceAudience.Owner && it.influence == ViewInfluence.Unrestricted }
                ) return@CompositionLocalProvider
            } else SceneComponentMenu(state, live)
            if (!live.isSynthetic && !live.isUiNode()) {
                SceneSourceSection(
                    id = "scene-source-$key",
                    title = "hollowengine.gui.ide.objects.scene_source".lang,
                    placeholder = "hollowengine.gui.ide.objects.scene_source_placeholder".lang,
                    clearTooltip = "hollowengine.gui.ide.objects.scene_source_clear".lang,
                    current = live.sceneSource?.location.orEmpty(),
                    owner = live,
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
                val relPath = PrefabOpEditor.relativePath(document.root, live)
                val fallbackName = if (live.modelSource != null) live.poseName else live.name
                val nodeAddress = editableSession.addressFor(relPath, fallbackName)
                val hasHeld = editableSession.hasHeldBone(nodeAddress)
                Folding(state, "transform", vfxText("section_transform"), VfxIcons.TRANSFORM) {
                    AnimationKeyStatusBanner(
                        isRecording = editableSession.isRecording,
                        hasHeld = hasHeld,
                        time = editableSession.time,
                        onKeyNow = { editableSession.keyPicked(relPath, null) },
                    )
                    PoseParts.forEach { property ->
                        key(property) {
                            val animated = editableSession.isBoneAnimated(nodeAddress, property)
                            val drivenByTimeline = editableSession.isRecording || animated || hasHeld
                            KeyedField(
                                id = "scene-bone-$key-${property.name}",
                                animated = animated,
                                onToggle = { editableSession.toggleBone(nodeAddress, property) },
                            ) {
                                if (drivenByTimeline) {
                                    Vec3Row(
                                        animationText("bone_${property.name.lowercase()}"),
                                        editableSession.boneValue(nodeAddress, property),
                                        "scene-bone-$key-${property.name}",
                                        step = if (property == NodeTrackProperty.ROTATION) 1.0 else null,
                                        uniformLockable = property == NodeTrackProperty.SCALE,
                                    ) { value ->
                                        editableSession.editBone(nodeAddress, property, value)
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

                                    NodeTrackProperty.ROTATION -> SceneRotationRow(live) {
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
                        animated = editableSession.isBoneAnimated(nodeAddress, NodeTrackProperty.ENABLED),
                        onToggle = { editableSession.toggleBone(nodeAddress, NodeTrackProperty.ENABLED) },
                    ) {
                        ToggleRow(animationText("bone_enabled"), editableSession.isBoneShown(nodeAddress, live.enabled)) { enabled ->
                            state.setNodeEnabled(address, enabled)
                        }
                    }
                }
            } else {
                Folding(state, "transform", vfxText("section_transform"), VfxIcons.TRANSFORM) {
                    VfxFloat3Row(vfxText("position"), liveTransform.position, "position") {
                        vfxDocument.editNodePose(address, liveTransform.copy(position = it), mergeKey = "pose-pos:$key")
                    }
                    SceneRotationRow(live) {
                        vfxDocument.editNodePose(address, liveTransform.copy(rotation = it), mergeKey = "pose-rot:$key")
                    }
                    VfxScaleRow(vfxText("scale"), liveTransform.scale, key = key, property = "scale") {
                        vfxDocument.editNodePose(address, liveTransform.copy(scale = it), mergeKey = "pose-scale:$key")
                    }
                }
            }

            if (liveSpec != null) {
                Box(tags = listOf("insp-divider"))
                if (liveSpec is VfxEmitterSpec && settingsId != null) {
                    EmitterSwitch(state, live, settingsId, editableSession)
                }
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
        state.animations.embedded?.RootInspector()
        if (state.animations.canMoveScene) SceneMotionInspector(state, checkNotNull(state.animations.session))
        if (!state.isVfxFile && !state.animations.hasPrimary) PrefabPlacementInspector(state)
        if (document.root.isUiNode()) {
            SurfaceNodeSection(state, document.root)
            if (diagnostics.isNotEmpty()) DiagnosticsSection(rootId, document, diagnostics)
            return@InspectorTarget
        }
        SceneComponentMenu(state, document.root)
        SceneSourceSection(
            id = "$rootId/base",
            title = "hollowengine.gui.ide.objects.prefab_base".lang,
            placeholder = "hollowengine.gui.ide.objects.prefab_base_placeholder".lang,
            clearTooltip = "hollowengine.gui.ide.objects.prefab_base_clear".lang,
            current = document.prefab.base.orEmpty(),
            baseType = document.prefab.ownerType,
            owner = document.root,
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
        if (generators.isNotEmpty() && document.prefab.ownerType == PrefabOwner.OBJECT) {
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
    onPick: (List<String>) -> Unit,
) {
    var query by remember(id) { mutableStateOf("") }
    val sceneChanges = root.scene.onChanged.observe { it !is SceneChangedEvent.Transform }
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

private fun countVfxNodes(root: SceneObject): Int = root.children.sumOf { 1 + countVfxNodes(it) }

private fun countVfxExpressions(root: SceneObject): Int {
    val own = root.components.values.filterIsInstance<VfxNodeSpec>().sumOf { it.expressions().size }
    return own + root.children.sumOf { countVfxExpressions(it) }
}
