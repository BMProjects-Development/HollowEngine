package ru.hollowhorizon.hollowengine.client.ui.ide

import ru.hollowhorizon.hollowengine.client.ui.notification.HollowNotifications
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager.fromReadablePath
import ru.hollowhorizon.hollowengine.common.scene.SceneEdit
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import ru.hollowhorizon.hollowengine.common.vfx.VfxFormat

internal object SceneAssetDrop {
    fun accepts(file: HollowIdeFileDrag): Boolean =
        !file.isDirectory && (file.path.endsWith(ScenePrefab.EXTENSION, ignoreCase = true) || file.path.endsWith(
            VfxFormat.EXTENSION,
            ignoreCase = true
        ))

    fun read(path: String): ScenePrefab? = when {
        path.endsWith(VfxFormat.EXTENSION, ignoreCase = true) -> VfxBranch.read(path.fromReadablePath().readBytes())
        path.endsWith(ScenePrefab.EXTENSION, ignoreCase = true) -> {
            val file = path.fromReadablePath()
            if (file.isFile && file.length() == 0L) ScenePrefab.empty() else file.inputStream().use(ScenePrefab::read)
        }

        else -> null
    }

    fun insertion(file: HollowIdeFileDrag, owner: SceneObject): SceneEdit.Branch? {
        if (!accepts(file)) return null
        return runCatching {
            val name = file.path.substringAfterLast('/').substringBeforeLast('.').ifBlank { "object" }
            read(file.path)?.insertion(owner, name)
        }.getOrElse { failure ->
            HollowNotifications.info("hollowengine.gui.ide.objects.prefab_read_failed".lang(failure.message.orEmpty()))
            null
        }
    }
}
