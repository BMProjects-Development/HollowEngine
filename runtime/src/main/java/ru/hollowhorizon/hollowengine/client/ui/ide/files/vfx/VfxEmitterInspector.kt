package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.scene.*
import androidx.compose.runtime.Composable
import ru.hollowhorizon.hollowengine.client.ui.Text
import ru.hollowhorizon.hollowengine.client.ui.inspector.Pills
import ru.hollowhorizon.hollowengine.client.ui.inspector.ToggleRow
import ru.hollowhorizon.hollowengine.common.vfx.*
import ru.hollowhorizon.hollowengine.generated.Lang

/**
 * How many particles, where they are born, what they start with and how they move. How they look is
 * up to the renderers under the emitter, each for itself.
 *
 * An emitter [underEmitter] may spawn from the particles of that one instead; its own emission then
 * does nothing but cap the count.
 */
@Composable
internal fun EmitterFields(
    document: VfxNodeEditing,
    state: VfxInspectorState,
    emitter: ComponentConfig,
    underEmitter: Boolean,
) {
    val sub = emitter[VfxEmitterSpec::subEmission]?.takeIf { underEmitter }
    if (underEmitter) SubEmissionFields(document, state, emitter)

    val emission = emitter[VfxEmitterSpec::emission]
    Folding(state, "emission", Lang.Hollowengine.Gui.Vfx.SECTION_EMISSION.lang, VfxIcons.EMISSION) {
        if (sub != null) {
            VfxIntRow(Lang.Hollowengine.Gui.Vfx.MAX_PARTICLES.lang, emission.maxParticles, Lang.Hollowengine.Gui.Vfx.MAX_PARTICLES_HINT.lang, min = 1, max = 20_000, property = "emission.maxParticles") {
                document.replace(emitter.with(VfxEmitterSpec::emission, emission.copy(maxParticles = it)))
            }
            return@Folding
        }
        VfxValueRow(Lang.Hollowengine.Gui.Vfx.RATE.lang, emission.rate, "emission.rate", Lang.Hollowengine.Gui.Vfx.RATE_HINT.lang) {
            document.replace(emitter.with(VfxEmitterSpec::emission, emission.copy(rate = it)))
        }
        VfxIntRow(Lang.Hollowengine.Gui.Vfx.BURST.lang, emission.burst, Lang.Hollowengine.Gui.Vfx.BURST_HINT.lang, min = 0, max = 4096, property = "emission.burst") {
            document.replace(emitter.with(VfxEmitterSpec::emission, emission.copy(burst = it)))
        }
        VfxNumberRow(Lang.Hollowengine.Gui.Vfx.DURATION.lang, emission.duration, Lang.Hollowengine.Gui.Vfx.DURATION_HINT.lang, min = 0f, property = "emission.duration") {
            document.replace(emitter.with(VfxEmitterSpec::emission, emission.copy(duration = it)))
        }
        ToggleRow(Lang.Hollowengine.Gui.Vfx.LOOP.lang, emission.loop) {
            document.replace(emitter.with(VfxEmitterSpec::emission, emission.copy(loop = it)))
        }
        if (emission.loop) {
            VfxNumberRow(Lang.Hollowengine.Gui.Vfx.LOOP_DELAY.lang, emission.loopDelay, Lang.Hollowengine.Gui.Vfx.LOOP_DELAY_HINT.lang, min = 0f, property = "emission.loopDelay") {
                document.replace(emitter.with(VfxEmitterSpec::emission, emission.copy(loopDelay = it)))
            }
        }
        VfxIntRow(Lang.Hollowengine.Gui.Vfx.MAX_PARTICLES.lang, emission.maxParticles, Lang.Hollowengine.Gui.Vfx.MAX_PARTICLES_HINT.lang, min = 1, max = 20_000, property = "emission.maxParticles") {
            document.replace(emitter.with(VfxEmitterSpec::emission, emission.copy(maxParticles = it)))
        }
    }

    ShapeFields(document, state, emitter)

    val spawn = emitter[VfxEmitterSpec::spawn]
    Folding(state, "spawn", Lang.Hollowengine.Gui.Vfx.SECTION_SPAWN.lang, VfxIcons.SPAWN) {
        VfxValueRow(Lang.Hollowengine.Gui.Vfx.LIFETIME.lang, spawn.lifetime, "spawn.lifetime", Lang.Hollowengine.Gui.Vfx.LIFETIME_HINT.lang) {
            document.replace(emitter.with(VfxEmitterSpec::spawn, spawn.copy(lifetime = it)))
        }
        VfxValueRow(Lang.Hollowengine.Gui.Vfx.SPEED.lang, spawn.speed, "spawn.speed", Lang.Hollowengine.Gui.Vfx.SPEED_HINT.lang) {
            document.replace(emitter.with(VfxEmitterSpec::spawn, spawn.copy(speed = it)))
        }
        VfxVec3Row(Lang.Hollowengine.Gui.Vfx.SPAWN_OFFSET.lang, spawn.offset, "spawn.offset", Lang.Hollowengine.Gui.Vfx.SPAWN_OFFSET_HINT.lang) {
            document.replace(emitter.with(VfxEmitterSpec::spawn, spawn.copy(offset = it)))
        }
        VfxValueRow(
            Lang.Hollowengine.Gui.Vfx.INHERIT_VELOCITY.lang,
            spawn.inheritVelocity,
            "spawn.inheritVelocity",
            Lang.Hollowengine.Gui.Vfx.INHERIT_VELOCITY_HINT.lang,
        ) {
            document.replace(emitter.with(VfxEmitterSpec::spawn, spawn.copy(inheritVelocity = it)))
        }
    }

    val motion = emitter[VfxEmitterSpec::motion]
    Folding(state, "motion", Lang.Hollowengine.Gui.Vfx.SECTION_MOTION.lang, VfxIcons.MOTION) {
        VfxValueRow(Lang.Hollowengine.Gui.Vfx.GRAVITY.lang, motion.gravity, "motion.gravity", Lang.Hollowengine.Gui.Vfx.GRAVITY_HINT.lang) {
            document.replace(emitter.with(VfxEmitterSpec::motion, motion.copy(gravity = it)))
        }
        VfxValueRow(Lang.Hollowengine.Gui.Vfx.DRAG.lang, motion.drag, "motion.drag", Lang.Hollowengine.Gui.Vfx.DRAG_HINT.lang) {
            document.replace(emitter.with(VfxEmitterSpec::motion, motion.copy(drag = it)))
        }
    }

    VfxModuleSections(document, state, emitter)

    Folding(state, "space", Lang.Hollowengine.Gui.Vfx.SECTION_SPACE.lang, VfxIcons.SPACE) {
        Pills(VfxSimulationSpace.entries, emitter[VfxEmitterSpec::space], { vfxText("space_${it.name.lowercase()}") }) {
            document.replace(emitter.with(VfxEmitterSpec::space, it))
        }
        val local = emitter[VfxEmitterSpec::space] == VfxSimulationSpace.LOCAL
        ToggleRow(
            vfxText(if (local) "inherit_rotation" else "inherit_parent_rotation"),
            emitter[VfxEmitterSpec::inheritRotation],
            help = if (local) null else Lang.Hollowengine.Gui.Vfx.INHERIT_PARENT_ROTATION_HINT.lang,
        ) { document.replace(emitter.with(VfxEmitterSpec::inheritRotation, it)) }
        if (local) {
            ToggleRow(Lang.Hollowengine.Gui.Vfx.INHERIT_SCALE.lang, emitter[VfxEmitterSpec::inheritScale]) {
                document.replace(emitter.with(VfxEmitterSpec::inheritScale, it))
            }
        }
        VfxNumberRow(Lang.Hollowengine.Gui.Vfx.MAX_STEP.lang, emitter[VfxEmitterSpec::maxStep], Lang.Hollowengine.Gui.Vfx.MAX_STEP_HINT.lang, min = 1f / 240f, max = 0.25f, property = "maxStep") {
            document.replace(emitter.with(VfxEmitterSpec::maxStep, it))
        }
    }
}

