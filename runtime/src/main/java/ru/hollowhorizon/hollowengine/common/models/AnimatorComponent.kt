package ru.hollowhorizon.hollowengine.common.models

import kotlinx.serialization.SerialName
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.client.scene.SceneAnimator
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorAsset
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorDescription
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorHidden
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorNotAnimated
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.AllowMultiple
import ru.hollowhorizon.hollowengine.common.scene.Component
import ru.hollowhorizon.hollowengine.common.scene.Runtime
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.nodeRef
import ru.hollowhorizon.hollowengine.common.scene.refAddress
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Binds a `.animator` asset to a [SceneObject], driving animation playback on one target model
 * referenced by [target] (or on its own [SceneObject] when [target] is null).
 */
@Registerable
@AllowMultiple
@Syncable
@SerialName("hollowengine:animator")
@EditorIcon("hollowengine:textures/gui/icons/files/animator.svg")
@Runtime(SceneAnimator::class, LogicalSide.CLIENT)
@Runtime(ServerSceneAnimator::class, LogicalSide.SERVER)
open class AnimatorComponent(
    @EditorAsset("animator")
    @EditorNotAnimated
    var animator: String = "",
    target: SceneAddress? = null,
    @EditorHidden
    @EditorNotAnimated
    var layers: List<AnimatorLayerSpec> = emptyList(),
) : Component() {
    @EditorDescription("hollowengine.component.hollowengine.animator.target.hint")
    @EditorNotAnimated
    var target: SceneObject? by nodeRef(target)

    val targetAddress: SceneAddress? get() = refAddress("target")

    fun withLayers(next: List<AnimatorLayerSpec>): AnimatorComponent =
        if (next == layers) this else AnimatorComponent(animator, targetAddress, next)

    fun withLayer(layer: AnimatorLayerSpec): AnimatorComponent =
        withLayers(layers.filterNot { it.id == layer.id } + layer)

    fun withoutLayer(layerId: String): AnimatorComponent =
        withLayers(layers.filterNot { it.id == layerId })

    fun withoutClip(animation: String): AnimatorComponent =
        withLayers(layers.filterNot { it is ClipAnimationLayerSpec && it.animation == animation })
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
        if (component.targetsNode(node, target)) result.addAll(component.layers)
    }
    return result
}

/** Returns the first explicit `.animator` asset id bound by an active [AnimatorComponent] in this branch targeting [target]. */
internal fun SceneObject.activeAnimatorAssetFor(target: SceneObject): ResourceLocation? {
    if (isRemoved || !isActive) return null
    val bindings = scene.activeBindings(AnimatorComponent::class)
    if (bindings.isEmpty()) return null
    for (ref in bindings) {
        val node = ref.owner as? SceneObject ?: continue
        if (node.isRemoved || !node.isInBranch(this)) continue
        val component = node.component(ref.id) as? AnimatorComponent ?: continue
        if (component.animator.isBlank() || !component.targetsNode(node, target)) continue
        ResourceLocation.tryParse(component.animator)?.let { return it }
    }
    return null
}

/**
 * Resolves this component's target [SceneObject] relative to [owner], matching client [SceneAnimator] semantics:
 * - `target == null` targets [owner] itself;
 * - `target.instanceId == SceneAddress.SELF` resolves relative to [owner] (not a prefab/source root);
 * - an explicit non-null target that fails to resolve or is removed returns `null` (never falls back to [owner]).
 */
internal fun AnimatorComponent.resolveTarget(owner: SceneObject): SceneObject? {
    if (owner.isRemoved || owner.scene.isClosed) return null
    val address = targetAddress ?: return owner
    val resolved = if (address.relative && !address.isExternal) {
        if (address.path.isEmpty()) owner else owner.resolveRelative(address.path)
    } else {
        owner.resolveAddress(address)
    }
    return resolved?.takeUnless { it.isRemoved }
}

private fun AnimatorComponent.targetsNode(owner: SceneObject, targetNode: SceneObject): Boolean =
    resolveTarget(owner) === targetNode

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

/**
 * Resolves all distinct active target [SceneObject]s driven by enabled [AnimatorComponent]s in this subtree
 * (including plain non-model nodes targeted by standalone animators/montages).
 */
internal fun SceneObject.activeAnimatorTargets(): List<SceneObject> {
    if (isRemoved || !isActive) return emptyList()
    val bindings = scene.activeBindings(AnimatorComponent::class)
    if (bindings.isEmpty()) return emptyList()
    val seen = Collections.newSetFromMap(IdentityHashMap<SceneObject, Boolean>())
    val result = ArrayList<SceneObject>()
    for (ref in bindings) {
        val owner = ref.owner as? SceneObject ?: continue
        if (owner.isRemoved || !owner.isInBranch(this)) continue
        val component = owner.component(ref.id) as? AnimatorComponent ?: continue
        if (component.layers.isEmpty() && component.animator.isBlank()) continue
        val target = component.resolveTarget(owner) ?: continue
        if (target.isRemoved || !target.isActive || !target.isInBranch(this)) continue
        if (seen.add(target)) result += target
    }
    return result
}
