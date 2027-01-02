package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.scene.*

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.AutoFields
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.ui.widgets.TextFieldState
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.CollapsibleSection
import ru.hollowhorizon.hollowengine.client.ui.inspector.ToggleRow
import ru.hollowhorizon.hollowengine.client.ui.widgets.tooltipOnHover
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.vfx.*
import ru.hollowhorizon.hollowengine.generated.Lang

internal fun collectVfxBeamTargets(
    root: SceneObject,
    exclude: SceneObject? = null,
    addressOf: (SceneObject) -> SceneAddress = { target -> root.selfAddressOf(target) ?: target.address },
): List<Pair<SceneAddress, String>> = buildList {
    fun visit(owner: SceneObject, prefix: String) {
        for (child in owner.children) {
            val label = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
            if (child !== exclude) add(addressOf(child) to label)
            visit(child, label)
        }
    }
    visit(root, "")
}

/** Component-only inspector fields for a [VfxNodeSpec] attached to a [SceneObject]. */
@Composable
internal fun VfxNodeSpecFields(
    document: VfxNodeEditing,
    state: VfxInspectorState,
    node: ComponentConfig,
    underEmitter: Boolean,
) {
    if (node.complete && node.isType<VfxParticleRendererSpec>()) {
        if (underEmitter) ParticleFields(document, state, node)
    }

    if (!node.complete) {
        AutoFields(node.type.id, node.type.codec.descriptor, node, "/${document.fieldKey}") { document.replace(it) }
        return
    }
    when {
        node.isType<VfxEmitterSpec>() -> EmitterFields(document, state, node, underEmitter = underEmitter)
        node.isType<ParticleAppearance>() -> AppearanceFields(document, state, node)
        node.isType<VfxTrailSpec>() -> TrailFields(document, state, node)
        node.isType<VfxBeamSpec>() -> BeamFields(document, state, node)
        node.isType<VfxPostEffectSpec>() -> PostEffectFields(document, state, node)
        node.isType<VfxSkySpec>() -> SkyFields(document, state, node)
        node.isType<VfxCameraShakeSpec>() -> CameraShakeFields(document, state, node)
        node.isType<VfxSoundSpec>() -> SoundFields(document, state, node)
        node.isType<Decal>() -> DecalFields(document, state, node)
        else -> Unit
    }
}

/**
 * Whether the node is on and what it is called, on one line above the sections; a renderer also says
 * whether it draws on particles or once, which depends on where it sits in the tree.
 */
@Composable
internal fun NodeHead(
    name: String,
    enabled: Boolean,
    canRename: Boolean,
    rendererBadge: Boolean,
    underEmitter: Boolean,
    fieldKey: String,
    icon: String? = null,
    subtitle: String? = null,
    onEnabled: (Boolean) -> Unit,
    onRename: (String) -> Unit,
) {
    val draft = remember(fieldKey, name) { TextFieldState(initialText = name) }
    fun finish(commit: Boolean) {
        if (draft.text == name || !canRename) return
        val next = draft.text.trim()
        draft.setText(name)
        if (commit && next.isNotEmpty() && next != name) onRename(next)
    }
    Row(tags = listOf("vfx-node-head")) {
        if (icon != null) {
            Image(icon, tags = listOf("insp-icon"))
        }
        Checkbox(
            checked = enabled,
            id = "vfx-node-enabled-$fieldKey",
            tags = listOf("insp-checkbox"),
            modifier = Modifier.tooltipOnHover(Lang.Hollowengine.Gui.Vfx.ENABLED.lang),
            onCheckedChange = onEnabled,
        )
        TextField(
            state = draft,
            readOnly = !canRename,
            id = "scene-node-name-$fieldKey",
            fontSize = 9f,
            placeholder = Lang.Hollowengine.Gui.Vfx.NAME.lang,
            tags = listOf("insp-input", "insp-inline-input"),
            modifier = Modifier.size(0.px, 22.px).grow(1f)
                .onUnfocus { finish(true) }
                .onKeyInput { input ->
                    when (input.key) {
                        GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> finish(true)
                        GLFW.GLFW_KEY_ESCAPE -> finish(false)
                        else -> return@onKeyInput
                    }
                    input.consume()
                },
        )
        if (!subtitle.isNullOrBlank()) {
            Text(subtitle, tags = listOf("insp-subtitle"))
        }
        if (rendererBadge) {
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
private fun ParticleFields(document: VfxNodeEditing, state: VfxInspectorState, node: ComponentConfig) {
    val look = node[VfxParticleRendererSpec::particle]
    fun update(next: VfxAppearance) = document.replace(node.with(VfxParticleRendererSpec::particle, next))

    Folding(state, "particle", Lang.Hollowengine.Gui.Vfx.SECTION_PARTICLE.lang, VfxIcons.PARTICLE) {
        if (!node.isType<VfxTrailSpec>()) {
            ToggleRow(Lang.Hollowengine.Gui.Vfx.UNIFORM_SIZE.lang, look.uniformSize) { update(look.copy(uniformSize = it)) }
            VfxVec3Row(Lang.Hollowengine.Gui.Vfx.SIZE.lang, look.size, "particle.size", Lang.Hollowengine.Gui.Vfx.SIZE_HINT.lang, uniform = look.uniformSize) {
                update(look.copy(size = it))
            }
            VfxVec3Row(Lang.Hollowengine.Gui.Vfx.SPIN.lang, look.rotation, "particle.rotation", Lang.Hollowengine.Gui.Vfx.SPIN_HINT.lang) {
                update(look.copy(rotation = it))
            }
        }
        VfxColorRow(Lang.Hollowengine.Gui.Vfx.COLOR.lang, look.color, "particle.color", Lang.Hollowengine.Gui.Vfx.COLOR_HINT.lang) {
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

/** The icons of the effect editor, one family drawn for it. */
internal object VfxIcons {
    private const val ROOT = "hollowengine:textures/gui/icons/vfx/"

    const val EFFECT = ROOT + "node_effect.svg"
    const val GROUP = ROOT + "node_group.svg"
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
