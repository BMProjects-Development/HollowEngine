package ru.hollowhorizon.hollowengine.common.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.client.scene.ClientModelAnimator
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorAsset
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorDescription
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.Runtime
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scripting.annotations.Attach

/**
 * Binds a `.animator` asset to a [SceneObject], driving animation playback on one target model
 * referenced by [target] (or on its own [SceneObject] when [target] is null).
 */
@Registerable
@Attach(SceneObject::class)
@Syncable
@Serializable
@SerialName("hollowengine:animator")
@EditorIcon("hollowengine:textures/gui/icons/files/animator.svg")
@Runtime(ClientModelAnimator::class, LogicalSide.CLIENT)
data class AnimatorComponent(
    @EditorAsset("animator")
    val animator: String = "",
    @EditorDescription("hollowengine.component.hollowengine.animator.target.hint")
    val target: SceneAddress? = null,
)
