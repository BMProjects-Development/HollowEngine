package ru.hollowhorizon.hollowengine.common.scripting.story.functions.entities

import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.models.MaterialInstance
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import ru.hollowhorizon.hollowengine.common.models.TexturePresets
import ru.hollowhorizon.hollowengine.common.scene.SceneObject

/** Returns a dynamic player skin texture preset (`#skin` for local player, or `#skin:<player>`). */
fun skin(player: String? = null): String = TexturePresets.skin(player)

/** Returns a dynamic player cape texture preset (`#cape` for local player, or `#cape:<player>`). */
fun cape(player: String? = null): String = TexturePresets.cape(player)

/** Returns a dynamic player elytra texture preset (`#elytra` for local player, or `#elytra:<player>`). */
fun elytra(player: String? = null): String = TexturePresets.elytra(player)

/** Match the current component names in this branch, including materials with no mesh users. */
private fun SceneObject.editMaterials(name: String?, edit: (MaterialInstance) -> Unit) {
    if (isRemoved) return
    for (instance in components.values) {
        if (instance is MaterialInstance && (name == null || instance.name == name)) edit(instance)
    }
    for (child in children) child.editMaterials(name, edit)
}

/** Replaces every matching definition in place. A null name selects all materials. */
fun SceneObject.setMaterial(name: String?, material: MaterialSpec) =
    editMaterials(name) { it.overrideMaterial(material) }

fun Entity.setMaterial(name: String?, material: MaterialSpec) {
    sceneObjectOrNull?.setMaterial(name, material)
}

fun SceneObject.setMaterialTexture(name: String?, texture: String) = setMaterialTexture(name, TextureSource.Asset(texture))

fun SceneObject.setMaterialTexture(name: String?, texture: TextureSource) = editMaterials(name) {
    val current = it.material
    it.overrideMaterial(current.copy(textures = current.textures + (MaterialSpec.ALBEDO to texture)))
}

fun Entity.setMaterialTexture(name: String?, texture: String) = setMaterialTexture(name, TextureSource.Asset(texture))

fun Entity.setMaterialTexture(name: String?, texture: TextureSource) {
    sceneObjectOrNull?.setMaterialTexture(name, texture)
}

fun SceneObject.resetMaterials(name: String? = null) = editMaterials(name, MaterialInstance::resetMaterial)

fun Entity.resetMaterials(name: String? = null) {
    sceneObjectOrNull?.resetMaterials(name)
}
