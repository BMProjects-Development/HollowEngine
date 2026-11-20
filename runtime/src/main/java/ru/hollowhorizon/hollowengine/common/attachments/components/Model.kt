package ru.hollowhorizon.hollowengine.common.attachments.components

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorAsset
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorHidden
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorModel
import ru.hollowhorizon.hollowengine.common.models.ModelClientRuntime
import ru.hollowhorizon.hollowengine.common.models.ModelRig
import ru.hollowhorizon.hollowengine.common.scene.Bounded
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.Updatable
import ru.hollowhorizon.hollowengine.common.scripting.annotations.Attach
import ru.hollowhorizon.hollowengine.common.utils.math.BoundsBuilder

/**
 * Model, that can be attached to a bone, scene object, or entity.
 *
 * [rig] allows customizing the model with components, materials, or decorations.
 */
@Registerable
@Attach(Entity::class, SceneObject::class)
@Syncable
@Serializable
@EditorIcon("hollowengine:textures/gui/icons/file_model.svg")
@SerialName("hollowengine:model")
data class Model(
    @EditorModel(DEFAULT)
    @EditorAsset("gltf", "glb", "geo.json", "fbx", "obj", "bbmodel")
    val model: String = DEFAULT,
    @EditorHidden
    var rig: ModelRig = ModelRig.EMPTY,
) : Updatable<Model>, Bounded {
    @Transient
    internal var clientRuntime: ModelClientRuntime? = null

    val isEmpty: Boolean get() = model.isBlank()

    override fun canUpdate(new: Model): Boolean = model == new.model

    override fun update(new: Model): Boolean {
        if (rig == new.rig) return false
        rig = new.rig
        clientRuntime?.updateRig(new.rig)
        return true
    }

    override fun snapshot(): Model = copy()

    override fun includeBounds(owner: SceneObject, builder: BoundsBuilder) {
        clientRuntime?.calculateBounds()?.let(builder::merge)
    }

    companion object {
        const val DEFAULT = "hollowengine:models/entity/player_model.gltf"
    }
}
