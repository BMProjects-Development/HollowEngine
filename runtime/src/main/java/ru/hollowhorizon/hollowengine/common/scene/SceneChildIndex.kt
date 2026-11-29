package ru.hollowhorizon.hollowengine.common.scene

/**
 * Per-parent lookup index tracking imported child segments and authored sibling names.
 */
internal class SceneChildIndex(private val persistent: Boolean) {
    val imported = HashMap<ScenePathSegment, SceneObject>()
    val createdNames = HashSet<String>()

    fun add(child: SceneObject) {
        if (child.isPersistent != persistent) return
        if (child.createdId == null) imported[ScenePathSegment(child.name, child.occurrence)] = child
        else createdNames.add(child.name)
    }

    fun remove(child: SceneObject) {
        if (child.isPersistent != persistent) return
        if (child.createdId == null) imported.remove(ScenePathSegment(child.name, child.occurrence))
        else createdNames.remove(child.name)
    }

    fun promote(oldSegment: ScenePathSegment, child: SceneObject) {
        imported.remove(oldSegment)
        if (child.isPersistent == persistent) createdNames.add(child.name)
    }
}

internal fun SceneObject.resolveChild(segment: ScenePathSegment): SceneObject? =
    importedChild(segment)
        ?: children.firstOrNull { it.isPersistent && it.createdId != null && it.name == segment.name && segment.occurrence == 1 }
        ?: children.firstOrNull { !it.isPersistent && it.createdId != null && it.name == segment.name && segment.occurrence == 1 }

internal fun SceneObject.resolveRelative(path: List<ScenePathSegment>): SceneObject? {
    var current: SceneObject = this
    for (segment in path) current = current.resolveChild(segment) ?: return null
    return current
}
