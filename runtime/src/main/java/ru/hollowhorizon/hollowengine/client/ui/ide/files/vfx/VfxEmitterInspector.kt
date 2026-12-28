package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import ru.hollowhorizon.hollowengine.common.scene.*
import androidx.compose.runtime.Composable
import ru.hollowhorizon.hollowengine.client.ui.Text
import ru.hollowhorizon.hollowengine.client.ui.inspector.Pills
import ru.hollowhorizon.hollowengine.client.ui.inspector.ToggleRow
import ru.hollowhorizon.hollowengine.common.vfx.*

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
    Folding(state, "emission", vfxText("section_emission"), VfxIcons.EMISSION) {
        if (sub != null) {
            VfxIntRow(vfxText("max_particles"), emission.maxParticles, vfxText("max_particles_hint"), min = 1, max = 20_000, property = "emission.maxParticles") {
                document.replace(emitter.with(VfxEmitterSpec::emission, emission.copy(maxParticles = it)))
            }
            return@Folding
        }
        VfxValueRow(vfxText("rate"), emission.rate, "emission.rate", vfxText("rate_hint")) {
            document.replace(emitter.with(VfxEmitterSpec::emission, emission.copy(rate = it)))
        }
        VfxIntRow(vfxText("burst"), emission.burst, vfxText("burst_hint"), min = 0, max = 4096, property = "emission.burst") {
            document.replace(emitter.with(VfxEmitterSpec::emission, emission.copy(burst = it)))
        }
        VfxNumberRow(vfxText("duration"), emission.duration, vfxText("duration_hint"), min = 0f, property = "emission.duration") {
            document.replace(emitter.with(VfxEmitterSpec::emission, emission.copy(duration = it)))
        }
        ToggleRow(vfxText("loop"), emission.loop) {
            document.replace(emitter.with(VfxEmitterSpec::emission, emission.copy(loop = it)))
        }
        if (emission.loop) {
            VfxNumberRow(vfxText("loop_delay"), emission.loopDelay, vfxText("loop_delay_hint"), min = 0f, property = "emission.loopDelay") {
                document.replace(emitter.with(VfxEmitterSpec::emission, emission.copy(loopDelay = it)))
            }
        }
        VfxIntRow(vfxText("max_particles"), emission.maxParticles, vfxText("max_particles_hint"), min = 1, max = 20_000, property = "emission.maxParticles") {
            document.replace(emitter.with(VfxEmitterSpec::emission, emission.copy(maxParticles = it)))
        }
    }

    ShapeFields(document, state, emitter)

    val spawn = emitter[VfxEmitterSpec::spawn]
    Folding(state, "spawn", vfxText("section_spawn"), VfxIcons.SPAWN) {
        VfxValueRow(vfxText("lifetime"), spawn.lifetime, "spawn.lifetime", vfxText("lifetime_hint")) {
            document.replace(emitter.with(VfxEmitterSpec::spawn, spawn.copy(lifetime = it)))
        }
        VfxValueRow(vfxText("speed"), spawn.speed, "spawn.speed", vfxText("speed_hint")) {
            document.replace(emitter.with(VfxEmitterSpec::spawn, spawn.copy(speed = it)))
        }
        VfxVec3Row(vfxText("spawn_offset"), spawn.offset, "spawn.offset", vfxText("spawn_offset_hint")) {
            document.replace(emitter.with(VfxEmitterSpec::spawn, spawn.copy(offset = it)))
        }
        VfxValueRow(
            vfxText("inherit_velocity"),
            spawn.inheritVelocity,
            "spawn.inheritVelocity",
            vfxText("inherit_velocity_hint"),
        ) {
            document.replace(emitter.with(VfxEmitterSpec::spawn, spawn.copy(inheritVelocity = it)))
        }
    }

    val motion = emitter[VfxEmitterSpec::motion]
    Folding(state, "motion", vfxText("section_motion"), VfxIcons.MOTION) {
        VfxValueRow(vfxText("gravity"), motion.gravity, "motion.gravity", vfxText("gravity_hint")) {
            document.replace(emitter.with(VfxEmitterSpec::motion, motion.copy(gravity = it)))
        }
        VfxValueRow(vfxText("drag"), motion.drag, "motion.drag", vfxText("drag_hint")) {
            document.replace(emitter.with(VfxEmitterSpec::motion, motion.copy(drag = it)))
        }
    }

    VfxModuleSections(document, state, emitter)

    Folding(state, "space", vfxText("section_space"), VfxIcons.SPACE) {
        Pills(VfxSimulationSpace.entries, emitter[VfxEmitterSpec::space], { vfxText("space_${it.name.lowercase()}") }) {
            document.replace(emitter.with(VfxEmitterSpec::space, it))
        }
        val local = emitter[VfxEmitterSpec::space] == VfxSimulationSpace.LOCAL
        ToggleRow(
            vfxText(if (local) "inherit_rotation" else "inherit_parent_rotation"),
            emitter[VfxEmitterSpec::inheritRotation],
            help = if (local) null else vfxText("inherit_parent_rotation_hint"),
        ) { document.replace(emitter.with(VfxEmitterSpec::inheritRotation, it)) }
        if (local) {
            ToggleRow(vfxText("inherit_scale"), emitter[VfxEmitterSpec::inheritScale]) {
                document.replace(emitter.with(VfxEmitterSpec::inheritScale, it))
            }
        }
        VfxNumberRow(vfxText("max_step"), emitter[VfxEmitterSpec::maxStep], vfxText("max_step_hint"), min = 1f / 240f, max = 0.25f, property = "maxStep") {
            document.replace(emitter.with(VfxEmitterSpec::maxStep, it))
        }
    }
}

