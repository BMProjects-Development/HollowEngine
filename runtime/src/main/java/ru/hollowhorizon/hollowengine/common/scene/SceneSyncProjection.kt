package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.api.schema.SchemaValues
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF

/** Projects transient scene changes out of a network snapshot without touching live objects. */
internal interface SceneSyncProjection {
    fun includes(node: SceneObject): Boolean
    fun pose(node: SceneObject): TrsTransformF?
    fun enabled(node: SceneObject): Boolean
    fun enabled(entry: ComponentEntry): Boolean
    fun fields(entry: ComponentEntry): SchemaValues?
    fun received(node: SceneObject)
    fun received(entry: ComponentEntry, keys: Set<String>, structural: Boolean = false)
}
