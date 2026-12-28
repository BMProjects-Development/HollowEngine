package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.api.schema.SchemaPath
import ru.hollowhorizon.hollowengine.api.schema.SchemaValues

/** Excludes transient changes from network snapshots and world saves without mutating live objects. */
internal interface SceneProjection {
    fun includes(entry: ComponentEntry): Boolean
    fun enabled(node: SceneObject): Boolean
    fun enabled(entry: ComponentEntry): Boolean
    fun projects(entry: ComponentEntry, index: Int): Boolean
    fun fields(entry: ComponentEntry): SchemaValues?
    fun authored(entry: ComponentEntry, path: SchemaPath, before: Any?, after: Any?)
    fun received(node: SceneObject)
    fun received(entry: ComponentEntry, keys: Set<String>, structural: Boolean = false)
}
