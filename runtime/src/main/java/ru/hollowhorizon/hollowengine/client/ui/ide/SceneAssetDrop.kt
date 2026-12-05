package ru.hollowhorizon.hollowengine.client.ui.ide

import net.minecraft.client.Minecraft
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.manager.AnimatorAssets
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.ui.notification.HollowNotifications
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.animation.AnimationAssets
import ru.hollowhorizon.hollowengine.common.animation.AnimationFormat
import ru.hollowhorizon.hollowengine.common.colliders.ServerColliderAssets
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager.fromReadablePath
import ru.hollowhorizon.hollowengine.common.models.AnimatorNbt
import ru.hollowhorizon.hollowengine.common.models.ModelMetadata
import ru.hollowhorizon.hollowengine.common.models.ModelPrefabImporter
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import ru.hollowhorizon.hollowengine.common.vfx.VfxFormat
import java.util.*

internal object SceneAssetDrop {
    fun accepts(file: HollowIdeFileDrag): Boolean =
        !file.isDirectory && (file.path.endsWith(ScenePrefab.EXTENSION, ignoreCase = true) || file.path.endsWith(
            VfxFormat.EXTENSION, ignoreCase = true
        ) || isModelFile(file.path))

    private fun isModelFile(path: String): Boolean = path.startsWith("assets/") && ModelPrefabImporter.isModelPath(path)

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
        if (path.endsWith(AnimationAssets.SUFFIX, ignoreCase = true) || path.endsWith(
                AnimationAssets.LEGACY_SUFFIX,
                ignoreCase = true
            )
        ) {
            val animId = animationReference(path)
            if (animId != null) {
                runCatching { AnimationFormat.read(path.fromReadablePath().readText()) }.onSuccess { asset ->
                    AnimationAssets.put(animId, asset)
                }
            }
            return
        }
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
        if (path.endsWith(AnimatorAssets.SUFFIX, ignoreCase = true)) {
            val animatorId = assetPathReference(path)?.let(ResourceLocation::tryParse)
            if (animatorId != null) {
                runCatching { AnimatorNbt.read(path.fromReadablePath().readBytes()) }.onSuccess { animator ->
                    AnimatorAssets.register(animatorId, animator)
                    ServerColliderAssets.invalidateAnimator(animatorId.toString())
                }
            }
            return
        }
        val id = effectReference(path) ?: return
        val client = Minecraft.getInstance()
        client.execute { ScenePrefabs.reloadEffect(id, LogicalSide.CLIENT, client.resourceManager) }
        client.singleplayerServer?.let { server ->
            server.execute { ScenePrefabs.reloadEffect(id, LogicalSide.SERVER, server.resourceManager) }
        }
    }

    fun animationReference(path: String): String? = assetPathReference(path)

    fun assetPathReference(path: String): String? {
        val normalized = path.replace('\\', '/').trimStart('/')
        return when {
            normalized.startsWith("assets/") -> projectPathReference(normalized).takeIf { ':' in it }
            normalized.startsWith(ScenePrefabs.PREFIX) -> ResourceLocation.tryBuild(
                ScenePrefabs.sandboxNamespace,
                normalized
            )?.toString()

            else -> null
        }
    }

    fun pasteCopyItem(owner: SceneObject, insert: (SceneEdit.Branch) -> Unit): UiDropdownItem? {
        val file = HollowIdeFileClipboard.copiedFile() ?: return null
        if (!file.isFile || !file.name.endsWith(VfxFormat.EXTENSION, ignoreCase = true)) return null
        val path = file.toPath().toAbsolutePath().normalize()
        val root = DirectoryManager.HOLLOW_ENGINE
        if (!path.startsWith(root)) return null
        val drag = HollowIdeFileDrag(root.relativize(path).toFile().invariantSeparatorsPath)
        return UiDropdownItem("hollowengine.gui.ide.objects.paste_effect_copy".lang) {
            copyInsertion(drag, owner)?.let(insert)
        }
    }

    fun read(path: String): ScenePrefab? = when {
        path.endsWith(VfxFormat.EXTENSION, ignoreCase = true) -> VfxBranch.read(path.fromReadablePath().readBytes())
        path.endsWith(ScenePrefab.EXTENSION, ignoreCase = true) -> {
            val file = path.fromReadablePath()
            if (file.isFile && file.length() == 0L) ScenePrefab.empty() else file.inputStream().use(ScenePrefab::read)
        }

        else -> null
    }

    fun mountInsertion(file: HollowIdeFileDrag, owner: SceneObject, linkPrefabs: Boolean = true): SceneEdit.Branch? {
        if (!accepts(file)) return null
        if (file.path.endsWith(VfxFormat.EXTENSION, ignoreCase = true) && effectReference(file.path) == null) {
            HollowNotifications.info("hollowengine.gui.ide.objects.effect_needs_asset_path".lang)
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
            val copy = if (file.path.endsWith(VfxFormat.EXTENSION, ignoreCase = true)) {
                prefab.independentCopy(owner.scene.context.side)
            } else prefab
            copy.insertion(owner, baseName(file.path))
        }.getOrElse { failure ->
            HollowNotifications.info("hollowengine.gui.ide.objects.prefab_read_failed".lang(failure.message.orEmpty()))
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
        val tag = SceneTreeData.branchTag(name = name, base = reference)
        return SceneEdit.Branch(owner.address, UUID.randomUUID(), null, tag)
    }

    private fun baseName(path: String): String =
        path.substringAfterLast('/').substringBeforeLast('.').ifBlank { "object" }
}
