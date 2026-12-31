package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObject
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneOrNull
import ru.hollowhorizon.hollowengine.common.models.ModelArmature
import ru.hollowhorizon.hollowengine.common.models.hasModelArmature
import java.util.UUID

/** One model reference living inside a [SceneObject] hierarchy via [ModelArmature]. */
internal data class SceneModelRef(
    val owner: SceneObject,
    val model: String,
) {
    val isEmpty: Boolean get() = model.isBlank()

    val id: UUID
        get() = UUID.nameUUIDFromBytes(owner.address.toString().encodeToByteArray())
}

/** Collects every [ModelArmature] reference in this [SceneObject] subtree. */
internal fun SceneObject.sceneModels(includeDisabled: Boolean = false): List<SceneModelRef> = buildList {
    fun visit(node: SceneObject) {
        if (!sharesSpaceWith(node) || !includeDisabled && !node.isActive) return
        for ((id, component) in node.components) {
            if (!includeDisabled && !node.componentEnabled(id)) continue
            if (component is ModelArmature) {
                if (component.model.isNotBlank() && node.physicalParent?.hasSourceCycle(SceneSource(component.model)) == true) {
                    continue
                }
                add(SceneModelRef(owner = node, model = component.model))
            }
        }
        for (child in node.children) visit(child)
    }
    visit(this@sceneModels)
}

/** Collects every model reference attached inside this entity's scene hierarchy. */
internal fun Entity.sceneModels(includeDisabled: Boolean = false): List<SceneModelRef> =
    sceneOrNull?.children?.flatMap { it.sceneModels(includeDisabled) }.orEmpty()

/** First non-blank model asset path in this [SceneObject] hierarchy, if any. */
internal fun SceneObject.firstModelLocation(): String? =
    sceneModels().firstOrNull { !it.isEmpty }?.model

/** Sets or replaces the primary model on this entity's root [SceneObject] via [SceneSource]. */
fun Entity.setModel(model: String) {
    sceneObject.setSceneSource(model.takeIf(String::isNotBlank)?.let(::SceneSource))
}

/** Removes the primary model from this entity's root [SceneObject]. */
fun Entity.clearModel() {
    val root = sceneObjectOrNull ?: return
    if (root.hasModelArmature() || root.sceneSource?.isModelAsset == true) root.setSceneSource(null)
    root.detach(ModelArmature.COMPONENT_ID)
}
