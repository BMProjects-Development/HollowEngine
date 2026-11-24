package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeVfxDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.PreviewDataSection
import ru.hollowhorizon.hollowengine.client.ui.inspector.CollapsibleSection
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorTarget
import ru.hollowhorizon.hollowengine.client.ui.inspector.Readonly
import ru.hollowhorizon.hollowengine.client.ui.inspector.ToggleRow
import ru.hollowhorizon.hollowengine.client.ui.widgets.tooltipOnHover
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.vfx.*

/** What the shared inspector shows for the selected node at [address]. */
internal fun vfxNodeInspector(
    document: HollowIdeVfxDocument,
    state: VfxEditorState,
    address: SceneAddress,
): InspectorTarget {
    val initial = document.node(address)
    val spec = initial?.let(VfxBranch::nodeSpec)
    val type = spec?.let(VfxNodeTypes::of)
    val key = address.keyString()
    return InspectorTarget(
        id = "vfx-node-$key",
        title = initial?.name ?: key,
        subtitle = type?.titleKey?.lang,
        icon = type?.icon,
    ) {
        val live = document.node(address) ?: return@InspectorTarget
        val liveSpec = VfxBranch.nodeSpec(live)
        val siblings = live.parent?.let(VfxBranch::children).orEmpty()
        val adapter = remember(document, address) { AddressNodeEditing(document, address) }
        CompositionLocalProvider(
            LocalVfxFieldFocus provides { property -> state.focusProperty(address, property) },
            LocalVfxDriven provides vfxDrivenLookup(document, state, address),
        ) {
            VfxNodeFields(
                adapter,
                state,
                liveSpec,
                underEmitter = live.parent?.let { VfxBranch.settings(it) is VfxEmitterSpec } == true,
                siblingNames = siblings.filter { it !== live }.mapTo(HashSet()) { it.name },
                fieldKey = key,
            )
        }
    }
}

private class AddressNodeEditing(
    private val document: HollowIdeVfxDocument,
    private val address: SceneAddress,
) : VfxEditing {
    override val history get() = document.history
    override val effect: VfxEffect get() = VfxEffect.EMPTY
    override fun canEditStructure(id: String): Boolean = document.canEditStructure(address)
    override fun beginGesture() = document.beginGesture()
    override fun endGesture() = document.endGesture()
    override fun edit(mergeKey: String?, recorded: Boolean, label: UndoLabel?, change: (VfxEffect) -> VfxEffect) {
        val node = document.node(address) ?: return
        val current = VfxBranch.nodeSpec(node)
        val updated = change(VfxEffect(nodes = listOf(current))).nodes.singleOrNull() ?: return
        if (updated == current) return
        document.editNodeSettings(address, updated, mergeKey = mergeKey, label = label)
    }
}

internal fun VfxEditing.replace(node: VfxNodeSpec) =
    edit(mergeKey = "node:${node.id}", label = UndoLabel("${UndoLabel.LANG}.vfx.node", node.id)) { it.withNode(node) }

