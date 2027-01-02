package ru.hollowhorizon.hollowengine.common.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.attachments.editor.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3d
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang


@Serializable
enum class IkPointSpace { WORLD, SCENE }

@Registerable
@AllowMultiple
@Syncable
@SerialName(IkChain.TYPE_ID)
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.ANIMATION)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.Rig.SKELETON_ID)
class IkChain(
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Ik.BONES)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Ik.Bones.HINT)
    @EditorRange(min = 1.0, max = MAX_BONES.toDouble())
    @EditorNotAnimated
    var bones: Int = 2,
    target: SceneAddress? = null,
    pole: SceneAddress? = null,
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Ik.GROUND)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Ik.Ground.HINT)
    @EditorNotAnimated
    var ground: Boolean = false,
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Ik.PELVIS)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Ik.Pelvis.HINT)
    @EditorBone
    var pelvis: String = "",
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Ik.BLEND)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Ik.Blend.HINT)
    @EditorRange(min = 0.0, max = 2.0)
    @EditorNotAnimated
    var blend: Float = 0.3f,
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Ik.WEIGHT)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Ik.Weight.HINT)
    @EditorWidget(EditorWidgets.ANIMATION_EXPRESSION)
    var weight: AnimationExpression = AnimationExpression.ONE,
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Ik.STRETCH)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Ik.Stretch.HINT)
    @EditorRange(min = 1.0, max = 4.0)
    var stretch: Float = 1f,
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Ik.END)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Ik.End.HINT)
    var end: IkEndRotation = IkEndRotation.KEEP,
    /** A bound node takes precedence over a point, even while unloaded. */
    @EditorHidden
    @EditorNotAnimated
    var targetPoint: Vec3d? = null,
    @EditorHidden
    @EditorNotAnimated
    var pointSpace: IkPointSpace = IkPointSpace.WORLD,
) : Component() {
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Ik.TARGET)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Ik.Target.HINT)
    var target: SceneObject? by nodeRef(target)

    val targetAddress: SceneAddress? get() = refAddress("target")

    @EditorName(Lang.Hollowengine.Gui.RigEditor.Ik.POLE)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Ik.Pole.HINT)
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
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Ik.End.KEEP)
    KEEP,

    /** As the target is turned, so a hand takes the grip the target describes. */
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Ik.End.TARGET)
    TARGET,

    /** Along with the bone above it, as if the chain had been bent by hand. */
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Ik.End.FOLLOW)
    FOLLOW,
}
