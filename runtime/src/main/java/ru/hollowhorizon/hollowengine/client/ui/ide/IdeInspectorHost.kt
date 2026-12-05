package ru.hollowhorizon.hollowengine.client.ui.ide

import androidx.compose.runtime.*
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.manager.AnimatorAssets
import ru.hollowhorizon.hollowengine.client.ui.ide.files.bytes
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.animation.AnimationAssets
import ru.hollowhorizon.hollowengine.common.animation.AnimationFormat
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import ru.hollowhorizon.hollowengine.common.models.Animator
import ru.hollowhorizon.hollowengine.common.models.AnimatorNbt
import ru.hollowhorizon.hollowengine.common.models.ModelPrefabImporter
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefabs
import ru.hollowhorizon.hollowengine.common.vfx.VfxFormat
import java.nio.file.Files

/**
 * What the IDE offers the fields of its inspector and previews: the assets of the loaded packs, and a tree to pick one
 * from, which the IDE opens over everything. A target that needs more (the entity editor lists the scripts of the server)
 * provides a host of its own inside its content.
 */
internal object IdeInspectorHost : InspectorHost {
    private val CreatableExtensions = setOf("animator", "anim", "prefab", "vfx")

    var pending by mutableStateOf<InspectorAssetRequest?>(null)

    override val canPickAssets: Boolean get() = true

    override val canOpenAssets: Boolean get() = true

    override fun pickAsset(request: InspectorAssetRequest) {
        pending = request
    }

    override fun openAsset(path: String): Boolean {
        val trimmed = path.trim()
        if (trimmed.isEmpty()) return false

        val localPath = resolveLocalProjectFile(trimmed)
        if (localPath != null) return HollowIdeOverlay.openPath(localPath)

        val location = ResourceLocation.tryParse(trimmed) ?: return false
        val candidates = if ('.' in location.path) {
            listOf(location)
        } else {
            listOf(location, location.withSuffix(AnimatorAssets.SUFFIX))
        }
        for (candidate in candidates) {
            val animator = AnimatorAssets.get(candidate)
            if (animator != null) {
                val virtualPath = "resource://animator/${candidate.namespace}/${candidate.path}"
                return HollowIdeOverlay.openVirtualAsset(virtualPath, "animator", AnimatorNbt.write(animator))
            }
            if (HollowIdeOverlay.openResourceAsset(candidate)) return true
        }
        return false
    }

    override fun canCreateAsset(extensions: List<String>): Boolean = firstCreatableExtension(extensions) != null

    override fun createAsset(extensions: List<String>, ownerAssetPath: String?): String? {
        val ext = firstCreatableExtension(extensions) ?: return null
        val owner = ownerAssetPath?.takeIf(::isCompanionOwner) ?: HollowIdeOverlay.activeProjectPath()
            ?.takeIf(::isCompanionOwner)
        val baseName = when (ext) {
            "animator" -> "animator"
            "anim" -> "animation"
            "vfx" -> "effect"
            else -> "prefab"
        }
        val targetPath = nextAvailablePath(ext, baseName, owner)
        val ownerRef = owner?.let(SceneAssetDrop::assetPathReference).orEmpty()
        val initialAnim = if (ext == "anim") AnimationAsset(previewTarget = ownerRef, duration = 5f) else null
        val bytes = when (ext) {
            "animator" -> AnimatorNbt.write(Animator())
            "anim" -> AnimationFormat.write(requireNotNull(initialAnim)).toByteArray(Charsets.UTF_8)
            else -> ScenePrefab.empty().bytes()
        }
        if (!HollowIdeOverlay.openOrCreate(targetPath) { bytes }) return null
        val reference = SceneAssetDrop.assetPathReference(targetPath) ?: return null
        when (ext) {
            "animator" -> ResourceLocation.tryParse(reference)?.let { AnimatorAssets.register(it, Animator()) }
            "anim" -> initialAnim?.let { AnimationAssets.put(reference, it) }
        }
        return reference
    }

    private fun firstCreatableExtension(extensions: List<String>): String? =
        extensions.map { it.trimStart('.').lowercase() }.firstOrNull { it in CreatableExtensions }

    private fun isCompanionOwner(path: String): Boolean =
        path.endsWith(ScenePrefab.EXTENSION, ignoreCase = true) || path.endsWith(
            VfxFormat.EXTENSION, ignoreCase = true
        ) || ModelPrefabImporter.isModelPath(path)

    private fun nextAvailablePath(ext: String, baseName: String, owner: String?): String {
        val rootDir = DirectoryManager.HOLLOW_ENGINE
        var index = 1
        while (true) {
            val stem = if (index == 1) baseName else "${baseName}_$index"
            val candidate = when {
                (ext == "animator" || ext == "anim") && owner != null -> CompanionMeta.subfilePath(owner, "$stem.$ext")
                ext == "prefab" -> "${ScenePrefabs.PREFIX}$stem.$ext"
                ext == "vfx" -> "assets/${ScenePrefabs.sandboxNamespace}/vfx/$stem.$ext"
                else -> "assets/${ScenePrefabs.sandboxNamespace}/animations/$stem.$ext"
            }
            if (!Files.exists(rootDir.resolve(candidate))) return candidate
            index++
        }
    }

    private fun resolveLocalProjectFile(raw: String): String? {
        val rootDir = DirectoryManager.HOLLOW_ENGINE
        val direct = raw.replace('\\', '/').trimStart('/')
        if (Files.isRegularFile(rootDir.resolve(direct))) return direct

        val loc = ResourceLocation.tryParse(raw) ?: return null
        val candidates = ArrayList<String>(4)
        if (loc.path.startsWith(ScenePrefabs.PREFIX)) {
            candidates += loc.path
            if ('.' !in loc.path) candidates += "${loc.path}${AnimatorAssets.SUFFIX}"
        }
        candidates += "assets/${loc.namespace}/${loc.path}"
        if ('.' !in loc.path) candidates += "assets/${loc.namespace}/${loc.path}${AnimatorAssets.SUFFIX}"
        return candidates.firstOrNull { Files.isRegularFile(rootDir.resolve(it)) }
    }
}

/** The inspector window: whatever was published last, with the IDE as its host. */
@Composable
internal fun IdeInspectorDock() {
    CompositionLocalProvider(LocalInspectorHost provides IdeInspectorHost) {
        InspectorPanel(
            target = InspectorSelection.current,
            empty = InspectorLang.nothingSelected,
            keepScroll = true,
        )
    }
}
