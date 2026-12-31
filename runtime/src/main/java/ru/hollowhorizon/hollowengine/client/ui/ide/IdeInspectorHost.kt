package ru.hollowhorizon.hollowengine.client.ui.ide

import androidx.compose.runtime.*
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.ui.inspector.*

/**
 * What the IDE offers the fields of its inspector and previews: the assets of the loaded packs, and a tree to pick one
 * from, which the IDE opens over everything. A target that needs more (the entity editor lists the scripts of the server)
 * provides a host of its own inside its content.
 */
internal object IdeInspectorHost : InspectorHost {
    var pending by mutableStateOf<InspectorAssetRequest?>(null)

    override val canPickAssets: Boolean get() = true

    override val canOpenAssets: Boolean get() = true

    override fun pickAsset(request: InspectorAssetRequest) {
        pending = request
    }

    override fun openAsset(path: String): Boolean {
        val trimmed = path.trim()
        if (trimmed.isEmpty()) return false

        val localPath = EditorAssetRegistry.resolveLocalProjectFile(trimmed)
        if (localPath != null) return HollowIdeOverlay.openPath(localPath)

        val location = ResourceLocation.tryParse(trimmed) ?: return false
        EditorAssetRegistry.resolveVirtual(location)?.let { virtual ->
            return HollowIdeOverlay.openVirtualAsset(virtual.virtualPath, virtual.fileTypeId, virtual.bytes)
        }
        return EditorAssetRegistry.resourceLocationCandidates(location).any(HollowIdeOverlay::openResourceAsset)
    }

    override fun canCreateAsset(extensions: List<String>): Boolean =
        EditorAssetRegistry.findCreatable(extensions) != null

    override fun createAsset(extensions: List<String>, ownerAssetPath: String?): String? {
        val type = EditorAssetRegistry.findCreatable(extensions) ?: return null
        val owner = ownerAssetPath?.takeIf(EditorAssetRegistry::supportsCompanionDir)
            ?: HollowIdeOverlay.activeProjectPath()?.takeIf(EditorAssetRegistry::supportsCompanionDir)
        val targetPath = EditorAssetRegistry.nextAvailablePath(type, owner)
        val reference = EditorAssetRegistry.pathToReference(targetPath) ?: return null
        val context = AssetCreateContext(
            ownerAssetPath = owner,
            ownerReference = owner?.let(EditorAssetRegistry::pathToReference),
            targetPath = targetPath,
            reference = reference,
        )
        val bytes = type.createBytes(context) ?: return null
        if (!HollowIdeOverlay.openOrCreate(targetPath) { bytes }) return null
        type.onCreated(context, bytes)
        return reference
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
