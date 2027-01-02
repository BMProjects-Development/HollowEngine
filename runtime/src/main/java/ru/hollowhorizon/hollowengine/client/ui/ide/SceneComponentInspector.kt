package ru.hollowhorizon.hollowengine.client.ui.ide

import androidx.compose.runtime.*
import java.util.UUID
import kotlin.reflect.KClass
import com.mojang.blaze3d.systems.RenderSystem
import kotlinx.serialization.ExperimentalSerializationApi
import ru.hollowhorizon.hollowengine.client.history.UndoHistory
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.scene.findEnclosingModelMount
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.entity.ComponentEditors
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.media.VideoPlayerComponent
import ru.hollowhorizon.hollowengine.common.models.MaterialInstance
import ru.hollowhorizon.hollowengine.common.models.poseName
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.eulerDegreesXyz
import ru.hollowhorizon.hollowengine.common.utils.math.eulerRotationXyz
import ru.hollowhorizon.hollowengine.common.vfx.*
import ru.hollowhorizon.hollowengine.generated.Lang

internal fun Any.materialInstanceName(): String? = when (this) {
    is MaterialInstance -> name
    is ComponentConfig if isType<MaterialInstance>() -> this[MaterialInstance::name.name] as? String
    else -> null
}

internal fun componentLabel(value: Any, owner: ComponentOwner? = (value as? Component)?.ownerOrNull): String {
    value.driverOutput()?.takeIf { it.property.isNotBlank() }?.let {
        return it.label(owner)
    }
    value.materialInstanceName()?.takeIf(String::isNotBlank)?.let { return it }
    val type = ComponentRegistry.typeOf(value)
    val title = type?.let { ComponentLabels.componentName(it.id, it.codec.descriptor) }
        ?: value::class.simpleName.orEmpty()
    val video = when (value) {
        is VideoPlayerComponent -> value.source
        is ComponentConfig if value.isType<VideoPlayerComponent>() -> value[VideoPlayerComponent::source]
        else -> null
    }
    val file = video?.substringBefore('?')?.substringBefore('#')?.substringAfterLast('/')?.substringAfterLast('\\')
    return if (file.isNullOrBlank()) title else "$title ($file)"
}

internal fun componentIcon(type: KClass<out Component>): String =
    ComponentRegistry.ofOrNull(type)?.codec?.descriptor?.let(ComponentLabels::componentIcon) ?: PartIcons.ATTACHMENT

internal fun componentIcon(value: Any): String {
    val codec = ComponentRegistry.typeOf(value)?.codec
    return codec?.descriptor?.let(ComponentLabels::componentIcon) ?: PartIcons.ATTACHMENT
}

internal fun sceneComponentChoices(owner: ComponentOwner, syncOnly: Boolean): List<ComponentType<*>> =
    ComponentRegistry.mapNotNull { holder ->
        val type = holder.value
        if (syncOnly && !type.synced || ComponentLabels.isHidden(type.codec.descriptor) ||
            VfxBranch.requiresOwnNode(type.type) || !owner.canOfferInEditor(type)
        ) {
            return@mapNotNull null
        }
        type
    }