/** Whether and when the emitter spawns from the particles of the emitter it sits under. */
@Composable
private fun SubEmissionFields(document: VfxNodeEditing, state: VfxInspectorState, emitter: ComponentConfig) {
    val sub = emitter[VfxEmitterSpec::subEmission]
    fun update(next: VfxSubEmission) = document.replace(emitter.with(VfxEmitterSpec::subEmission, next))

    Folding(state, "sub_emission", Lang.Hollowengine.Gui.Vfx.SECTION_SUB_EMISSION.lang, VfxIcons.SUB_EMITTER) {
        ToggleRow(Lang.Hollowengine.Gui.Vfx.SUB_ENABLED.lang, sub != null, hint = Lang.Hollowengine.Gui.Vfx.SUB_ENABLED_HINT.lang) { on ->
            document.replace(emitter.with(VfxEmitterSpec::subEmission, if (on) VfxSubEmission() else null))
        }
        if (sub == null) return@Folding

        Pills(VfxParticleEvent.entries, sub.event, { vfxText("sub_event_${it.name.lowercase()}") }) {
            update(sub.copy(event = it))
        }
        val countHint = if (sub.event == VfxParticleEvent.ALIVE) "sub_count_alive_hint" else "sub_count_hint"
        VfxValueRow(Lang.Hollowengine.Gui.Vfx.SUB_COUNT.lang, sub.count, "subEmission.count", vfxText(countHint)) {
            update(sub.copy(count = it))
        }
        VfxValueRow(Lang.Hollowengine.Gui.Vfx.INHERIT_VELOCITY.lang, sub.inheritVelocity, "subEmission.inheritVelocity", Lang.Hollowengine.Gui.Vfx.SUB_INHERIT_VELOCITY_HINT.lang) {
            update(sub.copy(inheritVelocity = it))
        }
    }
}

