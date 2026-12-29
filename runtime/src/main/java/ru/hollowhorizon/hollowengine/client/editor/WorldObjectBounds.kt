package ru.hollowhorizon.hollowengine.client.editor

import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.AABB
import ru.hollowhorizon.hollowengine.client.decals.DecalExtents
import ru.hollowhorizon.hollowengine.client.decals.DecalShapes
import ru.hollowhorizon.hollowengine.client.render.buildNodeRenderBounds
import ru.hollowhorizon.hollowengine.client.scene.ensureModelsReady
import ru.hollowhorizon.hollowengine.client.utils.math.asMatrix4f
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxDecalNode
import ru.hollowhorizon.hollowengine.common.colliders.resolveNodeWorldTransform
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.forEachBounded
import ru.hollowhorizon.hollowengine.common.utils.math.BoundsBuilder
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF

internal fun SceneObject.selectionBounds(host: Entity, partialTick: Float): AABB? {
    ensureModelsReady()
    return selectionBounds(resolveNodeWorldTransform(host, partialTick))
}

/** Unrendered projectors use a compact source volume. Picking never traces the world again. */
internal fun SceneObject.selectionBounds(placement: TrsTransformF): AABB? {
    val local = BoundsBuilder()
    var projections: BoundsBuilder? = null
    forEachBounded { node, component ->
        if (component is Decal) {
            if (component.width <= 0f) return@forEachBounded
            val matrix = placement.matrixF.asMatrix4f().setTranslation(0f, 0f, 0f).mul(node.worldTransform.asMatrix4f())
            val extent = (component.clientRuntime as? VfxDecalNode)?.worldExtent
                ?: DecalExtents.of(node, component, matrix, null)
            if (extent.length <= 0f) return@forEachBounded
            val bounds = projections ?: BoundsBuilder().also { projections = it }
            DecalShapes.includeBounds(matrix.mul(DecalShapes.unitCube(component, extent)), bounds)
        } else {
            component.includeBounds(node, local)
        }
    }
    val geometry = local.build()?.let { buildNodeRenderBounds(it, placement) }
    val origin = placement.translation
    val decals = projections?.build()?.toAABB()?.move(origin.x.toDouble(), origin.y.toDouble(), origin.z.toDouble())
    return if (geometry != null && decals != null) geometry.minmax(decals) else geometry ?: decals
}
