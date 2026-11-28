package ru.hollowhorizon.hollowengine.common.vfx

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.client.vfx.VfxEffect
import ru.hollowhorizon.hollowengine.common.attachments.editor.*
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.AnimationExpression
import ru.hollowhorizon.hollowengine.common.scene.Runtime

/**
 * Scene-branch controller for a VFX prefab: holds the playback clock, timeline sections/events,
 * emission state, and activation condition for child effect nodes.
 */
@Serializable
@Registerable
@Syncable
@Runtime(VfxEffect::class, LogicalSide.CLIENT)
@SerialName(VfxComponent.TYPE_ID)
@EditorName("hollowengine.gui.rig_editor.kind_vfx")
@EditorIcon("hollowengine:textures/gui/icons/files/effect.svg")
data class VfxComponent(
    /** Whether it starts as soon as the model is drawn; otherwise a script starts it. */
    @EditorName("hollowengine.gui.vfx.auto_play")
    @EditorNotAnimated
    val autoPlay: Boolean = true,
    /** A blank condition always emits. Conditions are evaluated against the host when it exists. */
    @EditorName("hollowengine.gui.vfx.active_while")
    @EditorDescription("hollowengine.gui.vfx.active_while.hint")
    @EditorWidget(EditorWidgets.ANIMATION_EXPRESSION)
    @EditorNotAnimated
    val activeWhile: AnimationExpression = AnimationExpression(""),
    @EditorHidden
    @EditorNotAnimated
    val emitting: Boolean = true,
    /** A clock for the nodes below this binding. Curves live on their target nodes. */
    @EditorHidden
    val timeline: VfxTimelineSpec = VfxTimelineSpec(),
) {
    companion object {
        const val TYPE_ID = "hollowengine:vfx"
    }
}
