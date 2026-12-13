package ru.hollowhorizon.hollowengine.common.scripting.story.functions.entities

import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.models.MaterialRef
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.TexturePresets
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.defaultComponents

/** Returns a dynamic player skin texture preset (`#skin` for local player, or `#skin:<player>`). */
fun skin(player: String? = null): String = TexturePresets.skin(player)

/** Returns a dynamic player cape texture preset (`#cape` for local player, or `#cape:<player>`). */
fun cape(player: String? = null): String = TexturePresets.cape(player)

/** Returns a dynamic player elytra texture preset (`#elytra` for local player, or `#elytra:<player>`). */
fun elytra(player: String? = null): String = TexturePresets.elytra(player)

/** Replaces [Mesh.material] on active [Mesh] components in this branch (optionally filtered by model slot [slot]). */
fun SceneObject.setMaterial(material: MaterialRef, slot: String? = null) {
    if (isRemoved) return
    for ((id, component) in components) {
        if (component !is Mesh) continue
        if (slot != null && (component.material as? MaterialRef.Model)?.name != slot) continue
        if (component.material != material) setComponent(id, component.copy(material = material))
    }
    for (child in physicalChildren) child.setMaterial(material, slot)
}

/** Replaces [Mesh.material] on active [Mesh] components inside this entity's scene hierarchy. */
fun Entity.setMaterial(material: MaterialRef, slot: String? = null) {
    sceneObjectOrNull?.setMaterial(material, slot)
}

/** Restores overridden [Mesh.material] values in this branch back to their default materials. */
fun SceneObject.resetMaterials(slot: String? = null) {
    if (isRemoved) return
    for ((id, component) in components) {
        if (component !is Mesh) continue
        val defaultMesh = defaultComponents?.get(id)?.value as? Mesh
        val targetMaterial = defaultMesh?.material ?: MaterialRef.Default
        if (slot != null && (defaultMesh?.material as? MaterialRef.Model)?.name != slot &&
            (component.material as? MaterialRef.Model)?.name != slot
        ) continue
        if (component.material != targetMaterial) setComponent(id, component.copy(material = targetMaterial))
    }
    for (child in physicalChildren) child.resetMaterials(slot)
}

/** Restores overridden [Mesh.material] values inside this entity's scene hierarchy. */
fun Entity.resetMaterials(slot: String? = null) {
    sceneObjectOrNull?.resetMaterials(slot)
}