internal fun sceneComponentInspector(
    key: String, history: UndoHistory,
    read: () -> Any?,
    owner: ComponentOwner? = null,
    syncOnly: Boolean = false,
    driverId: UUID? = null,
    openDriver: OpenDriver? = null,
    fieldFocus: (String) -> Unit = {},
    fieldDriven: (String) -> VfxDrivenValue? = { null },
    headerExtra: (@Composable () -> Unit)? = null,
    fields: (@Composable (ComponentConfig) -> Unit)? = null,
    footerExtra: (@Composable (ComponentConfig) -> Unit)? = null,
    change: (ComponentConfig) -> Unit,
): InspectorTarget? {
    val value = read() ?: return null
    val descriptor = ComponentRegistry.typeOf(value) ?: return null
    val serializer = if (syncOnly) descriptor.syncCodec else descriptor.codec
    return InspectorTarget(key, componentLabel(value, owner), componentIcon(value), history = history) {
        val current = when (val input = read()) {
            is ComponentConfig -> input
            is Component -> ComponentConfig.snapshot(input, syncOnly)
            else -> return@InspectorTarget
        }
        val menu = driverMenu(owner, driverId, current, openDriver)
        if (current.isType<VfxNodeSpec>() && (fields == null || ComponentEditors.sceneEditor(current) == null)) {
            val state = remember { VfxInspectorState() }
            DisposableEffect(state) {
                onDispose {
                    val previous = state.materialPreview.detach()
                    RenderSystem.recordRenderCall { previous.close() }
                }
            }
            val underEmitter = (owner as? SceneObject)?.isTemplate == true
            val editing = remember(key, owner, history, change) {
                SceneVfxNodeEditing(key, owner as? SceneObject, history, change)
            }
            CompositionLocalProvider(
                LocalInspectorSceneOwner provides owner, LocalDriverMenu provides menu,
                LocalVfxFieldFocus provides fieldFocus,
                LocalVfxDriven provides fieldDriven,
            ) {
                VfxNodeSpecFields(editing, state, current, underEmitter = underEmitter)
            }
            return@InspectorTarget
        }
        val bones = editorBonesFor(owner as? SceneObject)
        CompositionLocalProvider(
            LocalInspectorSceneOwner provides owner, LocalDriverMenu provides menu,
            LocalEditorBones provides bones,
            LocalVfxFieldFocus provides fieldFocus,
            LocalVfxDriven provides fieldDriven,
        ) {
            Column(tags = listOf("insp-section")) {
                ComponentLabels.componentDescription(serializer.descriptor)?.let { Hint(it) }
                ComponentAvailabilityHint(current)
                headerExtra?.invoke()
                if (fields != null) {
                    fields(current)
                } else {
                    AutoFields(descriptor.id, serializer.descriptor, current, "/$key", allowReset = !syncOnly,
                        componentId = owner?.let { (value as? Component)?.idOn(it) }, onChange = change)
                }
                footerExtra?.invoke(current)
            }
        }
    }
}

/** Shared Attach/Detach (Keep Pose) action row for [ChildOf] constraint inspectors. */
@Composable
internal fun ChildOfKeepPoseActions(
    idPrefix: String,
    canAttach: Boolean,
    canDetach: Boolean,
    onAttachKeepPose: () -> Unit,
    onDetachKeepPose: () -> Unit,
) {
    if (!canAttach && !canDetach) return
    Column(tags = listOf("insp-section")) {
        if (canAttach) {
            InspectorButton(
                label = Lang.Hollowengine.Component.Hollowengine.Constraint.ChildOf.ATTACH_KEEP_POSE.lang,
                id = "$idPrefix-attach-keep-pose",
                modifier = Modifier.size(100.percent, UiLength.Fit),
                tags = listOf("primary"),
            ) { onAttachKeepPose() }
        }
        if (canDetach) {
            InspectorButton(
                label = Lang.Hollowengine.Component.Hollowengine.Constraint.ChildOf.DETACH_KEEP_POSE.lang,
                id = "$idPrefix-detach-keep-pose",
                modifier = Modifier.size(100.percent, UiLength.Fit),
            ) { onDetachKeepPose() }
        }
    }
}

private fun editorBonesFor(owner: SceneObject?): List<String> {
    if (owner == null || owner.isRemoved) return emptyList()
    findEnclosingModelMount(owner)?.let { mount ->
        val poseNames =
            mount.scenePoseNodes.values.asSequence().filter { !it.isRemoved && it !== owner }.map { it.poseName }
                .filter { it.isNotBlank() }.distinct().sorted().toList()
        if (poseNames.isNotEmpty()) return poseNames
    }
    val root = owner.enclosingSourceRoot()
    val names = LinkedHashSet<String>()
    fun walk(node: SceneObject) {
        if (node.isRemoved) return
        if (node !== root && node !== owner && node.name.isNotBlank()) names += node.name
        node.children.forEach(::walk)
    }
    walk(root)
    return names.sorted()
}

private class SceneVfxNodeEditing(
    override val fieldKey: String,
    override val owner: SceneObject?,
    override val history: UndoHistory,
    private val change: (ComponentConfig) -> Unit,
) : VfxNodeEditing {
    override fun editSpec(spec: ComponentConfig, mergeKey: String?, label: UndoLabel?) = change(spec)

    override fun beamTargets(): List<Pair<SceneAddress, String>> {
        val node = owner ?: return emptyList()
        val root = node.enclosingSourceRoot()
        return collectVfxBeamTargets(root, exclude = node) { target -> node.targetAddressOf(target) }
    }

    override fun beginGesture() = history.begin()

    override fun endGesture() = history.commit()
}

