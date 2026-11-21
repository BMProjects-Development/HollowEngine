package ru.hollowhorizon.hollowengine.client.models.internal.v2

import ru.hollowhorizon.hollowengine.client.models.internal.extrusion.ExtrusionMesh
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.RenderPipeline
import ru.hollowhorizon.hollowengine.common.models.MeshExtrusionSpec
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import kotlin.math.abs

/**
 * Client-side geometry modifier applied in [order] to a [SceneObject]'s [MeshSurface]s
 * (for example, texel extrusion, elbow/knee seam welding, or subdivision).
 */
internal interface MeshModifier {
    val order: Int get() = 0
    val boundsMargin: Float get() = 0f

    fun bind(
        surfaces: List<MeshSurface>,
        poseNodes: () -> Map<Int, SceneObject>,
        onAppearanceChanged: () -> Unit,
    )

    fun collectCommands(pipeline: RenderPipeline)
}

internal fun SceneObject.meshModifiers(): List<MeshModifier> = components.keys.mapNotNull { id ->
    if (componentEnabled(id)) componentLifecycle(id) as? MeshModifier else null
}.sortedBy(MeshModifier::order)

internal fun SceneObject.meshModifierBoundsMargin(): Float {
    var margin = 0f
    for ((id, value) in components) {
        if (!componentEnabled(id)) continue
        val modifier = componentLifecycle(id) as? MeshModifier
        if (modifier != null) margin += modifier.boundsMargin
        else if (value is MeshExtrusionSpec) margin += abs(value.thickness) * ExtrusionMesh.MITER_LIMIT
    }
    return margin
}
