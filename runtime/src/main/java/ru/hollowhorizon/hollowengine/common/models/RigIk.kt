package ru.hollowhorizon.hollowengine.common.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.attachments.editor.*
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scripting.annotations.Attach

private const val LANG = "hollowengine.gui.rig_editor.ik"

@Registerable
@Attach(SceneObject::class)
@Syncable
@Serializable
@SerialName(IkChain.TYPE_ID)
data class IkChain(
    @EditorHidden
    val id: String = "ik",
    @EditorName("$LANG.bones")
    @EditorDescription("$LANG.bones.hint")
    @EditorRange(min = 1.0, max = MAX_BONES.toDouble())
    @EditorNotAnimated
    val bones: Int = 2,
    @EditorName("$LANG.target")
    @EditorDescription("$LANG.target.hint")
    val target: SceneAddress? = null,
    @EditorName("$LANG.pole")
    @EditorDescription("$LANG.pole.hint")
    val pole: SceneAddress? = null,
    @EditorName("$LANG.ground")
    @EditorDescription("$LANG.ground.hint")
    @EditorNotAnimated
    val ground: Boolean = false,
    @EditorName("$LANG.pelvis")
    @EditorDescription("$LANG.pelvis.hint")
    @EditorBone
    val pelvis: String = "",
    @EditorName("$LANG.blend")
    @EditorDescription("$LANG.blend.hint")
    @EditorRange(min = 0.0, max = 2.0)
    @EditorNotAnimated
    val blend: Float = 0.3f,
    @EditorName("$LANG.weight")
    @EditorDescription("$LANG.weight.hint")
    @EditorWidget(EditorWidgets.ANIMATION_EXPRESSION)
    val weight: AnimationExpression = AnimationExpression.ONE,
    @EditorName("$LANG.stretch")
    @EditorDescription("$LANG.stretch.hint")
    @EditorRange(min = 1.0, max = 4.0)
    val stretch: Float = 1f,
    @EditorName("$LANG.end")
    @EditorDescription("$LANG.end.hint")
    val end: IkEndRotation = IkEndRotation.KEEP,
) {
    companion object {
        const val TYPE_ID = "hollowengine:rig/ik_chain"

        const val MAX_BONES = 8

        val TYPE = RigAttachmentType(
            id = TYPE_ID,
            specClass = IkChain::class,
            rigId = IkChain::id,
            serializer = serializer(),
            titleKey = "hollowengine.gui.rig_editor.kind_ik_chain",
            createDefault = { id -> IkChain(id = id) },
            editorColor = 0x4FD1FF,
        )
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

/** Every IK chain of the rig with the bone it hangs on, in the order they are solved. */
fun ModelRig.ikChains(): List<Pair<String, IkChain>> =
    bones.flatMap { (name, bone) -> bone.attachments.filterIsInstance<IkChain>().map { name to it } }