internal fun sceneNodeInspector(
    key: String, node: SceneObject, history: UndoHistory,
    observe: () -> Any? = { null },
    openDriver: OpenDriver? = null,
    change: (SceneEdit, String?) -> Unit,
): InspectorTarget = InspectorTarget(
    id = key,
    title = node.name,
    icon = WorldObjectParts.nodeIcon(node),
    history = history,
    headerContent = {
        observe()
        if (node.isRemoved) return@InspectorTarget
        NodeHead(
            name = node.name,
            enabled = node.enabled,
            canRename = !node.isImported,
            rendererBadge = false,
            underEmitter = false,
            fieldKey = key,
            icon = WorldObjectParts.nodeIcon(node),
            onEnabled = { next ->
                if (node.enabled != next) {
                    change(SceneEdit.Enable(node.address, node.enabled, next), null)
                }
            },
            onRename = { name ->
                if (!node.isRemoved && name != node.name && node.parent?.child(name) == null) {
                    change(SceneEdit.Rename(node.address, node.name, name), null)
                }
            },
        )
    },
) {
    observe()
    if (node.isRemoved) return@InspectorTarget
    if (!node.isSynthetic) {
        SceneSourceSection(
            id = "$key/source",
            title = Lang.Hollowengine.Gui.Ide.Objects.SCENE_SOURCE.lang,
            placeholder = Lang.Hollowengine.Gui.Ide.Objects.SCENE_SOURCE_PLACEHOLDER.lang,
            clearTooltip = Lang.Hollowengine.Gui.Ide.Objects.SCENE_SOURCE_CLEAR.lang,
            current = node.sceneSource?.location.orEmpty(),
            owner = node,
        ) { next ->
            val nextSource = next?.let(::SceneSource)
            if (node.sceneSource != nextSource) {
                change(SceneEdit.Source(node.address, node.sceneSource, nextSource), null)
            }
        }
        Box(tags = listOf("insp-divider"))
    }
    var transformOpen by remember(key) { mutableStateOf(true) }
    val liveTransform = VfxBranch.nodeTransform(node)
    fun applyTransform(next: VfxTransform, mergeSuffix: String) {
        val normalized = TrsTransformF().apply {
            setCompositionOf(next.position, eulerRotationXyz(next.rotation), next.scale)
        }.copyValidatedPoseTo(TrsTransformF()) ?: return
        change(
            SceneEdit.Pose(node.address, node.editPoseData(), SceneTransformSerializer.writePose(normalized)),
            "$key/pose:$mergeSuffix",
        )
    }
    CollapsibleSection(
        title = Lang.Hollowengine.Gui.Vfx.SECTION_TRANSFORM.lang,
        expanded = transformOpen,
        id = "$key-transform",
        icon = VfxIcons.TRANSFORM,
        onToggle = { transformOpen = !transformOpen },
    ) {
        CompositionLocalProvider(LocalDriverMenu provides driverMenu(node, null, null, openDriver)) {
            VfxFloat3Row(Lang.Hollowengine.Gui.Vfx.POSITION.lang, liveTransform.position, "position") {
                applyTransform(liveTransform.copy(position = it), "pos")
            }
            SceneRotationRow(node) {
                applyTransform(liveTransform.copy(rotation = it), "rot")
            }
            VfxScaleRow(Lang.Hollowengine.Gui.Vfx.SCALE.lang, liveTransform.scale, key = key, property = "scale") {
                applyTransform(liveTransform.copy(scale = it), "scale")
            }
        }
    }
}

@Composable
internal fun SceneRotationRow(node: SceneObject, change: (Vec3f) -> Unit) {
    // Keep the user's choice of equivalent angles when crossing a pole or completing a turn.
    var reference by remember(node) { mutableStateOf(Vec3f.ZERO) }
    val angles = node.localTransform.rotation.eulerDegreesXyz(reference)
    SideEffect { reference = angles }
    VfxFloat3Row(Lang.Hollowengine.Gui.Vfx.ROTATION.lang, angles, "rotation", step = 1.0) {
        reference = it
        change(it)
    }
}

