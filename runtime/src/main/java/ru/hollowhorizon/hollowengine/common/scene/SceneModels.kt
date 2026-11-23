package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObject
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.attachments.components.Model
import ru.hollowhorizon.hollowengine.common.models.ModelArmature
import ru.hollowhorizon.hollowengine.common.models.ModelRig
import ru.hollowhorizon.hollowengine.common.models.hasModelArmature
import java.util.UUID

/** Deterministic binding ID for a root-level [Model] component when carrying a legacy inline [ModelRig]. */
internal val ROOT_MODEL_COMPONENT_ID: UUID = UUID.nameUUIDFromBytes("hollowengine:root_model".encodeToByteArray())

/** One model reference living inside a [SceneObject] hierarchy (via [ModelArmature] or a [Model] component). */
internal data class SceneModelRef(
    val owner: SceneObject,
    val model: String,
    val rig: ModelRig = ModelRig.EMPTY,
    val binding: UUID? = null,
) {
    val isEmpty: Boolean get() = model.isBlank()

    val id: UUID
        get() = if (binding != null && binding != ModelArmature.COMPONENT_ID) {
            UUID.nameUUIDFromBytes("${owner.address}/$binding".encodeToByteArray())
        } else {
            owner.createdId ?: UUID.nameUUIDFromBytes(owner.address.toString().encodeToByteArray())
        }
}

/** Collects every model reference in this [SceneObject] subtree ([ModelArmature] and [Model] components). */
internal fun SceneObject.sceneModels(includeDisabled: Boolean = false): List<SceneModelRef> = buildList {
    fun visit(node: SceneObject) {
        if (!includeDisabled && !node.isActive) return
        if (node.isModelMount) return
        for ((id, component) in node.components) {
            if (!includeDisabled && !node.componentEnabled(id)) continue
            when (component) {
                is ModelArmature -> {
                    if (component.model.isNotBlank() && node.physicalParent?.hasSourceCycle(SceneSource(component.model)) == true) {
                        continue
                    }
                    add(SceneModelRef(owner = node, model = component.model, binding = null))
                }
                is Model -> {
                    if (node.hasSourceCycle(SceneSource(component.model))) continue
                    add(SceneModelRef(owner = node, model = component.model, rig = component.rig, binding = id))
                }
            }
        }
        for (child in node.children) visit(child)
    }
    visit(this@sceneModels)
}

/** Collects every model reference attached inside this entity's scene hierarchy. */
internal fun Entity.sceneModels(includeDisabled: Boolean = false): List<SceneModelRef> =
    sceneObjectOrNull?.sceneModels(includeDisabled).orEmpty()

/** First non-blank model asset path in this [SceneObject] hierarchy, if any. */
internal fun SceneObject.firstModelLocation(): String? =
    sceneModels().firstOrNull { !it.isEmpty }?.model

/** Sets or replaces the primary model on this entity's root [SceneObject] via [SceneSource]. */
fun Entity.setModel(model: String) {
    val root = sceneObject
    for ((id, component) in root.components.entries.toList()) {
        if (component is Model) root.detach(id)
    }
    root.setSceneSource(model.takeIf(String::isNotBlank)?.let(::SceneSource))
}

/**
 * Sets or replaces the primary model on this entity's root [SceneObject].
 * Uses [SceneSource] when no legacy inline [ModelRig] is attached, otherwise stores [model] on the root node.
 */
fun Entity.setModel(model: Model) {
    if (model.rig == ModelRig.EMPTY) {
        setModel(model.model)
        return
    }
    val root = sceneObject
    if (root.hasModelArmature() || root.sceneSource?.isModelAsset == true) root.setSceneSource(null)
    val existing = root.components.entries.firstOrNull { it.value is Model }?.key
    if (existing != null) root.setComponent(existing, model)
    else root.attach(model, ROOT_MODEL_COMPONENT_ID)
}

/** Removes the primary model from this entity's root [SceneObject]. */
fun Entity.clearModel() {
    val root = sceneObjectOrNull ?: return
    if (root.hasModelArmature() || root.sceneSource?.isModelAsset == true) root.setSceneSource(null)
    for ((id, component) in root.components.entries.toList()) {
        if (component is Model || component is ModelArmature) root.detach(id)
    }
}

internal fun modelMountId(owner: UUID, asset: String): UUID =
    UUID.nameUUIDFromBytes("model:$owner:$asset".encodeToByteArray())
