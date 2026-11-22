package ru.hollowhorizon.hollowengine.client.ui.entity

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import net.minecraft.client.Minecraft
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.models.internal.manager.RigAssets
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeOverlay
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.tooltipOnHover
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.attachments.components.*
import ru.hollowhorizon.hollowengine.common.colliders.fitEntityBox
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager.fromReadablePath
import ru.hollowhorizon.hollowengine.common.models.AnimationPlayMode
import ru.hollowhorizon.hollowengine.common.models.AnimatorComponent
import ru.hollowhorizon.hollowengine.common.models.ClipAnimationLayerSpec
import ru.hollowhorizon.hollowengine.common.scene.firstModelLocation
import ru.hollowhorizon.hollowengine.common.utils.isValidRL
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

        ComponentEditors.register("hollowengine:model".rl) { scope -> ModelExtras(scope) }
        ComponentEditors.register("hollowengine:animator".rl) { scope -> AnimatorExtras(scope) }
        ComponentEditors.register("hollowengine:entity/body".rl) { scope -> BodyExtras(scope) }
        ComponentEditors.register("hollowengine:editor/attributes".rl, replacesFields = true) { scope ->
            EntityAttributesEditor(scope)
        }
    }

}

/** The model's animator is declared in its `.hemeta`, so the editor can jump straight to that file. */
@Composable
private fun ModelExtras(scope: ComponentEditorScope) {
    val model = scope.component as? Model ?: return
    val animator = model.model.takeIf { it.isValidRL() }?.let { HollowModelManager.metadata(it.rl).animationController }

    if (animator == null) {
        Text(EntityEditorComponentLang.noAnimator, tags = listOf("insp-hint"))
        return
    }

    Text(animator.toString(), tags = listOf("insp-hint"))
    val path = "assets/${animator.namespace}/${animator.path}"
    if (!path.fromReadablePath().isFile) return

    InspectorButton(
        label = EntityEditorComponentLang.editAnimator,
        icon = EntityEditorIcons.STATE,
        modifier = Modifier.size(100.percent, 24.px),
    ) {
        HollowIdeOverlay.openPath(path)
    }
}

/** Sizes the body around the colliders of the entity's model, standing at rest; nothing without colliders. */
@Composable
private fun BodyExtras(scope: ComponentEditorScope) {
    val session = LocalEntityEditorSession.current ?: return
    val body = scope.component as? BodyComponent ?: return
    val modelPath = session.entity?.sceneObjectOrNull?.firstModelLocation()
        ?: session.entries.firstNotNullOfOrNull { (it.value as? Model)?.model }
        ?: return
    val location = remember(modelPath) { ResourceLocation.tryParse(modelPath) } ?: return
    val model by remember(location) { HollowModelManager.getOrCreate(location) }.collectAsState()
    val pose = session.entity?.let { AttachmentRegistry.attachmentsOrNull(it)?.modelTransformOrNull }
    val fit = remember(model, pose, pose?.modCount) { fitEntityBox(model, RigAssets.of(location), pose?.matrixF ?: Mat4f.IDENTITY) }
        ?: return

    InspectorButton(
        label = "${EntityEditorComponentLang.fitBody}  ${formatSize(fit.first)} × ${formatSize(fit.second)}",
        modifier = Modifier.size(100.percent, 24.px).tooltipOnHover(EntityEditorComponentLang.fitBodyHint),
    ) {
        ComponentJson.encode(body.copy(width = fit.first, height = fit.second))?.let(scope::replace)
    }
}

private fun formatSize(value: Float): String = "%.2f".format(Locale.ROOT, value)

/**
 * The clips the entity's own model offers, as switches on an [AnimatorComponent].
 */
@Composable
private fun AnimatorExtras(scope: ComponentEditorScope) {
    val session = LocalEntityEditorSession.current ?: return
    val component = scope.component as? AnimatorComponent ?: return
    val modelPath = session.entries.firstNotNullOfOrNull { (it.value as? Model)?.model } ?: return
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
