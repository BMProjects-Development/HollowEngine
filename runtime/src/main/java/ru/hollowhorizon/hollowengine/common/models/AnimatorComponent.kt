package ru.hollowhorizon.hollowengine.common.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.client.scene.ClientModelAnimator
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorAsset
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorDescription
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.Runtime
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scripting.annotations.Attach

/**
 * Binds a `.animator` asset to a [SceneObject], driving animation playback on one target model
 * referenced by [target] (or on its own [SceneObject] when [target] is null).
 */
@Registerable
@Attach(SceneObject::class)
@Syncable
@Serializable
@SerialName("hollowengine:animator")
@EditorIcon("hollowengine:textures/gui/icons/files/animator.svg")
@Runtime(ClientModelAnimator::class, LogicalSide.CLIENT)
data class AnimatorComponent(
    @EditorAsset("animator")
    val animator: String = "",
    @EditorDescription("hollowengine.component.hollowengine.animator.target.hint")
    val target: SceneAddress? = null,
    val layers: List<AnimatorLayerSpec> = emptyList(),
) {
    fun withLayer(layer: AnimatorLayerSpec): AnimatorComponent =
        copy(layers = layers.filterNot { it.id == layer.id } + layer)

    fun withoutLayer(layerId: String): AnimatorComponent =
        copy(layers = layers.filterNot { it.id == layerId })

    fun withoutClip(animation: String): AnimatorComponent =
        copy(layers = layers.filterNot { it is ClipAnimationLayerSpec && it.animation == animation })
}

/** Collects extra [AnimatorLayerSpec]s from active [AnimatorComponent]s in this branch targeting [target]. */
internal fun SceneObject.activeAnimatorLayersFor(target: SceneObject): List<AnimatorLayerSpec> {
    val result = ArrayList<AnimatorLayerSpec>()
    fun visit(node: SceneObject) {
        if (!node.isActive) return
        for ((id, component) in node.components) {
            if (component !is AnimatorComponent || !node.componentEnabled(id) || component.layers.isEmpty()) continue
            val matches = when (val address = component.target) {
                null -> node === target
                else -> node.scene.resolve(address) === target
            }
            if (matches) result.addAll(component.layers)
        }
        for (child in node.physicalChildren) visit(child)
    }
    visit(this)
    return result
}
