package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import ru.hollowhorizon.hollowengine.common.scene.*
import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.widgets.ContextMenu
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.vfx.VfxEmitterSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxModuleTypes
import ru.hollowhorizon.hollowengine.common.vfx.VfxSimulationSpace
import ru.hollowhorizon.hollowengine.common.vfx.modules.*
import kotlin.reflect.KClass

/**
 * The modules of an emitter, one folding section each, and a menu of what can still be added.
 */
@Composable
internal fun VfxModuleSections(document: VfxNodeEditing, state: VfxInspectorState, emitter: ComponentConfig) {
    emitter[VfxEmitterSpec::modules].forEachIndexed { index, module ->
        val type = VfxModuleTypes.of(module)
        val typeId = type?.id ?: (module as? UnknownVfxModuleSpec)?.typeId ?: module.javaClass.name
        val name = type?.titleKey?.lang ?: typeId
        val title = if (module.enabled) name else "$name (${vfxText("off")})"
        Folding(
            state,
            "module-${document.fieldKey}-$index-$typeId",
            title,
            moduleIcon(module),
            trailing = {
                InspectorIconButton(
                    VfxIcons.TOGGLE,
                    vfxText("module_enabled"),
                    active = module.enabled,
                    tags = listOf("insp-inline-icon"),
                ) { document.replaceModule(emitter, index, module.withEnabled(!module.enabled)) }
                InspectorIconButton(
                    VfxIcons.REMOVE,
                    vfxText("module_remove"),
                    tags = listOf("insp-inline-icon", "danger"),
                ) { document.removeModule(emitter, index) }
            },
        ) {
            ModuleFields(document, emitter, index, module)
        }
    }

    AddModuleButton(document, emitter)
}

@Composable
private fun AddModuleButton(document: VfxNodeEditing, emitter: ComponentConfig) {
    val addable = VfxModuleTypes.forEmitter(emitter)
        .filter { it.createDefault != null }
        .filter { type -> type.repeatable || emitter[VfxEmitterSpec::modules].none { type.specClass.isInstance(it) } }
    if (addable.isEmpty()) return

    var open by remember { mutableStateOf(false) }
    var anchor by remember { mutableStateOf(UiRect.Zero) }

    Box(modifier = Modifier.size(100.percent).onPlaced { anchor = it }) {
        InspectorButton(vfxText("module_add"), icon = VfxIcons.ADD) { open = true }
    }
    if (!open) return

    ContextMenu(
        id = "vfx-add-module",
        anchorBounds = anchor,
        items = addable.map { type ->
            UiDropdownItem(type.titleKey.lang, mark = UiMenuParts.icon(moduleIcon(type.specClass))) {
                type.createDefault?.invoke()?.let { document.addModule(emitter, it) }
            }
        },
        onExpandedChange = { if (!it) open = false },
    )
}

private fun moduleIcon(module: VfxModuleSpec): String = moduleIcon(module::class)

private fun moduleIcon(kind: KClass<out VfxModuleSpec>): String = when (kind) {
    VfxVelocityOverLifetimeSpec::class -> VfxIcons.VELOCITY
    VfxForceSpec::class -> VfxIcons.FORCE
    VfxNoiseSpec::class -> VfxIcons.NOISE
    VfxCollisionSpec::class -> VfxIcons.COLLISION
    VfxUvAnimationSpec::class -> VfxIcons.FLIPBOOK
    else -> VfxIcons.MODULES
}

