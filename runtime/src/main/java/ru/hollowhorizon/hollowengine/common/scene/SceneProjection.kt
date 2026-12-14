package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.api.schema.SchemaValues
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF

/** Excludes transient changes from network snapshots and world saves without mutating live objects. */
internal interface SceneProjection {
    fun includes(node: SceneObject): Boolean
    fun includes(entry: ComponentEntry): Boolean
    fun pose(node: SceneObject): TrsTransformF?
    fun enabled(node: SceneObject): Boolean
    fun enabled(entry: ComponentEntry): Boolean
    fun fields(entry: ComponentEntry): SchemaValues?
    fun received(node: SceneObject)
    fun received(entry: ComponentEntry, keys: Set<String>, structural: Boolean = false)
}