/** Whether and when the emitter spawns from the particles of the emitter it sits under. */
@Composable
private fun SubEmissionFields(document: VfxNodeEditing, state: VfxInspectorState, emitter: ComponentConfig) {
    val sub = emitter[VfxEmitterSpec::subEmission]
    fun update(next: VfxSubEmission) = document.replace(emitter.with(VfxEmitterSpec::subEmission, next))

    Folding(state, "sub_emission", vfxText("section_sub_emission"), VfxIcons.SUB_EMITTER) {
        ToggleRow(vfxText("sub_enabled"), sub != null, hint = vfxText("sub_enabled_hint")) { on ->
            document.replace(emitter.with(VfxEmitterSpec::subEmission, if (on) VfxSubEmission() else null))
        }
        if (sub == null) return@Folding

        Pills(VfxParticleEvent.entries, sub.event, { vfxText("sub_event_${it.name.lowercase()}") }) {
            update(sub.copy(event = it))
        }
        val countHint = if (sub.event == VfxParticleEvent.ALIVE) "sub_count_alive_hint" else "sub_count_hint"
        VfxValueRow(vfxText("sub_count"), sub.count, "subEmission.count", vfxText(countHint)) {
            update(sub.copy(count = it))
        }
        VfxValueRow(vfxText("inherit_velocity"), sub.inheritVelocity, "subEmission.inheritVelocity", vfxText("sub_inherit_velocity_hint")) {
            update(sub.copy(inheritVelocity = it))
        }
    }
}

/** The shape shows only what chosen kind reads. */
@Composable
private fun ShapeFields(document: VfxNodeEditing, state: VfxInspectorState, emitter: ComponentConfig) {
    val shape = emitter[VfxEmitterSpec::shape]
    fun update(next: VfxShape) = document.replace(emitter.with(VfxEmitterSpec::shape, next))

    Folding(state, "shape", vfxText("section_shape"), VfxIcons.SHAPE) {
        Pills(VfxShapeKind.entries, shape.kind, { vfxText("shape_${it.name.lowercase()}") }) {
            update(shape.copy(kind = it))
        }

        val round = shape.kind == VfxShapeKind.SPHERE || shape.kind == VfxShapeKind.CONE || shape.kind == VfxShapeKind.DISC
        if (round) {
            VfxValueRow(vfxText("radius"), shape.radius, "shape.radius") { update(shape.copy(radius = it)) }
            VfxValueRow(vfxText("thickness"), shape.thickness, "shape.thickness", vfxText("thickness_hint")) {
                update(shape.copy(thickness = it))
            }
        }
        if (shape.kind == VfxShapeKind.CONE) {
            VfxValueRow(vfxText("angle"), shape.angle, "shape.angle", vfxText("angle_hint")) {
                update(shape.copy(angle = it))
            }
        }
        if (shape.kind == VfxShapeKind.BOX) {
            VfxVec3Row(vfxText("extents"), shape.extents, "shape.extents", vfxText("extents_hint")) {
                update(shape.copy(extents = it))
            }
        }
        if (shape.kind == VfxShapeKind.LINE) {
            VfxVec3Row(vfxText("line_end"), shape.extents, "shape.extents", vfxText("line_end_hint")) {
                update(shape.copy(extents = it))
            }
        }
        if (shape.kind == VfxShapeKind.MODEL) {
            VfxAssetRow(vfxText("model"), shape.model, VfxModelExtensions, vfxText("shape_model_hint")) {
                update(shape.copy(model = it))
            }
        }

        Text(vfxText("direction_mode"), tags = listOf("insp-inline-label"))
        Pills(VfxDirectionMode.entries, shape.directionMode, { vfxText("aim_${it.name.lowercase()}") }) {
            update(shape.copy(directionMode = it))
        }
        val flat = shape.kind == VfxShapeKind.POINT || shape.kind == VfxShapeKind.BOX || shape.kind == VfxShapeKind.LINE
        val readsDirection = shape.directionMode == VfxDirectionMode.FIXED ||
                shape.directionMode == VfxDirectionMode.SHAPE && flat
        if (readsDirection) {
            VfxFloat3Row(vfxText("direction"), shape.direction) { update(shape.copy(direction = it)) }
        }
    }
}
