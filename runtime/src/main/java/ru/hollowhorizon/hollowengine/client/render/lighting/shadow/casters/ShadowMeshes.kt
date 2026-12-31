package ru.hollowhorizon.hollowengine.client.render.lighting.shadow.casters

import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.FrustumIntersection
import org.joml.Matrix4f
import org.joml.Vector3d
import org.joml.Vector3dc
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.*
import ru.hollowhorizon.hollowengine.client.render.*
import ru.hollowhorizon.hollowengine.client.render.spatial.SpatialIndex
import ru.hollowhorizon.hollowengine.client.vfx.VfxScenes
import ru.hollowhorizon.hollowengine.client.vfx.vfxEffects
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneWorldSpace
import ru.hollowhorizon.hollowengine.common.scene.calculateBounds
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import java.util.IdentityHashMap

/** The same camera-space placement is used for the color pass and every light's material graph. */
internal class ShadowMesh(
    val scene: Scene, private val host: Entity?, private val space: SceneWorldSpace, val bounds: AABB?,
) {
    private var frame: RenderFrame? = null

    fun submit(eye: Vector3dc, tick: Float, view: RenderView) {
        if (scene.isClosed) return
        val draws = frame ?: RenderFrame(worldGeometry = true).also {
            frame = it
            if (host != null) RenderManager.poseShadowScene(host, scene, tick)
            scene.collectDraws(it, space.relativeTo(Matrix4f(), eye.x(), eye.y(), eye.z()))
        }
        // Only model geometry casts a shadow. Never execute arbitrary effects or post passes.
        draws.modelMeshesOrNull()?.flush(RenderPasses.OPAQUE, draws, view)
    }

    fun clear() = frame?.clear()
}

/** Build only when this view uses local shadows. Includes models whose hosts lie outside the light. */
internal class ShadowMeshes(level: ClientLevel, private val eye: Vector3dc, partialTick: Float) {
    private val byScene = IdentityHashMap<Scene, ShadowMesh>()
    private val bounded = SpatialIndex<ShadowMesh>()
    private val unbounded = ArrayList<ShadowMesh>()
    private val shape = FrustumIntersection()
    private val center = Vector3d()
    private val clip = Matrix4f()

    init {
        val view = WorldViews.current
        val visibility = view.visibility
        if (visibility.showsEntities) AttachmentRegistry.forEachSceneRoot(level) { entity, root ->
            if (visibility.shows(entity) && root.scene !in byScene) {
                include(root.scene, SceneWorldSpace.ofEntity(entity, partialTick), entity)
            }
        }
        for ((scene, space) in view.cameraScenes.orEmpty()) include(scene, space)
        VfxScenes.current()?.forEachPlayback { playback ->
            if (visibility.shows(playback.entity)) {
                val point = playback.position
                include(playback.scene, SceneWorldSpace(Vector3d(point.x, point.y, point.z)))
            }
        }
    }

    private fun include(scene: Scene, space: SceneWorldSpace, host: Entity? = null) {
        if (scene.isClosed || scene in byScene || !scene.hasDraws) return
        val particles = scene.vfxEffects?.emitters?.any { it.meshBranches.isNotEmpty() && it.particles.count > 0 } == true
        if (!particles && scene.activeBindings(Mesh::class).isEmpty()) return
        val bounds = when {
            particles || scene.meshExtent(includeVolumes = false) == MeshExtent.DISPLACED -> null
            host != null -> RenderManager.shadowBounds(host)
            else -> {
                val transform = TrsTransformF().setCompositionOf(Vec3f.ZERO, space.rotation, space.scale)
                var merged: AABB? = null
                for (root in scene.children) {
                    val local = root.calculateBounds() ?: continue
                    val box = buildNodeRenderBounds(local, transform)
                    merged = merged?.minmax(box) ?: box
                }
                merged?.move(space.position.x, space.position.y, space.position.z)
            }
        }
        val model = ShadowMesh(scene, host, space, bounds)
        byScene[scene] = model
        if (bounds == null) {
            unbounded.add(model)
        } else {
            val p = bounds.center
            val radius = p.distanceTo(Vec3(bounds.maxX, bounds.maxY, bounds.maxZ))
            bounded.place(model, Vec3f((p.x - eye.x()).toFloat(), (p.y - eye.y()).toFloat(),
                (p.z - eye.z()).toFloat()), radius.toFloat())
        }
    }

    fun collect(origin: Vec3, range: Float, into: MutableList<ShadowMesh>) {
        into.addAll(unbounded)
        val r2 = range.toDouble() * range
        shape.set(clip.setOrtho(-range, range, -range, range, -range, range))
        center.set(origin.x - eye.x(), origin.y - eye.y(), origin.z - eye.z())
        bounded.forEachCandidate(SceneWorldSpace.IDENTITY, center, shape) { mesh ->
            if (checkNotNull(mesh.bounds).distanceToSqr(origin) < r2) into.add(mesh)
        }
    }

    fun clear() = byScene.values.forEach { it.clear() }
}
