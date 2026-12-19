package ru.hollowhorizon.hollowengine.client.ui.ide.files

import ru.hollowhorizon.hollowengine.common.scene.SceneEdit

internal enum class SceneChange {
    TRANSFORM, HIERARCHY, COMPONENTS, PROPERTIES, ACTIVITY, SOURCE
}

internal fun SceneEdit.channels(): Array<SceneChange> = when (this) {
    is SceneEdit.Pose -> arrayOf(SceneChange.TRANSFORM)
    is SceneEdit.Enable -> arrayOf(SceneChange.ACTIVITY)
    is SceneEdit.Rename, is SceneEdit.Move, is SceneEdit.Branch -> arrayOf(SceneChange.HIERARCHY)
    is SceneEdit.Source -> arrayOf(SceneChange.SOURCE)
    is SceneEdit.Component -> when {
        before == null || after == null || before.getString("type") != after.getString("type") ->
            arrayOf(SceneChange.COMPONENTS)
        before.getBoolean("enabled") == after.getBoolean("enabled") -> arrayOf(SceneChange.PROPERTIES)
        before.get("data") == after.get("data") -> arrayOf(SceneChange.ACTIVITY)
        else -> arrayOf(SceneChange.ACTIVITY, SceneChange.PROPERTIES)
    }
}
