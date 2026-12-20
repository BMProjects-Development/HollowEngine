package ru.hollowhorizon.hollowengine.common.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.attachments.editor.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3d

private const val LANG = "hollowengine.gui.rig_editor.ik"

@Serializable
enum class IkPointSpace { WORLD, SCENE }

@Registerable
@AllowMultiple
@Syncable
@SerialName(IkChain.TYPE_ID)
@EditorCategory("hollowengine.gui.component_categories.animation")
@EditorIcon("hollowengine:textures/gui/icons/rig/skeleton.svg")
class IkChain(
    @EditorName("$LANG.bones")
    @EditorDescription("$LANG.bones.hint")
    @EditorRange(min = 1.0, max = MAX_BONES.toDouble())
    @EditorNotAnimated
    var bones: Int = 2,
    target: SceneAddress? = null,
    pole: SceneAddress? = null,
    @EditorName("$LANG.ground")
    @EditorDescription("$LANG.ground.hint")
    @EditorNotAnimated
    var ground: Boolean = false,
    @EditorName("$LANG.pelvis")
    @EditorDescription("$LANG.pelvis.hint")
    @EditorBone
    var pelvis: String = "",
    @EditorName("$LANG.blend")
    @EditorDescription("$LANG.blend.hint")
    @EditorRange(min = 0.0, max = 2.0)
    @EditorNotAnimated
    var blend: Float = 0.3f,
    @EditorName("$LANG.weight")
    @EditorDescription("$LANG.weight.hint")
    @EditorWidget(EditorWidgets.ANIMATION_EXPRESSION)
    var weight: AnimationExpression = AnimationExpression.ONE,
    @EditorName("$LANG.stretch")
    @EditorDescription("$LANG.stretch.hint")
    @EditorRange(min = 1.0, max = 4.0)
    var stretch: Float = 1f,
    @EditorName("$LANG.end")
    @EditorDescription("$LANG.end.hint")
    var end: IkEndRotation = IkEndRotation.KEEP,
    /** A bound node takes precedence over a point, even while unloaded. */
    @EditorHidden
    @EditorNotAnimated
    var targetPoint: Vec3d? = null,
    @EditorHidden
    @EditorNotAnimated
    var pointSpace: IkPointSpace = IkPointSpace.WORLD,
) : Component() {
    @EditorName("$LANG.target")
    @EditorDescription("$LANG.target.hint")
    var target: SceneObject? by nodeRef(target)

    val targetAddress: SceneAddress? get() = refAddress("target")

    @EditorName("$LANG.pole")
    @EditorDescription("$LANG.pole.hint")
    var pole: SceneObject? by nodeRef(pole)

    val poleAddress: SceneAddress? get() = refAddress("pole")

    companion object {
        const val TYPE_ID = "hollowengine:rig/ik_chain"

        const val MAX_BONES = 8
    }
}

/** How the bone at the end of a chain is turned once the chain has bent. */
@Serializable
enum class IkEndRotation {
    /** As the animation turned it in the model, so a planted foot keeps its angle however the leg bends. */
    @EditorName("$LANG.end.keep")
    KEEP,

    /** As the target is turned, so a hand takes the grip the target describes. */
    @EditorName("$LANG.end.target")
    TARGET,

    /** Along with the bone above it, as if the chain had been bent by hand. */
    @EditorName("$LANG.end.follow")
    FOLLOW,
}