/** The shape shows only what chosen kind reads. */
@Composable
private fun ShapeFields(document: VfxNodeEditing, state: VfxInspectorState, emitter: ComponentConfig) {
    val shape = emitter[VfxEmitterSpec::shape]
    fun update(next: VfxShape) = document.replace(emitter.with(VfxEmitterSpec::shape, next))

    Folding(state, "shape", Lang.Hollowengine.Gui.Vfx.SECTION_SHAPE.lang, VfxIcons.SHAPE) {
        Pills(VfxShapeKind.entries, shape.kind, { vfxText("shape_${it.name.lowercase()}") }) {
            update(shape.copy(kind = it))
        }

        val round = shape.kind == VfxShapeKind.SPHERE || shape.kind == VfxShapeKind.CONE || shape.kind == VfxShapeKind.DISC
        if (round) {
            VfxValueRow(Lang.Hollowengine.Gui.Vfx.RADIUS.lang, shape.radius, "shape.radius") { update(shape.copy(radius = it)) }
            VfxValueRow(Lang.Hollowengine.Gui.Vfx.THICKNESS.lang, shape.thickness, "shape.thickness", Lang.Hollowengine.Gui.Vfx.THICKNESS_HINT.lang) {
                update(shape.copy(thickness = it))
            }
        }
        if (shape.kind == VfxShapeKind.CONE) {
            VfxValueRow(Lang.Hollowengine.Gui.Vfx.ANGLE.lang, shape.angle, "shape.angle", Lang.Hollowengine.Gui.Vfx.ANGLE_HINT.lang) {
                update(shape.copy(angle = it))
            }
        }
        if (shape.kind == VfxShapeKind.BOX) {
            VfxVec3Row(Lang.Hollowengine.Gui.Vfx.EXTENTS.lang, shape.extents, "shape.extents", Lang.Hollowengine.Gui.Vfx.EXTENTS_HINT.lang) {
                update(shape.copy(extents = it))
            }
        }
        if (shape.kind == VfxShapeKind.LINE) {
            VfxVec3Row(Lang.Hollowengine.Gui.Vfx.LINE_END.lang, shape.extents, "shape.extents", Lang.Hollowengine.Gui.Vfx.LINE_END_HINT.lang) {
                update(shape.copy(extents = it))
            }
        }
        if (shape.kind == VfxShapeKind.MODEL) {
            VfxAssetRow(Lang.Hollowengine.Gui.Vfx.MODEL.lang, shape.model, VfxModelExtensions, Lang.Hollowengine.Gui.Vfx.SHAPE_MODEL_HINT.lang) {
                update(shape.copy(model = it))
            }
        }

        Text(Lang.Hollowengine.Gui.Vfx.DIRECTION_MODE.lang, tags = listOf("insp-inline-label"))
        Pills(VfxDirectionMode.entries, shape.directionMode, { vfxText("aim_${it.name.lowercase()}") }) {
            update(shape.copy(directionMode = it))
        }
        val flat = shape.kind == VfxShapeKind.POINT || shape.kind == VfxShapeKind.BOX || shape.kind == VfxShapeKind.LINE
        val readsDirection = shape.directionMode == VfxDirectionMode.FIXED ||
                shape.directionMode == VfxDirectionMode.SHAPE && flat
        if (readsDirection) {
            VfxFloat3Row(Lang.Hollowengine.Gui.Vfx.DIRECTION.lang, shape.direction) { update(shape.copy(direction = it)) }
        }
    }
}
