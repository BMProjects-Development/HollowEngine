package ru.hollowhorizon.hollowengine.common.models

import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.common.scene.pose.poseEngineOrNull
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorCategory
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
import ru.hollowhorizon.hollowengine.common.scene.SharedTemplateComponent
import ru.hollowhorizon.hollowengine.common.scene.Runtime
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.nodeRef
import ru.hollowhorizon.hollowengine.common.scene.refAddress
import ru.hollowhorizon.hollowengine.common.ui.scene.UiCompatible
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

/**
 * Binds a `.animator` asset to a [SceneObject], driving animation playback on one target model
 * referenced by [target] (or on its own [SceneObject] when [target] is null).
 */
@Registerable
@AllowMultiple
@Syncable
@SerialName("hollowengine:animator")
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.Files.ANIMATOR_ID)
@Runtime(SceneAnimator::class, LogicalSide.CLIENT)
@Runtime(ServerSceneAnimator::class, LogicalSide.SERVER)
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.ANIMATION)
open class AnimatorComponent(
    @EditorAsset("animator")
    @EditorNotAnimated
    var animator: String = "",
    target: SceneAddress? = null,
    @EditorHidden
    @EditorNotAnimated
    var layers: List<AnimatorLayerSpec> = emptyList(),
) : Component(), SharedTemplateComponent, UiCompatible {
    @EditorDescription(Lang.Hollowengine.Component.Hollowengine.Animator.Target.HINT)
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

/** Returns the first explicit `.animator` asset id bound by an active [AnimatorComponent] in this branch targeting [target]. */
internal fun SceneObject.activeAnimatorAssetFor(target: SceneObject): ResourceLocation? {
    if (isRemoved || !isActive) return null
    val bindings = scene.activeBindings(AnimatorComponent::class)
    if (bindings.isEmpty()) return null
    for (ref in bindings) {
        val node = ref.owner as? SceneObject ?: continue
        if (node.isRemoved || !node.isInBranch(this)) continue
        val component = node.component(ref.id) as? AnimatorComponent ?: continue
        if (component.animator.isBlank() || component.resolveTarget(node) !== target) continue
        ResourceLocation.tryParse(component.animator)?.let { return it }
    }
    return null
}

/** An explicit unresolved target never falls back to the owner. */
internal fun AnimatorComponent.resolveTarget(owner: SceneObject): SceneObject? {
    if (owner.isRemoved || owner.scene.isClosed) return null
    val address = targetAddress ?: return owner
    val resolved = if (!address.isScene && address.relative && !address.isExternal) {
        if (address.path.isEmpty()) owner else owner.resolveRelative(address.path)
    } else {
        owner.resolveAddress(address)
    }
    return resolved?.takeUnless { it.isRemoved }
}

/** Whether any active node in this [SceneObject] subtree carries an enabled [AnimatorComponent] with layers or a controller. */
internal fun SceneObject.hasActiveAnimators(): Boolean {
    if (isRemoved || !isActive) return false
    if (scene.poseEngineOrNull?.let { it.hasBoundAnimation(this) || it.propertyDrivers?.hasIn(this) == true } == true) return true
    for (ref in scene.activeBindings(AnimatorComponent::class)) {
        val node = ref.owner as? SceneObject ?: continue
        if (node.isRemoved || !node.isInBranch(this)) continue
        val component = node.component(ref.id) as? AnimatorComponent ?: continue
        if (component.layers.isNotEmpty() || component.animator.isNotBlank()) return true
    }
    return false
}
