package ru.hollowhorizon.hollowengine.client.ui.ide

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.ui.inspector.EditorAssetRegistry
import ru.hollowhorizon.hollowengine.client.ui.notification.HollowNotifications
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.colliders.ServerColliderAssets
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager.fromReadablePath
import ru.hollowhorizon.hollowengine.common.models.ModelMetadata
import ru.hollowhorizon.hollowengine.common.models.ModelArmature
import ru.hollowhorizon.hollowengine.common.models.ModelPrefabImporter
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.vfx.VfxFormat
import java.util.*
import ru.hollowhorizon.hollowengine.generated.Lang

internal object SceneAssetDrop {
    fun accepts(file: HollowIdeFileDrag): Boolean =
        !file.isDirectory && file.path.startsWith("assets/") &&
            (file.path.endsWith(ScenePrefab.EXTENSION, ignoreCase = true) ||
                file.path.endsWith(VfxFormat.EXTENSION, ignoreCase = true) ||
                isModelFile(file.path))

    private fun isModelFile(path: String): Boolean = path.startsWith("assets/") && ModelPrefabImporter.isModelPath(path)

    fun accepts(file: HollowIdeFileDrag, owner: SceneObject): Boolean {
        if (!accepts(file)) return false
        val type = if (isModelFile(file.path)) ModelArmature::class.java else null
        if (ComponentPath.of(owner).childProblem(type) != null) return false
        if (!file.path.endsWith(ScenePrefab.EXTENSION, ignoreCase = true)) return true
        val reference = assetReference(file) ?: return false
        return ScenePrefabs.get(reference, owner.scene.context.side)?.childProblem(owner) == null
    }

    fun assetReference(file: HollowIdeFileDrag): String? = when {
        file.isDirectory -> null
        file.path.endsWith(ScenePrefab.EXTENSION, ignoreCase = true) -> ScenePrefabs.resourceLocationOf(file.path)
            ?.toString()

        isModelFile(file.path) -> projectPathReference(file.path)
        else -> effectReference(file.path)?.toString()
    }

    fun effectReference(path: String): ResourceLocation? =
        if (path.startsWith("assets/") && path.endsWith(VfxFormat.EXTENSION)) {
            val reference = projectPathReference(path)
            reference.takeIf { it.indexOf(':') > 0 }?.let(ResourceLocation::tryParse)
        } else null

    fun onLocalFileSaved(path: String) {
        if (CompanionMeta.isCompanionIndexPath(path)) {
            val ownerPath = CompanionMeta.ownerAssetPathOf(path)
            if (ownerPath != null && isModelFile(ownerPath)) {
                val modelId = ResourceLocation.tryParse(projectPathReference(ownerPath))
                if (modelId != null) {
                    val metadata = runCatching {
                        ModelMetadata.parse(path.fromReadablePath().readText(), modelId.toString())
                    }.getOrDefault(ModelMetadata.EMPTY)
                    HollowModelManager.updateMetadata(modelId, metadata)
                    ServerColliderAssets.invalidate(modelId.toString())
                }
            }
            return
        }
        EditorAssetRegistry.onLocalFileSaved(path)
    }

    fun animationReference(path: String): String? = assetPathReference(path)

    fun assetPathReference(path: String): String? = EditorAssetRegistry.pathToReference(path)

    fun pasteCopyItem(owner: SceneObject, insert: (SceneEdit.Branch) -> Unit): UiDropdownItem? {
        if (ComponentHierarchy.childProblem(owner) != null) return null
        val file = HollowIdeFileClipboard.copiedFile() ?: return null
        if (!file.isFile || !file.name.endsWith(VfxFormat.EXTENSION, ignoreCase = true)) return null
        val path = file.toPath().toAbsolutePath().normalize()
        val root = DirectoryManager.HOLLOW_ENGINE
        if (!path.startsWith(root)) return null
        val drag = HollowIdeFileDrag(root.relativize(path).toFile().invariantSeparatorsPath)
        return UiDropdownItem(Lang.Hollowengine.Gui.Ide.Objects.PASTE_EFFECT_COPY.lang) {
            copyInsertion(drag, owner)?.let(insert)
        }
    }

    fun read(path: String): ScenePrefab? = when {
        path.endsWith(VfxFormat.EXTENSION, ignoreCase = true) || path.endsWith(ScenePrefab.EXTENSION, ignoreCase = true) -> {
            val file = path.fromReadablePath()
            if (file.isFile && file.length() == 0L) ScenePrefab.empty() else file.inputStream().use(ScenePrefab::read)
        }

        else -> null
    }

    fun mountInsertion(file: HollowIdeFileDrag, owner: SceneObject, linkPrefabs: Boolean = true): SceneEdit.Branch? {
        if (!accepts(file, owner)) return null
        if (file.path.endsWith(VfxFormat.EXTENSION, ignoreCase = true) && effectReference(file.path) == null) {
            HollowNotifications.info(Lang.Hollowengine.Gui.Ide.Objects.EFFECT_NEEDS_ASSET_PATH.lang)
            return null
        }
        if (linkPrefabs || !file.path.endsWith(ScenePrefab.EXTENSION, ignoreCase = true)) {
            assetReference(file)?.let { return createMountBranch(file.path, it, owner) }
        }
        return copyInsertion(file, owner)
    }

    fun copyInsertion(file: HollowIdeFileDrag, owner: SceneObject): SceneEdit.Branch? {
        return runCatching {
            val prefab = read(file.path) ?: return null
            prefab.childProblem(owner)?.let { throw IllegalArgumentException(it) }
            val copy = prefab.independentCopy(owner.scene.context.side)
            copy.insertion(owner, baseName(file.path))
        }.getOrElse { failure ->
            HollowNotifications.info(Lang.Hollowengine.Gui.Ide.Objects.PREFAB_READ_FAILED.lang(failure.message.orEmpty()))
            null
        }
    }

    private fun createMountBranch(path: String, reference: String, owner: SceneObject): SceneEdit.Branch {
        val preferred = baseName(path)
        var name = preferred
        var suffix = 2
        while (owner.children.any { it.name == name }) {
            name = "$preferred (${suffix++})"
        }
        val tag = ScenePrefab.of(base = reference)
        return SceneEdit.Branch(owner.address, name, null, tag)
    }

    private fun baseName(path: String): String =
        path.substringAfterLast('/').substringBeforeLast('.').ifBlank { "object" }
}
