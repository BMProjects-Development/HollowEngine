package ru.hollowhorizon.hollowengine.common.models

import ru.hollowhorizon.hollowengine.api.schema.ComponentSchema
import ru.hollowhorizon.hollowengine.api.schema.GeneratedAccess
import ru.hollowhorizon.hollowengine.api.schema.SchemaPath

/** Auto-key splits an edit into track and prefab writes. Unsupported shapes use the format's existing codec. */
internal object SchemaEdits {
    fun changed(before: Any, after: Any): List<String>? {
        if (before !is GeneratedAccess || after !is GeneratedAccess) return null
        val paths = mutableListOf<String>()
        return paths.takeIf { collect(before, after, "", paths) }
    }

    private fun collect(
        before: GeneratedAccess, after: GeneratedAccess, prefix: String, paths: MutableList<String>,
    ): Boolean {
        if (before.javaClass !== after.javaClass) return false
        for (field in requireNotNull(ComponentSchema.of(before)).fields) {
            if (!field.serialized) continue
            val left = before.heRead(field.index)
            val right = after.heRead(field.index)
            if (left == right) continue
            val path = prefix + field.key
            when {
                left is Float && right is Float || left is Boolean && right is Boolean -> paths += path
                left is GeneratedAccess && right is GeneratedAccess -> {
                    if (!collect(left, right, "$path.", paths)) return false
                }
                else -> return false
            }
        }
        return true
    }

    fun copy(from: Any, into: Any, names: Collection<String>): Any? {
        if (from !is GeneratedAccess || from.javaClass !== into.javaClass) return null
        var result = into
        for (name in names) {
            val path = SchemaPath.resolve(from, name.split('.')) ?: return null
            val value = path.read(from)
            if (value !is Float && value !is Boolean || !path.matches(result)) return null
            result = try {
                path.replace(result, value)
            } catch (_: IllegalArgumentException) {
                return null
            }
        }
        return result
    }
}
