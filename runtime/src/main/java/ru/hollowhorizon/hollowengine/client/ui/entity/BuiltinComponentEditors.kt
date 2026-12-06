package ru.hollowhorizon.hollowengine.client.ui.entity

import androidx.compose.runtime.*
import net.minecraft.client.Minecraft
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.tooltipOnHover
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.attachments.components.BodyComponent
import ru.hollowhorizon.hollowengine.common.colliders.fitEntityBox
import ru.hollowhorizon.hollowengine.common.events.eventListenerOf
import ru.hollowhorizon.hollowengine.common.models.AnimationPlayMode
import ru.hollowhorizon.hollowengine.common.models.AnimatorComponent
import ru.hollowhorizon.hollowengine.common.models.ClipAnimationLayerSpec
import ru.hollowhorizon.hollowengine.common.scene.sceneModels
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.util.*

/**
 * The extras the engine's own components bring to the editor.
 */
internal object BuiltinComponentEditors {
    private var registered = false

    fun register() {
        if (registered) return
        registered = true

        ComponentEditors.register("hollowengine:animator".rl) { scope -> AnimatorExtras(scope) }
        ComponentEditors.register("hollowengine:entity/body".rl) { scope -> BodyExtras(scope) }
        ComponentEditors.register("hollowengine:editor/attributes".rl, replacesFields = true) { scope ->
            EntityAttributesEditor(scope)
        }
    }

}

/** Sizes the body around the enabled `Collider` components in the entity's scene tree; nothing without colliders. */
@Composable
private fun BodyExtras(scope: ComponentEditorScope) {
    val session = LocalEntityEditorSession.current ?: return
    val body = scope.component as? BodyComponent ?: return
    val root = session.entity?.sceneObjectOrNull ?: session.sceneRoot
    val pose = session.entity?.let { AttachmentRegistry.attachmentsOrNull(it)?.modelTransformOrNull }
    var sceneChanges by remember(root) { mutableIntStateOf(0) }
    DisposableEffect(root) {
        val listener = root.scene.onChanged.register(eventListenerOf { sceneChanges++ })
        onDispose { root.scene.onChanged.unregister(listener) }
    }
    val fit = remember(root, sceneChanges, pose, pose?.modCount) {
        fitEntityBox(root, pose?.matrixF ?: Mat4f.IDENTITY)
    } ?: return

    InspectorButton(
        label = "${EntityEditorComponentLang.fitBody}  ${formatSize(fit.first)} × ${formatSize(fit.second)}",
        modifier = Modifier.size(100.percent, 24.px).tooltipOnHover(EntityEditorComponentLang.fitBodyHint),
    ) {
        ComponentJson.encode(body.copy(width = fit.first, height = fit.second))?.let(scope::replace)
    }
}

private fun formatSize(value: Float): String = "%.2f".format(Locale.ROOT, value)

/**
 * The clips the selected node's model offers, as switches on an [AnimatorComponent].
 */
@Composable
private fun AnimatorExtras(scope: ComponentEditorScope) {
    val session = LocalEntityEditorSession.current ?: return
    val component = scope.component as? AnimatorComponent ?: return
    val modelPath =
        session.selectedNode.sceneModels().firstOrNull()?.model ?: session.entity?.sceneObjectOrNull?.sceneModels()
            ?.firstOrNull()?.model ?: return
    val location = remember(modelPath) { ResourceLocation.tryParse(modelPath) } ?: return
    val model by remember(location) { HollowModelManager.getOrCreate(location) }.collectAsState()
    val names = model.animations.map { it.name }.sorted()

    if (names.isEmpty()) return

    Text(EntityEditorComponentLang.playAnimation, tags = listOf("insp-label"))
    PillFlow {
        names.forEach { name ->
            val playing = component.layers.any { it is ClipAnimationLayerSpec && it.animation == name }
            Pill(name, playing) {
                val next = if (playing) {
                    component.withoutClip(name)
                } else {
                    component.withLayer(
                        ClipAnimationLayerSpec(
                            animation = name,
                            playMode = AnimationPlayMode.Loop,
                            startGameTime = Minecraft.getInstance().level?.gameTime,
                        )
                    )
                }
                ComponentJson.encode(next)?.let(scope::replace)
            }
        }
    }
}

internal object EntityEditorComponentLang {
    private const val ROOT = "hollowengine.gui.entity_editor."

    val editAnimator: String get() = ComponentLabels.translate(ROOT + "edit_animator")
    val noAnimator: String get() = ComponentLabels.translate(ROOT + "no_animator")
    val playAnimation: String get() = ComponentLabels.translate(ROOT + "play_animation")
    val fitBody: String get() = ComponentLabels.translate("hollowengine.component.hollowengine.entity.body.fit")
    val fitBodyHint: String get() = ComponentLabels.translate("hollowengine.component.hollowengine.entity.body.fit.hint")
}
