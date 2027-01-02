package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.*
import net.minecraft.client.Minecraft
import ru.hollowhorizon.hollowengine.client.ui.entity.EntityEditorClient
import ru.hollowhorizon.hollowengine.client.ui.Row
import ru.hollowhorizon.hollowengine.client.ui.widgets.Button
import ru.hollowhorizon.hollowengine.client.ui.ide.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animation.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdown
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.animation.NodeTrackProperty
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeTypes
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import java.util.UUID
import ru.hollowhorizon.hollowengine.generated.Lang

internal fun participantMenu(state: SceneEditorState, address: SceneAddress?): List<UiDropdownItem> = buildList {
    val document = state.animations.embedded ?: return@buildList
    addAll(document.participantActions(address?.owner))
    if (address != null) state.animations.session?.takeUnless { it.document.readOnly }?.let {
        add(it.audio.addMenu(address, it.time))
    }
    val actor = state.animations.participants.actors[address?.owner] ?: return@buildList
    add(UiDropdownItem(Lang.Hollowengine.Gui.Ide.Objects.Participant.COPY.lang) { state.copyParticipant(actor) })
}

internal fun ScenePrefab.visualCopy(transform: TrsTransformF, original: UUID? = null): ScenePrefab {
    val visualOps = ops.filterNotTo(mutableListOf()) { op ->
        when (op) {
            is PrefabOp.SetComponent -> {
                var external = false
                SceneAddress.remapBindings(op.component.getCompound("data")) {
                    if (it.isExternal) external = true
                    it
                }
                op.isScene || external || NodeTypes.isNode(op.component.getString("type")) ||
                    SceneComponentData.typeOf(op.component)?.factory != null ||
                    op.component.getString("type") == SceneReplacement.ID
            }
            is PrefabOp.RemoveComponent -> op.isScene
            else -> false
        }
    }
    if (original != null) {
        val replacement = requireNotNull(SceneComponentData.encode(SceneReplacement(original), enabled = true))
        visualOps += PrefabOp.SetComponent(id = UUID.randomUUID(), component = replacement)
    }
    return withOps(visualOps).placed(transform, placements.switches[emptyList()] ?: true)
}

internal fun SceneEditorState.copyParticipant(actor: ParticipantPreview) {
    val pose = actor.root.worldTransform
    val transform = TrsTransformF().setCompositionOf(pose.getTranslation(), pose.getRotation(), pose.getScale())
    animations.embedded?.requestVisualCopy(actor.source.id, actor.source.source, actor.label, transform)
}

internal fun participantInspector(state: SceneEditorState, address: SceneAddress): InspectorTarget? {
    val selected = state.animations.participants.actors[address.owner] ?: return null
    val session = state.animations.session ?: return null
    val component = state.selectedComponent?.let { AnimationComponentKey(address.path, it, address.isScene, address.owner) }
    return InspectorTarget(
        id = "participant-${address.storageKey()}-$component-${selected.label}",
        title = if (address.isScene) selected.label else address.path.lastOrNull() ?: selected.source.rootName,
        subtitle = selected.label.takeUnless { address.isScene },
        history = state.prefabDocument.history,
    ) {
        val actor = state.animations.participants.actors[address.owner] ?: return@InspectorTarget
        val source = actor.source
        if (actor.root.isRemoved || actor.rest.isRemoved) return@InspectorTarget
        val node = actor.root.resolveRelative(address.path) ?: return@InspectorTarget
        val owner = if (address.isScene) node.scene else node
        Section(Lang.Hollowengine.Gui.Ide.Objects.Participant.TIMELINE.lang, id = "participant-timeline") {
            if (component == null) {
                val id = address.storageKey()
                AnimationKeyStatusBanner(session.isRecording, session.hasHeldBone(address), session.time) {
                    session.keyPicked(address.path, null, external = address)
                }
                for (property in PoseParts) {
                    if (address.isScene && property == NodeTrackProperty.SCALE) continue
                    val field = "$id-${property.name}"
                    KeyedField(field, animated = session.isBoneAnimated(address, property),
                        onToggle = { session.toggleBone(address, property) }) {
                        Vec3Row(animationText("bone_${property.name.lowercase()}"), session.boneValue(address, property),
                            field, step = if (property == NodeTrackProperty.ROTATION) 1.0 else null,
                            uniformLockable = property == NodeTrackProperty.SCALE) {
                            session.editBone(address, property, it)
                        }
                    }
                }
                val choices = sceneComponentChoices(owner, syncOnly = false)
                if (choices.isNotEmpty()) {
                    var expanded by remember(address) { mutableStateOf(false) }
                    UiDropdown("participant-attach-$id", Lang.Hollowengine.Gui.Ide.Objects.Participant.ATTACH.lang, expanded, { expanded = it },
                        componentTypeItems(choices) { spec ->
                            session.addComponent(address.path, spec, address.isScene, source.id)?.let {
                                state.expanded.add("participant/$id")
                                state.selectComponent(address, it.id)
                            }
                        }, icon = PartIcons.ADD)
                }
            } else {
                val entry = session.componentEntry(component) ?: return@Section
                AnimationComponentFields(session, entry, node, actor.root) { state.selectNode(address) }
            }
        }
        if (address.isScene && component == null) Section(Lang.Hollowengine.Gui.Ide.Objects.Participant.WORLD.lang, id = "participant-world", boxed = true) {
            var unavailable by remember(actor) { mutableStateOf(false) }
            if (unavailable) Hint(Lang.Hollowengine.Gui.Ide.Objects.Participant.UNLOADED.lang)
            Row(tags = listOf("insp-input-row", "insp-compact-actions")) {
                if (source.loaded) Button(Lang.Hollowengine.Gui.Ide.Objects.Participant.EDIT.lang, id = "participant-world-edit", tooltip = Lang.Hollowengine.Gui.Ide.Objects.Participant.PERMANENT.lang) {
                    val entity = Minecraft.getInstance().level?.entitiesForRendering()?.firstOrNull {
                        it.uuid == source.id && !it.isRemoved && it.isAlive
                    }
                    unavailable = entity == null
                    if (entity != null) {
                        state.clearSelection()
                        EntityEditorClient.request(entity, EntityEditorClient.Destination.INSPECTOR)
                    }
                }
                Button(Lang.Hollowengine.Gui.Ide.Objects.Participant.COPY.lang, id = "participant-copy") { state.copyParticipant(actor) }
            }
        }
    }
}
