package ru.hollowhorizon.hollowengine.common.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.client.scene.ClientModelMontage
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorDescription
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.Runtime
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scripting.annotations.Attach

/**
 * Plays one or more [MontageLayerSpec]s on a target model referenced by [target]
 * (or on its own [SceneObject] when [target] is null).
 */
@Registerable
@Attach(SceneObject::class)
@Syncable
@Serializable
@SerialName("hollowengine:montage")
@EditorIcon("hollowengine:textures/gui/icons/files/montage.svg")
@Runtime(ClientModelMontage::class, LogicalSide.CLIENT)
data class MontageComponent(
    val montages: List<MontageLayerSpec> = emptyList(),
    @EditorDescription("hollowengine.component.hollowengine.montage.target.hint")
    val target: SceneAddress? = null,
) {
    fun withMontage(montage: MontageLayerSpec): MontageComponent =
        copy(montages = montages.filterNot { it.id == montage.id } + montage)

    fun withoutMontage(layerId: String): MontageComponent =
        copy(montages = montages.filterNot { it.id == layerId })
}

/** Collects active [MontageLayerSpec]s from enabled [MontageComponent]s in this branch targeting [target]. */
internal fun SceneObject.activeMontageLayersFor(target: SceneObject): List<MontageLayerSpec> {
    val result = ArrayList<MontageLayerSpec>()
    fun visit(node: SceneObject) {
        if (!node.isActive) return
        for ((id, component) in node.components) {
            if (component !is MontageComponent || !node.componentEnabled(id) || component.montages.isEmpty()) continue
            val matches = when (val address = component.target) {
                null -> node === target
                else -> node.scene.resolve(address) === target
            }
            if (matches) result.addAll(component.montages)
        }
        for (child in node.physicalChildren) visit(child)
    }
    visit(this)
    return result
}

/** Whether any active node in this [SceneObject] subtree carries a non-empty enabled [MontageComponent]. */
internal fun SceneObject.hasActiveMontages(): Boolean {
    if (isRemoved || !isActive) return false
    for ((id, component) in components) {
        if (component is MontageComponent && componentEnabled(id) && component.montages.isNotEmpty()) return true
    }
    for (child in physicalChildren) {
        if (child.hasActiveMontages()) return true
    }
    return false
}
