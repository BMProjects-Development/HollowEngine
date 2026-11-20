package ru.hollowhorizon.hollowengine.common.scene.migration

import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneContext
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import ru.hollowhorizon.hollowengine.common.vfx.VfxEffect
import ru.hollowhorizon.hollowengine.common.vfx.VfxFormat

/** Isolates legacy binary NBT and JSON `.vfx` decoding/import from the scene-native path. */
internal object LegacyVfxMigration {
    fun readLegacyPrefab(bytes: ByteArray, text: String = bytes.decodeToString().removePrefix("\uFEFF")): ScenePrefab {
        if (ScenePrefab.isBinaryNbt(bytes)) return ScenePrefab.read(bytes.inputStream())
        if (text.isBlank()) return importEffect(VfxEffect.EMPTY)
        return importEffect(VfxFormat.read(text))
    }

    fun importEffect(legacy: VfxEffect): ScenePrefab = Scene(SceneContext.CLIENT_DATA).use { scene ->
        val root = scene.create("effect")
        VfxBranch.replace(root, legacy)
        ScenePrefab.capture(root)
    }
}
