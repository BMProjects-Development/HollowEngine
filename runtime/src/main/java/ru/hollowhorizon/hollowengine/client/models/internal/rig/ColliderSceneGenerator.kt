package ru.hollowhorizon.hollowengine.client.models.internal.rig

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionHandle
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionPoints
import ru.hollowhorizon.hollowengine.common.colliders.BoxShapeSpec
import ru.hollowhorizon.hollowengine.common.colliders.Collider
import ru.hollowhorizon.hollowengine.common.colliders.ColliderShapeSpec
import ru.hollowhorizon.hollowengine.common.models.modelSource
import ru.hollowhorizon.hollowengine.common.models.poseName
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.rl

/**
 * Picks a shape for geometry a collider is fitted around: [corners] are corners of every piece of it, in the
 * bone's space, and [box] the surrounding box all, which collider fills. Null leaves choice to others.
 */
fun interface ColliderFitter {
    fun fit(corners: List<Vec3f>, box: BoneBounds): ColliderShapeSpec?
}

/** Picks a [ColliderShapeSpec] for a procedural [ru.hollowhorizon.hollowengine.common.models.MeshSource.Procedural] asset ID. */
fun interface ProceduralColliderFitter {
    fun fit(meshId: ResourceLocation, box: BoneBounds): ColliderShapeSpec?
}

/** Who picks collider shapes for geometry; with none that has an opinion, a collider is its whole box. */
object ColliderFitters {
    val point = ExtensionPoints.create<ColliderFitter>("hollowengine:rig/collider_fitters".rl)
    val proceduralPoint = ExtensionPoints.create<ProceduralColliderFitter>("hollowengine:scene/procedural_collider_fitters".rl)

    fun register(id: String, fitter: ColliderFitter): ExtensionHandle = point.register(id.rl, fitter)

    fun registerProcedural(id: String, fitter: ProceduralColliderFitter): ExtensionHandle =
        proceduralPoint.register(id.rl, fitter)

    fun fit(
        corners: List<Vec3f>,
        box: BoneBounds,
        proceduralMeshId: ResourceLocation? = null,
    ): ColliderShapeSpec {
        if (proceduralMeshId != null) {
            proceduralPoint.extensions.firstNotNullOfOrNull { it.fit(proceduralMeshId, box) }?.let { return it }
        }
        return point.extensions.firstNotNullOfOrNull { it.fit(corners, box) } ?: BoxShapeSpec
    }
}

/**
 * Generates [Collider] components directly onto [SceneObject] nodes based on enabled `Mesh` geometry.
 */
object ColliderSceneGenerator : SceneGenerator {
    const val ID = "hollowengine:rig/colliders_from_geometry"

    /** Nodes smaller than this hold a finger or an eye, not something worth aiming at. */
    private const val MIN_SIZE = 0.04f

    override fun generate(root: SceneObject): List<GeneratedComponent> {
        val geometry = SceneMeshGeometry.collect(root)
        if (geometry.isEmpty()) return emptyList()
        val taken = collectTakenColliderIds(root)
        return buildList {
            for ((target, geom) in geometry) {
                if (target.hasEnabledCollider()) continue
                val baseName = if (target.modelSource != null) target.poseName else target.name
                val collider = fit(
                    freeName(baseName, taken),
                    geom.corners,
                    geom.proceduralMeshId,
                ) ?: continue
                taken += collider.id
                add(GeneratedComponent(target, collider))
            }
        }
    }

    /** A collider named [id] around [corners], in the shape that fits them best; null for geometry too small to aim at. */
    fun fit(id: String, corners: List<Vec3f>, proceduralMeshId: ResourceLocation? = null): Collider? {
        if (corners.isEmpty()) return null
        val box = BoneBounds.around(corners)
        if (box.largestSide < MIN_SIZE) return null
        val size = box.size
        return Collider(
            id = id,
            offset = box.center,
            size = Vec3f(size.x.coerceAtLeast(MIN_SIZE), size.y.coerceAtLeast(MIN_SIZE), size.z.coerceAtLeast(MIN_SIZE)),
            shape = ColliderFitters.fit(corners, box, proceduralMeshId),
        )
    }

    fun freeName(base: String, taken: Set<String>): String {
        if (base !in taken) return base
        var index = 2
        while ("$base$index" in taken) index++
        return "$base$index"
    }

    private fun SceneObject.hasEnabledCollider(): Boolean =
        components.any { (id, value) -> value is Collider && componentEnabled(id) }

    fun collectTakenColliderIds(root: SceneObject): MutableSet<String> {
        val taken = HashSet<String>()
        val persistentOnly = root.isPersistent
        fun visit(node: SceneObject) {
            if (node.isRemoved || !node.isActive) return
            if (persistentOnly && !node.isPersistent) return
            for ((id, value) in node.components) {
                if (value is Collider && node.componentEnabled(id)) taken += value.id
            }
            for (child in node.children) visit(child)
        }
        visit(root)
        return taken
    }
}