/** Everything the inspector shows for [node], wherever the effect it belongs to lives. */
@Composable
internal fun VfxNodeFields(
    document: VfxEditing,
    state: VfxInspectorState,
    node: VfxNodeSpec,
    underEmitter: Boolean = document.effect.parentOf(node.id) is VfxEmitterSpec,
    siblingNames: Set<String> = (document.effect.parentOf(node.id)?.children ?: document.effect.nodes)
        .filter { it.id != node.id }
        .mapTo(HashSet()) { it.name },
    fieldKey: String = node.id,
) {
    NodeHead(document, node, underEmitter, siblingNames, fieldKey)

    Folding(state, "transform", vfxText("section_transform"), VfxIcons.TRANSFORM) {
        val transform = node.transform
        VfxFloat3Row(vfxText("position"), transform.position, VfxProperty.POSITION) {
            document.replace(node.withCommon(transform = transform.copy(position = it)))
        }
        VfxFloat3Row(vfxText("rotation"), transform.rotation, VfxProperty.ROTATION, step = 1.0) {
            document.replace(node.withCommon(transform = transform.copy(rotation = it)))
        }
        VfxFloat3Row(vfxText("scale"), transform.scale, VfxProperty.SCALE) {
            document.replace(node.withCommon(transform = transform.copy(scale = it)))
        }
    }

    if (node is VfxParticleRendererSpec && underEmitter) {
        ParticleFields(document, state, node)
    }

    when (node) {
        is VfxEmitterSpec -> EmitterFields(document, state, node, underEmitter = underEmitter)
        is VfxPlaneSpec -> PlaneFields(document, state, node)
        is VfxMeshSpec -> MeshFields(document, state, node)
        is VfxModelSpec -> ModelFields(document, state, node)
        is VfxTrailSpec -> TrailFields(document, state, node)
        is VfxBeamSpec -> BeamFields(document, state, node)
        is VfxPostEffectSpec -> PostEffectFields(document, state, node)
        is VfxSkySpec -> SkyFields(document, state, node)
        is VfxCameraShakeSpec -> CameraShakeFields(document, state, node)
        is VfxSoundSpec -> SoundFields(document, state, node)
        is VfxDecalSpec -> DecalFields(document, state, node)
        else -> Unit
    }
}

/**
 * Whether the node is on and what it is called, on one line above the sections; a renderer also says
 * whether it draws on particles or once, which depends on where it sits in the tree.
 */
@Composable
private fun NodeHead(
    document: VfxEditing,
    node: VfxNodeSpec,
    underEmitter: Boolean,
    siblingNames: Set<String>,
    fieldKey: String,
) {
    var draft by remember(fieldKey, node.name) { mutableStateOf(node.name) }
    Row(tags = listOf("vfx-node-head")) {
        Checkbox(
            checked = node.enabled,
            id = "vfx-node-enabled-$fieldKey",
            tags = listOf("insp-checkbox"),
            modifier = Modifier.tooltipOnHover(vfxText("enabled")),
            onCheckedChange = { document.replace(node.withCommon(enabled = it)) },
        )
        TextField(
            value = draft,
            readOnly = !document.canEditStructure(node.id),
            id = "vfx-node-name-$fieldKey",
            fontSize = 9f,
            placeholder = vfxText("name"),
            tags = listOf("insp-input", "insp-inline-input"),
            modifier = Modifier.size(0.px, UiLength.Fit).grow(1f),
            onChange = { typed ->
                draft = typed
                val trimmed = typed.trim()
                if (trimmed.isNotEmpty() && trimmed != node.name && trimmed !in siblingNames) {
                    document.replace(node.withCommon(name = trimmed))
                }
            },
        )
        if (node is VfxParticleRendererSpec) {
            Image(
                if (underEmitter) VfxIcons.PARTICLE else VfxIcons.SPAWN_ONCE,
                tags = listOfNotNull("vfx-placement", "active".takeIf { underEmitter }),
                modifier = Modifier.tooltipOnHover(vfxText(if (underEmitter) "renders_particles" else "renders_once")),
            )
        }
    }
}

/**
 * What a renderer gives each particle of its emitter. A trail has a width of its own and does not
 * turn, so it only offers the color.
 */
@Composable
private fun ParticleFields(document: VfxEditing, state: VfxInspectorState, node: VfxParticleRendererSpec) {
    val look = node.particle
    fun update(next: VfxAppearance) = document.replace(node.withParticle(next))

    Folding(state, "particle", vfxText("section_particle"), VfxIcons.PARTICLE) {
        if (node !is VfxTrailSpec) {
            ToggleRow(vfxText("uniform_size"), look.uniformSize) { update(look.copy(uniformSize = it)) }
            VfxVec3Row(vfxText("size"), look.size, VfxProperty.SIZE, vfxText("size_hint"), uniform = look.uniformSize) {
                update(look.copy(size = it))
            }
            VfxVec3Row(vfxText("spin"), look.rotation, VfxProperty.SPIN, vfxText("spin_hint")) {
                update(look.copy(rotation = it))
            }
        }
        VfxColorRow(vfxText("color"), look.color, VfxProperty.COLOR, vfxText("color_hint")) {
            update(look.copy(color = it))
        }
    }
}

