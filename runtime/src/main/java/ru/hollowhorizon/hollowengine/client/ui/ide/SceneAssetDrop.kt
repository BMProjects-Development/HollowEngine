package ru.hollowhorizon.hollowengine.client.ui.ide

import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.client.ui.notification.HollowNotifications
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager.fromReadablePath
import ru.hollowhorizon.hollowengine.common.models.ModelPrefabImporter
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import ru.hollowhorizon.hollowengine.common.vfx.VfxFormat
import java.util.*

internal object SceneAssetDrop {
    fun accepts(file: HollowIdeFileDrag): Boolean =
        !file.isDirectory && (file.path.endsWith(ScenePrefab.EXTENSION, ignoreCase = true) || file.path.endsWith(
            VfxFormat.EXTENSION,
            ignoreCase = true
        ) || isModelFile(file.path))

    private fun isModelFile(path: String): Boolean = path.startsWith("assets/") && ModelPrefabImporter.isModelPath(path)

    fun assetReference(file: HollowIdeFileDrag): String? = when {
        file.isDirectory -> null
        file.path.endsWith(ScenePrefab.EXTENSION, ignoreCase = true) -> ScenePrefabs.resourceLocationOf(file.path)
            ?.toString()

        isModelFile(file.path) -> projectPathReference(file.path)
        else -> null
    }

    fun read(path: String): ScenePrefab? = when {
        path.endsWith(VfxFormat.EXTENSION, ignoreCase = true) -> VfxBranch.read(path.fromReadablePath().readBytes())
        path.endsWith(ScenePrefab.EXTENSION, ignoreCase = true) -> {
            val file = path.fromReadablePath()
            if (file.isFile && file.length() == 0L) ScenePrefab.empty() else file.inputStream().use(ScenePrefab::read)
        }

        else -> null
    }

    fun mountInsertion(file: HollowIdeFileDrag, owner: SceneObject): SceneEdit.Branch? {
        if (!accepts(file)) return null
        assetReference(file)?.let { ref -> return createMountBranch(file.path, ref, owner) }
        return insertion(file, owner)
    }

    fun insertion(file: HollowIdeFileDrag, owner: SceneObject): SceneEdit.Branch? {
        if (!accepts(file)) return null
        if (isModelFile(file.path)) {
            return createMountBranch(file.path, projectPathReference(file.path), owner)
        }
        return runCatching {
            read(file.path)?.insertion(owner, baseName(file.path))
        }.getOrElse { failure ->
            HollowNotifications.info("hollowengine.gui.ide.objects.prefab_read_failed".lang(failure.message.orEmpty()))
            null
        }
    }

    private fun createMountBranch(path: String, reference: String, owner: SceneObject): SceneEdit.Branch {
        val preferred = baseName(path)
        var name = preferred
        var suffix = 2
        while (owner.children.any { !it.isModelMount && it.name == name }) {
            name = "$preferred (${suffix++})"
        }
        val tag = CompoundTag().apply {
            putString("name", name)
            putBoolean("enabled", true)
            put("components", CompoundTag())
            SceneTreeData.writeSource(this, SceneSource(reference))
        }
        return SceneEdit.Branch(owner.address, UUID.randomUUID(), null, tag)
    }

    private fun baseName(path: String): String =
        path.substringAfterLast('/').substringBeforeLast('.').ifBlank { "object" }
}
