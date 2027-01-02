package ru.hollowhorizon.hollowengine.client.ui.entity

import androidx.compose.runtime.*
import net.minecraft.client.Minecraft
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.tooltipOnHover
import ru.hollowhorizon.hollowengine.common.animation.AnimationAssets
import ru.hollowhorizon.hollowengine.common.animation.ModelAnimations
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.colliders.fitEntityBox
import ru.hollowhorizon.hollowengine.common.models.AnimationPlayMode
import ru.hollowhorizon.hollowengine.common.models.AnimatorComponent
import ru.hollowhorizon.hollowengine.common.models.ClipAnimationLayerSpec
import ru.hollowhorizon.hollowengine.common.models.AnimatorLayerSpec
import ru.hollowhorizon.hollowengine.common.scene.ComponentConfig
import ru.hollowhorizon.hollowengine.common.scene.sceneModels
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.util.*
import ru.hollowhorizon.hollowengine.generated.Lang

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
    val body = scope.component as? ComponentConfig ?: return
    val root = session.entity?.sceneObjectOrNull ?: session.sceneRoot ?: return
    val pose = root.localTransform
    val sceneChanges = root.scene.onChanged.observe()
    val fit = remember(root, sceneChanges, pose.modCount) {
        fitEntityBox(root, pose.matrixF)
    } ?: return

    InspectorButton(
        label = "${EntityEditorComponentLang.fitBody}  ${formatSize(fit.first)} × ${formatSize(fit.second)}",
        modifier = Modifier.size(100.percent, 24.px).tooltipOnHover(EntityEditorComponentLang.fitBodyHint),
    ) {
        scope.change(body.with("width", fit.first).with("height", fit.second))
    }
}

private fun formatSize(value: Float): String = "%.2f".format(Locale.ROOT, value)

/**
 * The clips the selected node's model offers, as switches on an [AnimatorComponent].
 */
@Composable
private fun AnimatorExtras(scope: ComponentEditorScope) {
    val session = LocalEntityEditorSession.current ?: return
    val component = scope.component as? ComponentConfig ?: return
    val layers = (component["layers"] as? List<*>)?.filterIsInstance<AnimatorLayerSpec>().orEmpty()
    val modelPath =
        session.selectedNode?.sceneModels()?.firstOrNull()?.model ?: session.entity?.sceneObjectOrNull?.sceneModels()
            ?.firstOrNull()?.model ?: return
    val location = remember(modelPath) { ResourceLocation.tryParse(modelPath) } ?: return
    val model by remember(location) { HollowModelManager.getOrCreate(location) }.collectAsState()
    val names = remember(model, modelPath, AnimationAssets.revision) {
        ModelAnimations.names(modelPath, model.animationsByName.keys, client = true).sorted()
    }

    if (names.isEmpty()) return

    Text(EntityEditorComponentLang.playAnimation, tags = listOf("insp-label"))
    PillFlow {
        names.forEach { name ->
            val playing = layers.any { it is ClipAnimationLayerSpec && it.animation == name }
            Pill(name, playing) {
                val next = if (playing) {
                    layers.filterNot { it is ClipAnimationLayerSpec && it.animation == name }
                } else {
                    val layer = ClipAnimationLayerSpec(
                        animation = name,
                        playMode = AnimationPlayMode.Loop,
                        startGameTime = Minecraft.getInstance().level?.gameTime,
                    )
                    layers.filterNot { it.id == layer.id } + layer
                }
                scope.change(component.with("layers", next))
            }
        }
    }
}

internal object EntityEditorComponentLang {
    private const val ROOT = "hollowengine.gui.entity_editor."

    val editAnimator: String get() = ComponentLabels.translate(ROOT + "edit_animator")
    val noAnimator: String get() = ComponentLabels.translate(ROOT + "no_animator")
    val playAnimation: String get() = ComponentLabels.translate(ROOT + "play_animation")
    val fitBody: String get() = ComponentLabels.translate(Lang.Hollowengine.Component.Hollowengine.Entity.Body.FIT)
    val fitBodyHint: String get() = ComponentLabels.translate(Lang.Hollowengine.Component.Hollowengine.Entity.Body.Fit.HINT)
}