/**
 * A section that remembers whether it is open per effect editor. Every section starts closed, so a
 * node opens as a list of what it has rather than a wall of fields.
 */
@Composable
internal fun Folding(
    state: VfxInspectorState,
    key: String,
    title: String,
    icon: String,
    trailing: HollowUiContent? = null,
    content: @Composable () -> Unit,
) {
    CollapsibleSection(
        title = title,
        expanded = state.isSectionOpen(key),
        id = "vfx-section-$key",
        icon = icon,
        trailing = trailing,
        onToggle = { state.toggleSection(key) },
    ) {
        content()
    }
}

/** What the inspector shows for the effect itself, the root of the tree. */
internal fun vfxEffectInspector(document: HollowIdeVfxDocument, state: VfxEditorState): InspectorTarget =
    InspectorTarget(id = "vfx-effect", title = vfxText("effect"), icon = VfxIcons.EFFECT) {
        val timeline = document.timelineSpec()
        Folding(state, "timeline", vfxText("section_timeline"), VfxIcons.TIMELINE) {
            VfxNumberRow(
                vfxText("timeline_duration"),
                timeline.duration,
                vfxText("timeline_duration_hint"),
                min = 0.1f
            ) { duration ->
                document.editTimeline { it.copy(duration = duration) }
            }
            ToggleRow(vfxText("timeline_loop"), timeline.loop) { loop ->
                document.editTimeline { it.copy(loop = loop) }
            }
        }
        PreviewDataSection(state.playbackPreview)
        Folding(state, "stats", vfxText("section_stats"), VfxIcons.STATS) {
            Readonly(vfxText("nodes"), countVfxNodes(document.root).toString())
            Readonly(vfxText("expressions"), VfxBranch.expressions(document.root).size.toString())
        }
    }

private fun countVfxNodes(root: SceneObject): Int =
    VfxBranch.children(root).sumOf { 1 + countVfxNodes(it) }

/** The icons of the effect editor, one family drawn for it. */
internal object VfxIcons {
    private const val ROOT = "hollowengine:textures/gui/icons/vfx/"

    const val EFFECT = ROOT + "node_effect.svg"
    const val TRANSFORM = ROOT + "transform.svg"
    const val PARTICLE = ROOT + "particle.svg"
    const val SPAWN_ONCE = ROOT + "key.svg"
    const val EMISSION = ROOT + "emission.svg"
    const val SUB_EMITTER = ROOT + "sub_emitter.svg"
    const val SHAPE = ROOT + "shape.svg"
    const val SPAWN = ROOT + "spawn.svg"
    const val MOTION = ROOT + "motion.svg"
    const val SPACE = ROOT + "space.svg"
    const val MODULES = ROOT + "modules.svg"
    const val FORCE = ROOT + "force.svg"
    const val NOISE = ROOT + "noise.svg"
    const val VELOCITY = ROOT + "velocity.svg"
    const val COLLISION = ROOT + "collision.svg"
    const val FLIPBOOK = ROOT + "flipbook.svg"
    const val FACING = ROOT + "facing.svg"
    const val MESH = ROOT + "mesh.svg"
    const val MODEL = ROOT + "model.svg"
    const val MATERIAL = ROOT + "material.svg"
    const val SHADER = ROOT + "shader.svg"
    const val TRAIL = ROOT + "trail.svg"
    const val BEAM = ROOT + "beam.svg"
    const val POST = ROOT + "post.svg"
    const val SKY = ROOT + "sky.svg"
    const val SHAKE = ROOT + "shake.svg"
    const val SOUND = ROOT + "node_sound.svg"
    const val DECAL = ROOT + "node_decal.svg"
    const val TIMELINE = ROOT + "timeline.svg"
    const val STATS = ROOT + "stats.svg"
    const val ADD = ROOT + "add.svg"
    const val REMOVE = ROOT + "remove.svg"
    const val DUPLICATE = ROOT + "duplicate.svg"
    const val RENAME = ROOT + "rename.svg"
    const val TOGGLE = ROOT + "toggle.svg"
    const val MORE = ROOT + "more.svg"
}
