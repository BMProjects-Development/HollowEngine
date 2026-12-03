package ru.hollowhorizon.hollowengine.common.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.client.scene.SceneAnimator
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorAsset
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorDescription
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorNotAnimated
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.AllowMultiple
import ru.hollowhorizon.hollowengine.common.scene.Runtime
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneObject

/**
 * Binds a `.animator` asset to a [SceneObject], driving animation playback on one target model
 * referenced by [target] (or on its own [SceneObject] when [target] is null).
 */
@Registerable
@AllowMultiple
@Syncable
@Serializable
@SerialName("hollowengine:animator")
@EditorIcon("hollowengine:textures/gui/icons/files/animator.svg")
@Runtime(SceneAnimator::class, LogicalSide.CLIENT)
data class AnimatorComponent(
    @EditorAsset("animator")
    @EditorNotAnimated
    val animator: String = "",
    @EditorDescription("hollowengine.component.hollowengine.animator.target.hint")
    @EditorNotAnimated
    val target: SceneAddress? = null,
    @EditorNotAnimated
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
    if (isRemoved || !isActive) return emptyList()
    val bindings = scene.activeBindings(AnimatorComponent::class)
    if (bindings.isEmpty()) return emptyList()
    val result = ArrayList<AnimatorLayerSpec>()
    for (ref in bindings) {
        val node = ref.owner as? SceneObject ?: continue
        if (node.isRemoved || !node.isInBranch(this)) continue
        val component = node.component(ref.id) as? AnimatorComponent ?: continue
        if (component.layers.isEmpty()) continue
        val matches = when (val address = component.target) {
            null -> node === target
            else -> node.resolveAddress(address) === target
        }
        if (matches) result.addAll(component.layers)
    }
    return result
}

/** Whether any active node in this [SceneObject] subtree carries an enabled [AnimatorComponent] with layers or a controller. */
internal fun SceneObject.hasActiveAnimators(): Boolean {
    if (isRemoved || !isActive) return false
    for (ref in scene.activeBindings(AnimatorComponent::class)) {
        val node = ref.owner as? SceneObject ?: continue
        if (node.isRemoved || !node.isInBranch(this)) continue
        val component = node.component(ref.id) as? AnimatorComponent ?: continue
        if (component.layers.isNotEmpty() || component.animator.isNotBlank()) return true
    }
    return false
}