@Composable
internal fun SceneSourceSection(
    id: String,
    title: String,
    placeholder: String,
    clearTooltip: String,
    current: String,
    owner: SceneObject? = null,
    baseType: PrefabOwner? = null,
    onChange: (String?) -> Unit,
) {
    var draft by remember(id, current) { mutableStateOf(current) }
    var candidate by remember(id, current) { mutableStateOf<String?>(null) }
    var issue by remember(id, current) { mutableStateOf<String?>(null) }
    val allowModels = baseType != PrefabOwner.SCENE && (owner == null || ComponentHierarchy.allowsModelSource(owner))
    fun choose(value: String?) {
        val source = value?.let(::SceneSource)
        issue = if (source == null) null else if (baseType != null) {
            val prefab = ScenePrefabs.get(source.location, LogicalSide.CLIENT)
            if (prefab != null && prefab.ownerType != baseType) "Expected a $baseType prefab" else null
        } else owner?.sourceProblem(source)
        candidate = null
        if (issue != null || value == current) return
        if (current.isNotEmpty() && !value.isNullOrEmpty()) candidate = value else onChange(value)
    }
    fun available(path: String) = (allowModels || !SceneSource(path).isModelAsset) && hasPrefabOrModel(path)
    Section(title, id = "$id-section") {
        Row(tags = listOf("insp-input-row")) {
            Box(modifier = Modifier.size(0.px, UiLength.Fit).grow(1f)) {
                AssetPathField(
                    value = draft,
                    label = title,
                    id = id,
                    candidates = { host ->
                        host.assets(
                            buildList {
                                if (allowModels) addAll(EditorAssetRegistry.extensionsOf("model"))
                                addAll(EditorAssetRegistry.extensionsOf("prefab"))
                                addAll(EditorAssetRegistry.extensionsOf("vfx"))
                            },
                        )
                    },
                    exists = ::available,
                    placeholder = placeholder,
                    canOpen = true,
                ) { next ->
                    draft = next
                    val trimmed = next.trim()
                    candidate = null
                    issue = null
                    if (trimmed.isEmpty()) choose(null)
                    else if (available(trimmed)) choose(trimmed) else if (available(trimmed) && owner?.hasSourceCycle(SceneSource(trimmed)) != true) {
                        onChange(trimmed)
                    }
                }
            }
            if (current.isNotEmpty()) {
                InspectorIconButton(
                    InspectorIcons.REMOVE,
                    clearTooltip,
                    id = "$id-clear",
                    tags = listOf("insp-pick-button"),
                ) {
                    draft = ""
                    choose(null)
                }
            }
        }
        (issue ?: owner?.sourceProblem)?.let { Hint(it) }
        candidate?.let { next ->
            Hint(Lang.Hollowengine.Gui.Prefab.WARNING.lang)
            Row(tags = listOf("insp-input-row")) {
                InspectorButton(Lang.Hollowengine.Gui.Prefab.REPLACE.lang, id = "$id-replace") {
                    candidate = null
                    onChange(next)
                }
                InspectorButton(Lang.Hollowengine.Gui.Prefab.CANCEL.lang, id = "$id-cancel") {
                    draft = current
                    candidate = null
                }
            }
        }
    }
}

internal fun hasPrefabOrModel(path: String): Boolean =
    ScenePrefabs.parse(path)?.let { ScenePrefabs.get(it, LogicalSide.CLIENT) != null } == true

@OptIn(ExperimentalSerializationApi::class)
internal fun vfxNodeDescriptors(parent: ComponentPath): List<ComponentType<*>> = ComponentRegistry.mapNotNull { holder ->
    val type = holder.value
    if (ComponentLabels.isHidden(type.codec.descriptor) || !VfxNodeSpec::class.java.isAssignableFrom(type.type.java) ||
        !parent.canCreateChild(type.type.java)
    ) {
        return@mapNotNull null
    }
    type
}.sortedWith(
    compareBy<ComponentType<*>> { it.type != VfxEmitterSpec::class }.thenBy {
        ComponentLabels.componentName(
            it.id,
            it.codec.descriptor,
        )
    },
)
