package ru.hollowhorizon.hollowengine.common.scripting.story.functions.entities

import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.models.MaterialInstance
import ru.hollowhorizon.hollowengine.common.models.MaterialRef
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.TexturePresets
import ru.hollowhorizon.hollowengine.common.scene.ComponentConfig
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.createDefaultComponent

/** Returns a dynamic player skin texture preset (`#skin` for local player, or `#skin:<player>`). */
fun skin(player: String? = null): String = TexturePresets.skin(player)

/** Returns a dynamic player cape texture preset (`#cape` for local player, or `#cape:<player>`). */
fun cape(player: String? = null): String = TexturePresets.cape(player)

/** Returns a dynamic player elytra texture preset (`#elytra` for local player, or `#elytra:<player>`). */
fun elytra(player: String? = null): String = TexturePresets.elytra(player)

/** Resolve the authored slot even when a previous override replaced the mesh reference. */
private fun SceneObject.editMaterials(slot: String?, material: MaterialRef?) {
    if (isRemoved) return
    val replaced = mutableSetOf<MaterialInstance>()
    fun visit(node: SceneObject) {
        for ((id, mesh) in node.components) {
            if (mesh !is Mesh) continue
            val default = when (val value = node.createDefaultComponent(id)?.data) {
                is Mesh -> value.material
                is ComponentConfig -> value[Mesh::material]
                else -> null
            }
            val ref = (default as? MaterialRef.Instance) ?: mesh.material as? MaterialRef.Instance
            val instance = ref?.target?.resolve<MaterialInstance>(node)
            if (slot != null && instance?.name != slot) continue
            val target = instance?.sceneObject
            if (target != null && target.isInBranch(this@editMaterials) && material !is MaterialRef.Instance) {
                val original = when (val value = target.createDefaultComponent(instance.componentId)?.data) {
                    is MaterialInstance -> value.material
                    is ComponentConfig -> value[MaterialInstance::material]
                    else -> null
                }
                val next = when (material) {
                    is MaterialRef.Resource -> MaterialSpec(graph = material.id)
                    is MaterialRef.Inline -> material.material
                    else -> original
                }
                if (next != null) {
                    if (replaced.add(instance) && instance.material != next) instance.material = next
                    if (mesh.material != ref) mesh.material = ref
                    continue
                }
            }
            val next = material ?: default ?: MaterialRef.Default
            if (mesh.material != next) mesh.material = next
        }
        for (child in node.physicalChildren) visit(child)
    }
    visit(this)
}

/** A branch override never mutates a shared instance owned outside that branch. */
fun SceneObject.setMaterial(material: MaterialRef, slot: String? = null) = editMaterials(slot, material)

fun Entity.setMaterial(material: MaterialRef, slot: String? = null) {
    sceneObjectOrNull?.setMaterial(material, slot)
}

fun SceneObject.resetMaterials(slot: String? = null) = editMaterials(slot, null)

fun Entity.resetMaterials(slot: String? = null) {
    sceneObjectOrNull?.resetMaterials(slot)
}
