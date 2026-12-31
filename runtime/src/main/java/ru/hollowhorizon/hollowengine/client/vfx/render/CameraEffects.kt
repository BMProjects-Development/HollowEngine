package ru.hollowhorizon.hollowengine.client.vfx.render

import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.Vec3
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.client.camera.CameraContext
import ru.hollowhorizon.hollowengine.client.camera.CameraTransform
import ru.hollowhorizon.hollowengine.client.camera.resolveModifiers
import ru.hollowhorizon.hollowengine.client.render.WorldView
import ru.hollowhorizon.hollowengine.client.scene.WorldSceneSystems
import ru.hollowhorizon.hollowengine.client.vfx.SceneVfxEffects
import ru.hollowhorizon.hollowengine.client.vfx.VfxScenes
import ru.hollowhorizon.hollowengine.client.vfx.vfxEffects
import ru.hollowhorizon.hollowengine.common.colliders.ColliderVolume
import ru.hollowhorizon.hollowengine.common.colliders.hasActiveColliders
import ru.hollowhorizon.hollowengine.common.colliders.placeSceneColliders
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.SceneWorldSpace
import ru.hollowhorizon.hollowengine.common.scene.forEachSpatialRoot
import ru.hollowhorizon.hollowengine.common.scene.extensionOrNull
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanelRaycast
import ru.hollowhorizon.hollowengine.common.ui.scene.accepts
import ru.hollowhorizon.hollowengine.common.ui.scene.weight
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import ru.hollowhorizon.hollowengine.common.vfx.VfxViewSettings
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.math.tan

/** Evaluates one view without advancing the simulation or depending on a previous render pass. */
internal class CameraEffects(private val context: CameraContext, private val posts: MutableList<VfxPostDraw>) {
    private val source = context.original
    private val modified = context.resolveModifiers()
    private var shake = Vec3f.ZERO
    private var world: WorldView? = null
    private var localRoot: SceneObject? = null
    private val blockers by lazy(LazyThreadSafetyMode.NONE) {
        buildList<ColliderVolume> {
            fun addRoot(root: SceneObject, transform: Mat4f, origin: Vec3) {
                if (!root.hasActiveColliders()) return
                for (collider in root.placeSceneColliders(transform, origin)) {
                    if (collider.spec.modes.solid) add(collider.volume)
                }
            }
            localRoot?.forEachSpatialRoot { addRoot(it, Mat4f.IDENTITY, Vec3.ZERO) }
            for (connection in world?.visibleScenes().orEmpty()) {
                val scene = connection.binding.scene
                if (scene.isClosed) continue
                val space = scene.context.worldSpace()
                val origin = Vec3(space.position.x, space.position.y, space.position.z)
                val transform = MutableMat4f().rotate(space.rotation).scale(space.scale)
                scene.children.forEach { addRoot(it, transform, origin) }
            }
        }
    }

    fun world(view: WorldView): CameraTransform {
        world = view
        if (context.level != null) {
            VfxScenes.current()?.forEachPlayback { playback ->
                if (view.visibility.shows(playback.entity)) {
                    collect(playback.runtime, playback.entity, origin = playback.position)
                }
            }
            WorldSceneSystems.forEachEffect { effects, entity ->
                if (entity.level() === context.level && view.visibility.shows(entity)) {
                    collect(effects, entity, SceneWorldSpace.ofEntity(entity, context.partialTick))
                }
            }
        }
        for (connection in view.visibleScenes()) {
            val scene = connection.binding.scene
            if (scene.isClosed || scene.extensionOrNull<Entity>() != null) continue
            scene.vfxEffects?.let { collect(it, space = scene.context.worldSpace()) }
        }
        return result()
    }

    fun local(effects: SceneVfxEffects?, root: SceneObject? = null): CameraTransform {
        localRoot = root
        if (effects != null) collect(effects)
        return result()
    }

    private fun result(): CameraTransform =
        if (shake == Vec3f.ZERO) modified else modified.copy(rotation = modified.rotation + shake)

    private fun collect(
        host: SceneVfxEffects, entity: Entity? = null, space: SceneWorldSpace? = null, origin: Vec3 = Vec3.ZERO,
    ) {
        if (host.isPaused || host.isStopping || host.isClosed || host.viewEffects.isEmpty()) return
        if (entity != null && (entity.isRemoved || entity.level() !== context.level)) return
        for (effect in host.viewEffects) {
            if (!effect.isNodeActive) continue
            val local = effect.position
            val point = if (space != null) {
                val p = space.toWorld(local)
                Vec3(p.x, p.y, p.z)
            } else origin.add(local.x.toDouble(), local.y.toDouble(), local.z.toDouble())
            val weight = context.weight(effect.settings, point, entity) { target ->
                blockers.any { it.distanceTo(source.eye) > 0.0 && it.distanceTo(point) > 0.0 && it.clip(source.eye, target) != null }
            }
            if (weight <= 0f) continue
            effect.prepareView(host, source.eye.distanceTo(point).toFloat())
            when (effect) {
                is VfxCameraShake -> {
                    val sum = shake + effect.rotation(weight)
                    if (sum.sqrLength().isFinite()) shake = sum
                }
                is VfxPostEffectNode -> effect.draw(point.subtract(modified.eye).toVector3f(), weight)?.let(posts::add)
            }
        }
    }
}

internal fun CameraContext.weight(
    settings: VfxViewSettings, point: Vec3, owner: Entity?, occluded: (Vec3) -> Boolean = { false },
): Float {
    if (!settings.audience.accepts(owner?.uuid, viewer?.uuid)) return 0f
    val influence = settings.influence
    val radius = settings.radius.takeIf { it.isFinite() && it > 0f } ?: 0f
    val delta = point.subtract(original.eye)
    val distance = delta.length()
    val weight = influence.weight((distance - radius).coerceAtLeast(0.0))
    if (weight <= 0f || distance <= radius) return weight
    if (influence.requireInView && !intersectsView(delta, radius)) return 0f
    if (!influence.requireLineOfSight) return weight
    fun clear(ray: Vec3): Boolean {
        val length = ray.length()
        if (length == 0.0) return true
        if (occluded(original.eye.add(ray))) return false
        if (level == null) return true
        val observer = viewer ?: return false
        return !UiPanelRaycast(observer, original.eye, ray.normalize()).isOccluded(length, owner)
    }
    if (clear(delta.scale(1.0 - radius / distance))) return weight
    if (radius == 0f) return 0f
    val orientation = original.orientation()
    for (axis in listOf(Vector3f(radius, 0f, 0f), Vector3f(0f, radius, 0f))) {
        val offset = Vec3(axis.rotate(orientation))
        for (ray in listOf(delta.add(offset), delta.subtract(offset))) {
            if ((!influence.requireInView || intersectsView(ray, 0f)) && clear(ray)) return weight
        }
    }
    return 0f
}

private fun CameraContext.intersectsView(delta: Vec3, radius: Float): Boolean {
    val p = delta.toVector3f().rotate(original.orientation().conjugate())
    val vertical = tan(Math.toRadians(original.fov.toDouble()) * 0.5).toFloat()
    fun inside(offset: Float, slope: Float) = abs(offset) + p.z * slope <= radius * sqrt(1f + slope * slope)
    return p.z <= radius && inside(p.x, vertical * aspect) && inside(p.y, vertical)
}
