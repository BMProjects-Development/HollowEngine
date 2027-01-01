package ru.hollowhorizon.hollowengine.client.ui.ide.asset

import net.minecraft.server.packs.resources.IoSupplier
import net.minecraft.server.packs.resources.ResourceManager
import ru.hollowhorizon.hollowengine.client.ui.ide.files.bytes
import ru.hollowhorizon.hollowengine.common.data.HOLLOW_ENGINE_FOLDER_PACK_ID
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.utils.resourceLayers
import ru.hollowhorizon.hollowengine.common.vfx.VfxFormat
import java.io.InputStream

internal fun AssetFile.decodeScene(bytes: ByteArray): ByteArray =
    if ((location.path.endsWith(VfxFormat.EXTENSION) || location.path.endsWith(ScenePrefab.EXTENSION)) &&
        ScenePrefab.isBinaryNbt(bytes)
    ) ScenePrefab.read(bytes).bytes()
    else bytes

internal fun ResourceManager.readAsset(
    scope: AssetResourceScope,
    file: AssetFile,
    original: Boolean = false,
): ByteArray {
    if (!original) {
        return getResource(file.location).orElseThrow().open().use { it.readAllBytes() }
    }

    val supplier = originalResource(scope, file) ?: error("No original resource exists below the HollowEngine override")
    return supplier.get().use { it.readAllBytes() }
}

internal fun ResourceManager.originalResource(scope: AssetResourceScope, file: AssetFile): IoSupplier<InputStream>? {
    if (file.sourcePackId != HOLLOW_ENGINE_FOLDER_PACK_ID || file.lowerPackIds.isEmpty()) return null
    val layers = resourceLayers()
    val project = layers.indexOfLast { it.packId() == HOLLOW_ENGINE_FOLDER_PACK_ID }
    if (project < 1 || layers[project].getResource(scope.packType, file.location) == null) return null
    return layers.take(project).asReversed().firstNotNullOfOrNull { layer ->
        if (layer.packId() in file.lowerPackIds) layer.getResource(scope.packType, file.location) else null
    }
}