@Composable
private fun ModuleFields(
    document: VfxNodeEditing,
    emitter: ComponentConfig,
    index: Int,
    module: VfxModuleSpec,
) {
    fun replace(next: VfxModuleSpec) = document.replaceModule(emitter, index, next)
    fun property(field: String) = "modules.$index.$field"

    when (module) {
        is VfxVelocityOverLifetimeSpec -> {
            Pills(VfxSimulationSpace.entries, module.space, { vfxText("space_${it.name.lowercase()}") }) {
                replace(module.copy(space = it))
            }
            VfxVec3Row(vfxText("velocity"), module.velocity, property("velocity"), vfxText("velocity_hint")) {
                replace(module.copy(velocity = it))
            }
        }

        is VfxForceSpec -> {
            Pills(VfxForceKind.entries, module.kind, { vfxText("force_${it.name.lowercase()}") }) {
                replace(module.copy(kind = it))
            }
            VfxValueRow(vfxText("strength"), module.strength, property("strength"), vfxText("force_strength_hint")) {
                replace(module.copy(strength = it))
            }
            if (module.kind == VfxForceKind.DIRECTIONAL || module.kind == VfxForceKind.VORTEX) {
                VfxFloat3Row(vfxText("direction"), module.direction) { replace(module.copy(direction = it)) }
            }
            if (module.kind != VfxForceKind.DIRECTIONAL) {
                VfxFloat3Row(vfxText("force_center"), module.center, hint = vfxText("force_center_hint")) {
                    replace(module.copy(center = it))
                }
            }
            VfxValueRow(vfxText("radius"), module.radius, property("radius"), vfxText("force_radius_hint")) {
                replace(module.copy(radius = it))
            }
            ToggleRow(vfxText("falloff"), module.falloff) { replace(module.copy(falloff = it)) }
        }

        is VfxNoiseSpec -> {
            VfxValueRow(vfxText("strength"), module.strength, property("strength")) { replace(module.copy(strength = it)) }
            VfxValueRow(vfxText("frequency"), module.frequency, property("frequency"), vfxText("frequency_hint")) {
                replace(module.copy(frequency = it))
            }
            VfxNumberRow(vfxText("scroll_speed"), module.scrollSpeed, vfxText("scroll_speed_hint"), property = property("scrollSpeed")) {
                replace(module.copy(scrollSpeed = it))
            }
            VfxIntRow(vfxText("octaves"), module.octaves, vfxText("octaves_hint"), min = 1, max = 4, property = property("octaves")) {
                replace(module.copy(octaves = it))
            }
        }

        is VfxCollisionSpec -> {
            Pills(VfxCollisionAction.entries, module.action, { vfxText("hit_${it.name.lowercase()}") }) {
                replace(module.copy(action = it))
            }
            if (module.action == VfxCollisionAction.BOUNCE) {
                VfxNumberRow(vfxText("bounce"), module.bounce, vfxText("bounce_hint"), min = 0f, max = 1f, property = property("bounce")) {
                    replace(module.copy(bounce = it))
                }
            }
            if (module.action != VfxCollisionAction.DIE) {
                VfxNumberRow(vfxText("friction"), module.friction, vfxText("friction_hint"), min = 0f, max = 1f, property = property("friction")) {
                    replace(module.copy(friction = it))
                }
                VfxNumberRow(vfxText("lifetime_loss"), module.lifetimeLoss, vfxText("lifetime_loss_hint"), min = 0f, property = property("lifetimeLoss")) {
                    replace(module.copy(lifetimeLoss = it))
                }
            }
            VfxNumberRow(vfxText("hit_radius"), module.radius, vfxText("hit_radius_hint"), min = 0f, max = 1f, property = property("radius")) {
                replace(module.copy(radius = it))
            }
        }

        is VfxUvAnimationSpec -> {
            VfxIntRow(vfxText("uv_columns"), module.columns, min = 1, max = 64, property = property("columns")) { replace(module.copy(columns = it)) }
            VfxIntRow(vfxText("uv_rows"), module.rows, min = 1, max = 64, property = property("rows")) { replace(module.copy(rows = it)) }
            VfxIntRow(vfxText("uv_frames"), module.frames, vfxText("uv_frames_hint"), min = 0, max = 4096, property = property("frames")) {
                replace(module.copy(frames = it))
            }
            Pills(VfxUvMode.entries, module.mode, { vfxText("uv_${it.name.lowercase()}") }) {
                replace(module.copy(mode = it))
            }
            when (module.mode) {
                VfxUvMode.FPS -> VfxNumberRow(vfxText("fps"), module.fps, min = 0f, property = property("fps")) { replace(module.copy(fps = it)) }
                VfxUvMode.OVER_LIFETIME -> VfxNumberRow(vfxText("cycles"), module.cycles, vfxText("cycles_hint"), min = 0f, property = property("cycles")) {
                    replace(module.copy(cycles = it))
                }

                VfxUvMode.RANDOM_FRAME -> Unit
            }
        }

        else -> Hint(vfxText("module_unknown"))
    }
}

private fun VfxNodeEditing.replaceModule(emitter: ComponentConfig, index: Int, module: VfxModuleSpec) {
    val modules = emitter[VfxEmitterSpec::modules].toMutableList()
    if (index !in modules.indices) return
    modules[index] = module
    replace(emitter.with(VfxEmitterSpec::modules, modules))
}

private fun VfxNodeEditing.removeModule(emitter: ComponentConfig, index: Int) {
    val modules = emitter[VfxEmitterSpec::modules].filterIndexed { at, _ -> at != index }
    replace(emitter.with(VfxEmitterSpec::modules, modules))
}

private fun VfxNodeEditing.addModule(emitter: ComponentConfig, module: VfxModuleSpec) {
    replace(emitter.with(VfxEmitterSpec::modules, emitter[VfxEmitterSpec::modules] + module))
}
