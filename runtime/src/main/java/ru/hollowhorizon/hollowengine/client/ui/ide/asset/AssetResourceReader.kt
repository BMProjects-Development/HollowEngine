package ru.hollowhorizon.hollowengine.client.ui.ide.asset

import net.minecraft.server.packs.resources.ResourceManager
import ru.hollowhorizon.hollowengine.client.ui.ide.files.bytes
import ru.hollowhorizon.hollowengine.common.data.HOLLOW_ENGINE_FOLDER_PACK_ID
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefabs
import ru.hollowhorizon.hollowengine.common.vfx.VfxFormat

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

    val packs = listPacks().use { stream -> stream.toList() }
    for (pack in packs.asReversed()) {
        if (pack.packId() == HOLLOW_ENGINE_FOLDER_PACK_ID) continue
        val supplier = pack.getResource(scope.packType, file.location) ?: continue
        return supplier.get().use { it.readAllBytes() }
    }
    val effect = file.location
    if (effect.path.endsWith(VfxFormat.EXTENSION)) {
        ScenePrefabs.source(effect.namespace)?.read(effect)?.let { return it.bytes() }
    }
    error("No original resource exists below the HollowEngine override")
}
